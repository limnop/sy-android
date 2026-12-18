package com.sy.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.net.Uri
import com.sy.android.clipboard.byteDigest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sy.android.R
import com.sy.android.clipboard.ClipDataConverter
import com.sy.android.clipboard.ClipItem
import com.sy.android.clipboard.ClipboardHub
import com.sy.android.clipboard.ShizukuClipboardBackend
import com.sy.android.data.Direction
import com.sy.android.data.FileStorage
import com.sy.android.data.HistoryDb
import com.sy.android.data.HistoryRecord
import com.sy.android.data.SyConfig
import com.sy.android.net.ClipStreamer
import com.sy.android.net.IncomingAccumulator
import com.sy.android.net.TofuTls
import com.sy.android.proto.Frame
import com.sy.android.proto.Keys
import com.sy.android.proto.PROTOCOL_VERSION
import com.sy.android.proto.StreamDecryptor
import com.sy.android.proto.SyCrypto
import com.sy.android.proto.toHex
import com.sy.android.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "SyService"
private const val CHANNEL_ID = "sy_sync_persistent"
private const val NOTIF_ID = 1001

data class SyncServiceState(
    val running: Boolean = false,
    val connected: Boolean = false,
    val paused: Boolean = false,
    val backendName: String = "未启动",
    val statusText: String = "未运行",
    val lastSummary: String = "等待剪贴板同步...",
    val historyVersion: Long = 0L,
)

class SyncForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var config: SyConfig
    private lateinit var historyDb: HistoryDb
    private lateinit var storage: FileStorage
    private lateinit var clipboardHub: ClipboardHub

    private val outgoingChannel = Channel<ClipItem>(Channel.BUFFERED)
    private val reconnectSignal = Channel<Unit>(Channel.CONFLATED)
    private val paused = AtomicBoolean(false)
    private var syncJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        Log.i(TAG, "Shizuku binder received; refreshing clipboard backend")
        refreshClipboardBackend()
    }

    override fun onCreate() {
        super.onCreate()
        config = SyConfig(this)
        historyDb = HistoryDb(this)
        storage = FileStorage(this, config)
        clipboardHub = ClipboardHub(this, config)
        createNotificationChannel()
        runCatching { Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener) }
        registerNetworkCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                val nowPaused = !paused.get()
                paused.set(nowPaused)
                updateState { copy(paused = nowPaused, statusText = if (nowPaused) "已暂停" else if (connected) "已连接" else "连接中...") }
                return START_STICKY
            }
            ACTION_UPLOAD_NOW -> {
                scope.launch {
                    val item = clipboardHub.readCurrentClipItem()
                    if (item != null) {
                        outgoingChannel.trySend(item)
                    }
                }
                return START_STICKY
            }
            ACTION_RELOAD_BACKEND -> {
                refreshClipboardBackend()
                return START_STICKY
            }
            ACTION_PUSH_URI -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_URI, android.net.Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_URI)
                }
                val text = intent.getStringExtra(EXTRA_TEXT)
                scope.launch {
                    val spool = File(cacheDir, "spool")
                    val item = when {
                        uri != null -> ClipDataConverter.readUriRep(this@SyncForegroundService, uri, config.maxItemBytes, spool)
                            ?.let { ClipItem(listOf(it), fromShare = true) }
                        !text.isNullOrEmpty() -> {
                            val bytes = text.toByteArray(Charsets.UTF_8)
                            ClipItem(listOf(com.sy.android.clipboard.ClipRep("text/plain;charset=utf-8", bytes.size.toLong(), null, com.sy.android.clipboard.ClipPayload.Mem(bytes))))
                        }
                        else -> null
                    }
                    if (item != null) outgoingChannel.trySend(item)
                }
            }
        }

        if (!config.isPaired()) {
            updateState { copy(running = false, connected = false, statusText = "未配对") }
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat(buildNotification(_state.value))
        refreshClipboardBackend()

        if (syncJob == null || syncJob?.isActive != true) {
            updateState { copy(running = true, statusText = "连接中...") }
            syncJob = scope.launch { runSyncLoop() }
        }
        return START_STICKY
    }

    private fun refreshClipboardBackend() {
        clipboardHub.start { clip ->
            if (!paused.get()) {
                outgoingChannel.trySend(clip)
            } else {
                clip.cleanupTemps()
            }
        }
        updateState { copy(backendName = clipboardHub.activeBackendName) }
    }

    private suspend fun runSyncLoop() {
        var backoffMs = 1000L
        while (scope.isActive) {
            val keys = config.loadKeys()
            if (keys == null || !config.isPaired()) {
                updateState { copy(connected = false, statusText = "未配对") }
                break
            }
            try {
                runSession(keys)
                backoffMs = 1000L
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Session ended: ${e.message}")
                updateState { copy(connected = false, statusText = "重连中 (${backoffMs / 1000}s)...") }
            }
            // Wait for backoff or immediate network recovery signal
            val waitJob = scope.launch { delay(backoffMs) }
            val sigJob = scope.launch {
                reconnectSignal.receive()
                waitJob.cancel()
            }
            waitJob.join()
            sigJob.cancel()
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        }
    }

    private suspend fun runSession(keys: Keys) {
        val devId = config.deviceIdBytes()
        val bundle = TofuTls.buildClient(config.certSha256)
        val req = Request.Builder().url(TofuTls.normalizeWsUrl(config.server)).build()

        val authDone = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Throwable?>()
        val inflight = ConcurrentHashMap<String, IncomingAccumulator>()
        val spoolDir = File(cacheDir, "spool").apply { mkdirs() }

        val ws = bundle.client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(Frame.Hello(PROTOCOL_VERSION, devId).encode().toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try {
                    when (val f = Frame.decode(bytes.toByteArray())) {
                        is Frame.Challenge -> {
                            val mac = SyCrypto.authResponseV2(keys.authKey, f.nonce, devId, config.username)
                            webSocket.send(Frame.Auth(config.username, mac).encode().toByteString())
                        }
                        Frame.AuthOk -> {
                            authDone.complete(Unit)
                        }
                        is Frame.AuthFail -> {
                            authDone.completeExceptionally(IllegalStateException(f.reason))
                            webSocket.close(1000, "auth fail")
                        }
                        is Frame.ClipStart -> {
                            if (inflight.size >= 4) {
                                inflight.values.forEach { it.abort() }
                                inflight.clear()
                            }
                            val dec = StreamDecryptor(keys.encKey, f.id, f.prefix)
                            inflight[f.id.toHex()] = IncomingAccumulator(f.id, f.from, dec, spoolDir, config.maxItemBytes)
                        }
                        is Frame.ClipChunk -> {
                            val key = f.id.toHex()
                            val acc = inflight[key] ?: return
                            try {
                                val first = acc.meta == null
                                val complete = acc.feed(f.data, f.last)
                                if (first) {
                                    val meta = acc.meta!!
                                    val rep = meta.reps.singleOrNull()
                                        ?: meta.reps.firstOrNull { it.fileName != null }
                                        ?: meta.reps.firstOrNull { it.mime.startsWith("image/") }
                                        ?: meta.reps.firstOrNull { !it.mime.startsWith("text/") }
                                    val digest = if (meta.reps.size == 1) meta.digest else meta.primaryDigest
                                    val receive = !paused.get() && (rep == null ||
                                        !reuse(digest, rep.len, rep.mime, rep.fileName != null, meta.createdUnixMs))
                                    if (!f.last) webSocket.send(Frame.ClipDecision(f.id, receive).encode().toByteString())
                                    if (!receive) {
                                        inflight.remove(key)?.abort()
                                        return
                                    }
                                }
                                if (complete) {
                                    inflight.remove(key)
                                    val rec = acc.toReceivedClip()
                                    handleReceivedClip(rec)
                                }
                            } catch (e: Exception) {
                                if (acc.meta == null && !f.last) {
                                    webSocket.send(Frame.ClipDecision(f.id, false).encode().toByteString())
                                }
                                Log.w(TAG, "Dropping incoming clip: ${e.message}")
                                inflight.remove(key)?.abort()
                            }
                        }
                        is Frame.ClipAbort -> {
                            inflight.remove(f.id.toHex())?.abort()
                        }
                        Frame.Ping -> {
                            webSocket.send(Frame.Pong.encode().toByteString())
                        }
                        else -> {}
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Frame handling error", e)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                authDone.completeExceptionally(IllegalStateException("Closed: $code $reason"))
                closed.complete(null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                authDone.completeExceptionally(t)
                closed.complete(t)
            }
        })

        try {
            authDone.await()
            // Drain stale clips captured while offline ("丢弃不补")
            while (true) {
                val stale = outgoingChannel.tryReceive().getOrNull() ?: break
                stale.cleanupTemps()
            }
            updateState { copy(connected = true, statusText = if (this@SyncForegroundService.paused.get()) "已暂停" else "已连接") }

            val pingJob = scope.launch {
                while (isActive) {
                    delay(30_000L)
                    if (!ws.send(Frame.Ping.encode().toByteString())) break
                }
            }
            val sendJob = scope.launch {
                for (clip in outgoingChannel) {
                    if (paused.get()) {
                        clip.cleanupTemps()
                        continue
                    }
                    try {
                        val itemId = SyCrypto.randomBytes(16)
                        val createdMs = System.currentTimeMillis()
                        val source = config.deviceName
                        val sha = clip.contentSha256Hex()
                        ClipStreamer.sendClip(ws, keys, devId, itemId, createdMs, source, clip)
                        recordOutgoing(itemId, createdMs, source, sha, clip)
                    } catch (e: Exception) {
                        Log.w(TAG, "Upload failed", e)
                        ws.cancel()
                        break
                    } finally {
                        clip.cleanupTemps()
                    }
                }
            }

            val err = closed.await()
            pingJob.cancel()
            sendJob.cancel()
            if (err != null) throw err
        } finally {
            inflight.values.forEach { it.abort() }
            inflight.clear()
            ws.cancel()
            bundle.client.dispatcher.executorService.shutdown()
        }
    }

    private fun reuse(digest: String, size: Long, mime: String, file: Boolean, time: Long,
                      restore: Boolean = true, requireSavedFile: Boolean = false): Boolean {
        for (row in historyDb.list(-1)) {
            if (requireSavedFile && row.localDisplayPath == null) continue
            if (row.totalBytes != size || (row.kind == "file") != file ||
                (!file && row.primaryMime != mime)) continue
            val data = runCatching {
                if (row.localUri != null) {
                    val uri = Uri.parse(row.localUri)
                    if (contentResolver.openInputStream(uri)?.use { it.byteDigest() } != digest) return@runCatching null
                    ClipData.newUri(contentResolver, row.preview, uri)
                } else {
                    val text = row.inlineText ?: return@runCatching null
                    if (text.byteInputStream().use { it.byteDigest() } != digest) return@runCatching null
                    ClipData.newPlainText(row.preview, text)
                }
            }.getOrNull() ?: continue
            historyDb.promote(row.id, time)
            if (restore) clipboardHub.writeClipData(data, digest)
            updateState { copy(lastSummary = row.preview, historyVersion = historyVersion + 1) }
            return true
        }
        return false
    }

    private fun handleReceivedClip(rec: com.sy.android.net.ReceivedClip) {
        try {
            val primary = rec.clip.primaryBinary() ?: rec.clip.reps.singleOrNull()
            val digest = primary?.payload?.openInput()?.use { it.byteDigest() } ?: rec.clip.transferDigest()
            if (primary != null && reuse(digest, primary.len, primary.mime, primary.fileName != null, rec.createdMs)) return
            val sha = rec.clip.contentSha256Hex()
            val mat = ClipDataConverter.materializeForAndroid(
                context = this,
                clip = rec.clip,
                createdMs = rec.createdMs,
                source = rec.source,
                storage = storage,
            )
            clipboardHub.writeClipData(mat.clipData, digest)
            val record = HistoryRecord(
                id = rec.id.toHex(),
                createdMs = rec.createdMs,
                direction = Direction.DOWN,
                source = rec.source,
                kind = mat.kind,
                primaryMime = mat.primaryMime,
                preview = mat.preview,
                totalBytes = primary?.len ?: rec.clip.totalBytes,
                sha256 = sha,
                localUri = mat.localUri,
                localDisplayPath = mat.localDisplayPath,
                inlineText = mat.inlineText,
            )
            historyDb.insert(record, config.historyMaxItems)
            updateState {
                copy(
                    lastSummary = "↓ ${rec.source}: ${mat.preview}",
                    historyVersion = historyVersion + 1,
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to materialize received clip", e)
        } finally {
            rec.clip.cleanupTemps()
        }
    }

    private fun recordOutgoing(itemId: ByteArray, createdMs: Long, source: String, sha: String, clip: ClipItem) {
        val first = clip.reps.firstOrNull() ?: return
        if (clip.reps.size == 1 && reuse(clip.transferDigest(), first.len, first.mime,
                first.fileName != null, createdMs, restore = false, requireSavedFile = clip.fromShare)) return
        // Share grants are temporary. Persist the uploaded bytes just like incoming files.
        val saved = if (clip.fromShare) runCatching {
            storage.saveSyncedFile(createdMs, source, first.mime, first.fileName, first.payload::openInput)
        }.onFailure {
            Log.w(TAG, "Upload succeeded but saving the shared file failed", it)
            updateState { copy(statusText = "上传成功，但文件保存失败") }
        }.getOrNull() else null
        val (kind, preview, inlineText) = when {
            clip.isFiles() -> Triple("file", first.fileName ?: "file", null)
            first.mime.startsWith("image/") -> Triple("image", "[${first.mime} ${first.len} B]", null)
            first.mime.startsWith("text/") -> {
                val txt = String(first.payload.readPrefix(4096), Charsets.UTF_8)
                Triple("text", txt.replace('\n', ' ').replace('\r', ' ').take(120), txt)
            }
            else -> Triple("other", "[${first.mime} ${first.len} B]", null)
        }
        historyDb.insert(
            HistoryRecord(
                id = itemId.toHex(),
                createdMs = createdMs,
                direction = Direction.UP,
                source = source,
                kind = kind,
                primaryMime = first.mime,
                preview = saved?.fileName ?: preview,
                totalBytes = clip.totalBytes,
                sha256 = sha,
                localUri = saved?.contentUri?.toString() ?: clip.reps.singleOrNull()?.originalUri,
                localDisplayPath = saved?.displayPath,
                inlineText = inlineText,
            ),
            config.historyMaxItems,
        )
        updateState {
            copy(
                lastSummary = "↑ $source: $preview",
                historyVersion = historyVersion + 1,
            )
        }
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                reconnectSignal.trySend(Unit)
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    private fun updateState(transform: SyncServiceState.() -> SyncServiceState) {
        val next = _state.value.transform()
        _state.value = next
        if (next.running) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(next))
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "剪贴板同步服务", NotificationManager.IMPORTANCE_LOW).apply {
            description = "保持端到端加密剪贴板后台同步常驻运行"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(st: SyncServiceState): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pauseIntent = PendingIntent.getService(
            this, 1, Intent(this, SyncForegroundService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val uploadIntent = PendingIntent.getService(
            this, 2, Intent(this, SyncForegroundService::class.java).setAction(ACTION_UPLOAD_NOW),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 3, Intent(this, SyncForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = "SyClip [${config.username}] · ${st.statusText} (${st.backendName})"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sync_tile)
            .setContentTitle(title)
            .setContentText(st.lastSummary)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, if (st.paused) "恢复" else "暂停", pauseIntent)
            .addAction(0, "上传剪贴板", uploadIntent)
            .addAction(0, "停止", stopIntent)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeBinderReceivedListener(shizukuBinderListener) }
        networkCallback?.let { cb ->
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
        clipboardHub.stop()
        syncJob?.cancel()
        scope.cancel()
        updateState { copy(running = false, connected = false, statusText = "已停止") }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.sy.android.ACTION_START"
        const val ACTION_STOP = "com.sy.android.ACTION_STOP"
        const val ACTION_TOGGLE_PAUSE = "com.sy.android.ACTION_TOGGLE_PAUSE"
        const val ACTION_UPLOAD_NOW = "com.sy.android.ACTION_UPLOAD_NOW"
        const val ACTION_RELOAD_BACKEND = "com.sy.android.ACTION_RELOAD_BACKEND"
        const val ACTION_PUSH_URI = "com.sy.android.ACTION_PUSH_URI"
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_TEXT = "extra_text"

        private val _state = MutableStateFlow(SyncServiceState())
        val state: StateFlow<SyncServiceState> = _state.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, SyncForegroundService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, SyncForegroundService::class.java).setAction(action)
            if (action == ACTION_STOP) {
                context.startService(intent)
            } else {
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
