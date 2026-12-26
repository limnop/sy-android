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
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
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
import com.sy.android.data.EventKind
import com.sy.android.data.ProbeState
import com.sy.android.data.SyConfig
import com.sy.android.data.UploadState
import com.sy.android.net.ClipStreamer
import com.sy.android.net.IncomingAccumulator
import com.sy.android.net.TofuTls
import com.sy.android.proto.CHUNK_SIZE
import com.sy.android.proto.ClipMeta
import com.sy.android.proto.Frame
import com.sy.android.proto.Keys
import com.sy.android.proto.Representation
import com.sy.android.proto.StreamEncryptor
import com.sy.android.proto.PROTOCOL_VERSION
import com.sy.android.proto.RelayEndpoint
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

private data class UploadRequest(val target: ByteArray?, val uris: List<Uri>)

data class SyncServiceState(
    val running: Boolean = false,
    val connected: Boolean = false,
    val paused: Boolean = false,
    val backendName: String = "未启动",
    val statusText: String = "未运行",
    val lastSummary: String = "等待剪贴板同步...",
    val historyVersion: Long = 0L,
    val activeSendIds: String = "",
    val activeRecvIds: String = "",
    val activeRelays: Int = 0,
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
        if (_state.value.running) {
            refreshClipboardBackend()
        }
    }

    private val ipcClients = CopyOnWriteArraySet<Messenger>()
    private val ipcMessenger by lazy {
        Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    SyncIpc.MSG_REGISTER -> {
                        val reply = msg.replyTo ?: return
                        ipcClients.add(reply)
                        sendToClient(reply, SyncIpc.MSG_STATE, SyncIpc.stateToBundle(_state.value, processStartMs))
                        sendToClient(reply, SyncIpc.MSG_PROBE, Bundle().apply { putString("json", _probeState.value.toJsonString()) })
                        sendToClient(reply, SyncIpc.MSG_UPLOAD, SyncIpc.uploadToBundle(_uploadState.value))
                    }
                    SyncIpc.MSG_UNREGISTER -> {
                        msg.replyTo?.let { ipcClients.remove(it) }
                    }
                    SyncIpc.MSG_REQUEST_PROBE -> {
                        val target = msg.data?.getByteArray("target")
                        handleProbeRequest(target)
                    }
                    SyncIpc.MSG_REFRESH_DEVICES -> {
                        refreshDevices()
                    }
                    SyncIpc.MSG_KICK_DEVICE -> {
                        msg.data?.getByteArray("target")?.let { kickDevice(it) }
                    }
                }
            }
        })
    }

    private fun sendToClient(client: Messenger, what: Int, data: Bundle) {
        val m = Message.obtain(null, what).apply { this.data = data }
        try {
            client.send(m)
        } catch (_: Exception) {
            ipcClients.remove(client)
        }
    }

    private fun broadcastIpc(what: Int, buildData: () -> Bundle) {
        if (ipcClients.isEmpty()) return
        val data = buildData()
        for (client in ipcClients) {
            sendToClient(client, what, Bundle(data))
        }
    }

    override fun onCreate() {
        super.onCreate()
        config = SyConfig(this)
        historyDb = HistoryDb.get(this)
        storage = FileStorage(this, config)
        clipboardHub = ClipboardHub(this, config)
        appContext = applicationContext
        selfIdHex = config.deviceIdBytes().toHex()
        _probeState.value = ProbeState.load(this)
        createNotificationChannel()
        runCatching { Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener) }
        registerNetworkCallback()
    }

    private fun stopSync() {
        clipboardHub.stop()
        syncJob?.cancel()
        syncJob = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        updateState { copy(running = false, connected = false, paused = false, backendName = "未启动", statusText = "已停止") }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSync()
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
                if (_state.value.running) {
                    refreshClipboardBackend()
                }
                return START_STICKY
            }
            ACTION_RECONNECT -> {
                if (!config.isPaired()) {
                    updateState { copy(running = false, connected = false, statusText = "未配对") }
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat(buildNotification(_state.value))
                refreshClipboardBackend()
                syncJob?.cancel()
                updateState { copy(running = true, connected = false, statusText = "切换服务器，重连中...") }
                syncJob = scope.launch { runSyncLoop() }
                return START_STICKY
            }
            ACTION_DIRECT_UPLOAD -> {
                val target = intent.getByteArrayExtra(EXTRA_TARGET)
                val uris = ArrayList<Uri>()
                val clip = intent.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i)?.uri?.let { uris.add(it) }
                    }
                }
                if (uris.isNotEmpty()) {
                    handleUploadRequest(target, uris)
                }
                if (_state.value.running) return START_STICKY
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
        val activeRelays = CopyOnWriteArrayList<WebSocket>()
        val relayJobs = CopyOnWriteArrayList<Job>()
        // Real data-flow tracking per item id:
        // flowSenders[id] = sender device hex currently pushing to server (device -> server)
        // flowReceivers[id] = receiver device hex set currently pulling from server (server -> device)
        val flowLock = Any()
        val flowSenders = HashMap<String, String>()
        val flowReceivers = HashMap<String, MutableSet<String>>()

        fun publishFlowsLocked() {
            val s = flowSenders.values.distinct().joinToString(",")
            val r = flowReceivers.values.flatten().distinct().joinToString(",")
            if (_state.value.activeSendIds != s || _state.value.activeRecvIds != r) {
                updateState { copy(activeSendIds = s, activeRecvIds = r) }
            }
        }

        fun flowStart(itemIdHex: String, senderHex: String, receivers: Collection<String>) = synchronized(flowLock) {
            flowSenders[itemIdHex] = senderHex
            if (receivers.isNotEmpty()) {
                flowReceivers.getOrPut(itemIdHex) { LinkedHashSet() }.addAll(receivers)
            }
            publishFlowsLocked()
        }

        fun flowSenderDone(itemIdHex: String) = synchronized(flowLock) {
            if (flowSenders.remove(itemIdHex) != null) publishFlowsLocked()
        }

        fun flowReceiverDone(itemIdHex: String, receiverHex: String, clearSenderToo: Boolean = false) = synchronized(flowLock) {
            var changed = false
            flowReceivers[itemIdHex]?.let { set ->
                if (set.remove(receiverHex)) changed = true
                if (set.isEmpty()) flowReceivers.remove(itemIdHex)
            }
            if (clearSenderToo && flowSenders.remove(itemIdHex) != null) changed = true
            if (changed) publishFlowsLocked()
        }

        fun flowClearItem(itemIdHex: String) = synchronized(flowLock) {
            val a = flowSenders.remove(itemIdHex) != null
            val b = flowReceivers.remove(itemIdHex) != null
            if (a || b) publishFlowsLocked()
        }

        fun flowClearAll() = synchronized(flowLock) {
            val had = flowSenders.isNotEmpty() || flowReceivers.isNotEmpty()
            flowSenders.clear()
            flowReceivers.clear()
            if (had) publishFlowsLocked()
        }

        fun handleChunkSeq(f: Frame.ClipChunkSeq, coreWs: WebSocket) {
            val key = f.id.toHex()
            val acc = inflight[key] ?: return
            try {
                if (acc.feedSeq(f.seq, f.data, f.last)) {
                    if (inflight.remove(key) != null) {
                        flowReceiverDone(key, selfIdHex, clearSenderToo = true)
                        coreWs.send(Frame.TransferDone(f.id, devId, 1).encode().toByteString())
                        val rec = acc.toReceivedClip()
                        if (acc.direct) handleDirectReceived(rec) else handleReceivedClip(rec)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Dropping incoming federated clip: ${e.message}")
                inflight.remove(key)?.abort()
                flowClearItem(key)
            }
        }

        fun clearRelays() {
            relayJobs.forEach { it.cancel() }
            relayJobs.clear()
            activeRelays.forEach { it.cancel() }
            activeRelays.clear()
            if (_state.value.activeRelays != 0) {
                updateState { copy(activeRelays = 0) }
            }
        }

        fun configureRelays(endpoints: List<RelayEndpoint>, ticket: ByteArray, expiresUnix: Long, coreWs: WebSocket) {
            clearRelays()
            if (ticket.isEmpty() || expiresUnix == 0L) return
            val seen = HashSet<String>()
            seen.add(config.server.trim())
            for (ep in endpoints) {
                val addr = ep.addr.trim()
                if (addr.isEmpty() || !seen.add(addr)) continue
                val job = scope.launch {
                    var relayBackoff = 1000L
                    while (isActive) {
                        val rBundle = TofuTls.buildClient(ep.fingerprint.trim().takeIf { it.length == 64 })
                        val rReq = Request.Builder().url(TofuTls.normalizeWsUrl(addr)).build()
                        val rAuth = CompletableDeferred<Unit>()
                        val rClosed = CompletableDeferred<Unit>()
                        val rWs = rBundle.client.newWebSocket(rReq, object : WebSocketListener() {
                            override fun onOpen(webSocket: WebSocket, response: Response) {
                                webSocket.send(Frame.Hello(PROTOCOL_VERSION, devId).encode().toByteString())
                            }
                            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                                try {
                                    when (val rf = Frame.decode(bytes.toByteArray())) {
                                        is Frame.Challenge -> {
                                            webSocket.send(
                                                Frame.RelayLogin(config.username, devId, ticket, expiresUnix)
                                                    .encode().toByteString()
                                            )
                                        }
                                        Frame.AuthOk -> rAuth.complete(Unit)
                                        is Frame.AuthFail -> {
                                            rAuth.completeExceptionally(IllegalStateException(rf.reason))
                                            webSocket.close(1000, "relay auth fail")
                                        }
                                        Frame.Ping -> webSocket.send(Frame.Pong.encode().toByteString())
                                        is Frame.ClipChunkSeq -> handleChunkSeq(rf, coreWs)
                                        is Frame.ClipAbort -> {
                                            val key = rf.id.toHex()
                                            inflight.remove(key)?.abort()
                                            flowClearItem(key)
                                        }
                                        else -> {}
                                    }
                                } catch (e: Exception) {
                                    Log.w(TAG, "Relay frame error ($addr): ${e.message}")
                                }
                            }
                            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                                rAuth.completeExceptionally(IllegalStateException("Closed"))
                                rClosed.complete(Unit)
                            }
                            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                                rAuth.completeExceptionally(t)
                                rClosed.complete(Unit)
                            }
                        })
                        var rPingJob: Job? = null
                        try {
                            rAuth.await()
                            relayBackoff = 1000L
                            activeRelays.add(rWs)
                            updateState { copy(activeRelays = activeRelays.size) }
                            Log.i(TAG, "Auxiliary relay connected: $addr")
                            rPingJob = launch {
                                while (isActive) {
                                    delay(30_000L)
                                    if (!rWs.send(Frame.Ping.encode().toByteString())) break
                                }
                            }
                            rClosed.await()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Auxiliary relay $addr ended: ${e.message}")
                        } finally {
                            rPingJob?.cancel()
                            if (activeRelays.remove(rWs)) {
                                updateState { copy(activeRelays = activeRelays.size) }
                            }
                            rWs.cancel()
                            rBundle.client.dispatcher.executorService.shutdown()
                            rBundle.client.connectionPool.evictAll()
                        }
                        delay(relayBackoff)
                        relayBackoff = (relayBackoff * 2).coerceAtMost(30_000L)
                    }
                }
                relayJobs.add(job)
            }
        }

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
                            val key = f.id.toHex()
                            inflight[key] = IncomingAccumulator(f.id, f.from, dec, spoolDir, config.maxItemBytes)
                            flowStart(key, f.from.toHex(), listOf(selfIdHex))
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
                                    val receive = acc.direct || (!paused.get() && (rep == null ||
                                        !reuse(digest, rep.len, rep.mime, rep.fileName != null, meta.createdUnixMs)))
                                    if (!f.last) webSocket.send(Frame.ClipDecision(f.id, receive).encode().toByteString())
                                    if (!receive) {
                                        inflight.remove(key)?.abort()
                                        flowClearItem(key)
                                        return
                                    }
                                }
                                if (complete) {
                                    inflight.remove(key)
                                    flowReceiverDone(key, selfIdHex, clearSenderToo = true)
                                    webSocket.send(Frame.TransferDone(f.id, devId, 1).encode().toByteString())
                                    val rec = acc.toReceivedClip()
                                    if (acc.direct) handleDirectReceived(rec) else handleReceivedClip(rec)
                                }
                            } catch (e: Exception) {
                                if (acc.meta == null && !f.last) {
                                    webSocket.send(Frame.ClipDecision(f.id, false).encode().toByteString())
                                }
                                Log.w(TAG, "Dropping incoming clip: ${e.message}")
                                inflight.remove(key)?.abort()
                                flowClearItem(key)
                            }
                        }
                        is Frame.ClipAbort -> {
                            val key = f.id.toHex()
                            inflight.remove(key)?.abort()
                            flowClearItem(key)
                        }
                        is Frame.ClipChunkSeq -> {
                            handleChunkSeq(f, webSocket)
                        }
                        is Frame.TransferDone -> {
                            val key = f.id.toHex()
                            if (f.stage == 0) {
                                flowSenderDone(key)
                            } else if (f.stage == 1) {
                                flowReceiverDone(key, f.peer.toHex())
                            }
                        }
                        is Frame.ClusterRelays -> {
                            if (config.federated) {
                                configureRelays(f.relays, f.ticket, f.expiresUnix, webSocket)
                            }
                        }
                        is Frame.DirectStart -> {
                            if (inflight.size >= 4) { inflight.values.forEach { it.abort() }; inflight.clear() }
                            val dec = StreamDecryptor(keys.encKey, f.id, f.prefix)
                            val limit = if (config.directUploadMaxBytes == 0L) Long.MAX_VALUE else config.directUploadMaxBytes
                            val key = f.id.toHex()
                            inflight[key] = IncomingAccumulator(f.id, f.from, dec, spoolDir, limit, direct = true)
                            flowStart(key, f.from.toHex(), listOf(selfIdHex))
                        }
                        is Frame.DirectReject -> {
                            uploadCancel.set(true)
                            setUploadState(_uploadState.value.copy(phase = "error", error = f.reason))
                        }
                        Frame.Ping -> {
                            webSocket.send(Frame.Pong.encode().toByteString())
                        }
                        is Frame.ProbeNotice -> {
                            val now = System.currentTimeMillis()
                            updateProbeState { applyNotice(selfIdHex, f.requester.toHex(), now) }
                        }
                        is Frame.ProbeResult -> {
                            val now = System.currentTimeMillis()
                            updateProbeState { applyResult(selfIdHex, f.results, now) }
                        }
                        is Frame.DeviceListResp -> {
                            updateProbeState { withRoster(f.devices) }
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

            // Declare device metadata (marks this peer probe-capable) and fetch the roster.
            ws.send(Frame.DeviceInfo("phone", "Android ${Build.VERSION.RELEASE}").encode().toByteString())
            ws.send(Frame.DeviceListReq.encode().toByteString())
            if (config.federated) {
                ws.send(Frame.ClusterRelaysReq.encode().toByteString())
            }
            while (true) { ctrlChannel.tryReceive().getOrNull() ?: break }
            val ctrlJob = scope.launch {
                for (f in ctrlChannel) {
                    if (!ws.send(f.encode().toByteString())) break
                }
            }
            while (true) { uploadChannel.tryReceive().getOrNull() ?: break }
            val uploadJob = scope.launch {
                for (req in uploadChannel) {
                    streamDirectUpload(
                        ws, activeRelays.toList(), keys, devId, req.target, req.uris,
                        onStartFlow = { idHex, receivers -> flowStart(idHex, selfIdHex, receivers) },
                        onSenderDone = { idHex ->
                            flowSenderDone(idHex)
                            scope.launch { delay(180_000L); flowClearItem(idHex) }
                        },
                        onAbortFlow = { idHex -> flowClearItem(idHex) },
                    )
                }
            }

            val pingJob = scope.launch {
                while (isActive) {
                    delay(30_000L)
                    if (!ws.send(Frame.Ping.encode().toByteString())) break
                }
            }
            val ticketJob = scope.launch {
                while (isActive && config.federated) {
                    delay(4L * 3600_000L)
                    if (!ws.send(Frame.ClusterRelaysReq.encode().toByteString())) break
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
                        val idHex = itemId.toHex()
                        val createdMs = System.currentTimeMillis()
                        val source = config.deviceName
                        val sha = clip.contentSha256Hex()
                        val others = _probeState.value.devices.map { it.deviceId }.filter { it != selfIdHex }
                        flowStart(idHex, selfIdHex, others)
                        try {
                            ClipStreamer.sendClip(ws, keys, devId, itemId, createdMs, source, clip, activeRelays.toList())
                            ws.send(Frame.TransferDone(itemId, devId, 0).encode().toByteString())
                        } finally {
                            flowSenderDone(idHex)
                            scope.launch { delay(180_000L); flowClearItem(idHex) }
                        }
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
            ticketJob.cancel()
            sendJob.cancel()
            ctrlJob.cancel()
            uploadJob.cancel()
            if (err != null) throw err
        } finally {
            clearRelays()
            inflight.values.forEach { it.abort() }
            inflight.clear()
            flowClearAll()
            if (_state.value.activeRelays != 0) {
                updateState { copy(activeRelays = 0) }
            }
            ws.cancel()
            bundle.client.dispatcher.executorService.shutdown()
            bundle.client.connectionPool.evictAll()
        }
    }

    private fun setUploadState(next: UploadState) {
        _uploadState.value = next
        broadcastIpc(SyncIpc.MSG_UPLOAD) { SyncIpc.uploadToBundle(next) }
    }

    private fun setUploadError(msg: String) {
        setUploadState(_uploadState.value.copy(phase = "error", error = msg))
    }

    private fun queryNameSize(uri: Uri): Pair<String, Long>? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val name = c.getString(0) ?: "file"
                val size = if (c.isNull(1)) -1L else c.getLong(1)
                name to size
            } else null
        }
    }.getOrNull()

    /** Stream SAF documents to one target (or broadcast to all circle devices when
     *  [target] is null). Constant memory (64 KiB buffer) with backpressure. */
    private suspend fun streamDirectUpload(
        ws: WebSocket,
        relays: List<WebSocket>,
        keys: Keys,
        devId: ByteArray,
        target: ByteArray?,
        uris: List<Uri>,
        onStartFlow: (String, Collection<String>) -> Unit,
        onSenderDone: (String) -> Unit,
        onAbortFlow: (String) -> Unit,
    ) {
        uploadCancel.set(false)
        var startedIdHex: String? = null
        var sentAll = false
        try {
            val files = uris.mapNotNull { uri ->
                val ns = queryNameSize(uri) ?: return@mapNotNull null
                if (ns.second < 0) return@mapNotNull null
                Triple(uri, ns.first, ns.second)
            }
            if (files.isEmpty()) { setUploadError("没有可上传的文件（或无法确定大小）"); return }
            val total = files.sumOf { it.third }
            val id = SyCrypto.randomBytes(16)
            val idHex = id.toHex()
            val nameSummary = if (files.size == 1) files[0].second else "${files[0].second} (+${files.size - 1} 个文件)"
            val targetHex = target?.toHex() ?: "__server__"
            setUploadState(UploadState("active", targetHex, nameSummary, total, 0, ""))
            val receivers = if (target != null) {
                listOf(target.toHex())
            } else {
                _probeState.value.devices.map { it.deviceId }.filter { it != selfIdHex }
            }
            startedIdHex = idHex
            onStartFlow(idHex, receivers)
            val enc = StreamEncryptor.create(keys.encKey, id)
            val startTarget = target ?: ByteArray(16) // all-zero target = broadcast direct file transfer
            if (!ws.send(Frame.DirectStart(id, devId, startTarget, enc.prefix).encode().toByteString())) { setUploadError("发送失败"); return }
            val meta = ClipMeta(
                createdUnixMs = System.currentTimeMillis(),
                reps = files.map { Representation("application/octet-stream", it.third, it.second) },
                source = config.deviceName, digest = "", primaryDigest = "",
            )
            var remaining = total
            val metaLast = remaining == 0L
            val (_, metaCt) = enc.sealIndexed(meta.encode(), metaLast)
            ws.send(Frame.ClipChunk(id, metaLast, metaCt).encode().toByteString())

            val activeRelays = mutableListOf<WebSocket>()
            if (total > ClipStreamer.FEDERATED_THRESHOLD && relays.isNotEmpty()) {
                val routeBytes = Frame.RelayRoute(id, target).encode().toByteString()
                for (r in relays) {
                    if (r.send(routeBytes)) activeRelays.add(r)
                }
            }
            val multi = activeRelays.isNotEmpty()

            val buf = ByteArray(CHUNK_SIZE)
            var sentBytes = 0L
            var lastEmitMs = SystemClock.elapsedRealtime()
            for ((uri, _, size) in files) {
                val input = contentResolver.openInputStream(uri) ?: continue
                input.use {
                    var left = size
                    while (left > 0) {
                        if (uploadCancel.get()) {
                            ws.send(Frame.ClipAbort(id).encode().toByteString())
                            activeRelays.forEach { r -> r.send(Frame.ClipAbort(id).encode().toByteString()) }
                            setUploadError("上传已取消"); return
                        }
                        val want = minOf(left, CHUNK_SIZE.toLong()).toInt()
                        var filled = 0
                        while (filled < want) {
                            val n = it.read(buf, filled, want - filled)
                            if (n <= 0) break
                            filled += n
                        }
                        if (filled == 0) break
                        left -= filled; remaining -= filled; sentBytes += filled
                        val last = remaining == 0L
                        val chunk = if (filled == buf.size) buf else buf.copyOf(filled)
                        val (seq, ct) = enc.sealIndexed(chunk, last)
                        if (multi) {
                            val ok = ClipStreamer.dispatchChunk(
                                ws, activeRelays, Frame.ClipChunkSeq(id, seq, last, ct)
                            ) { uploadCancel.get() }
                            if (!ok) {
                                if (uploadCancel.get()) {
                                    ws.send(Frame.ClipAbort(id).encode().toByteString())
                                    activeRelays.forEach { r -> r.send(Frame.ClipAbort(id).encode().toByteString()) }
                                    setUploadError("上传已取消")
                                } else {
                                    setUploadError("连接中断")
                                }
                                return
                            }
                        } else {
                            while (ws.queueSize() > 4L * 1024 * 1024) {
                                delay(20)
                                if (uploadCancel.get()) { ws.send(Frame.ClipAbort(id).encode().toByteString()); setUploadError("上传已取消"); return }
                            }
                            if (!ws.send(Frame.ClipChunk(id, last, ct).encode().toByteString())) { setUploadError("连接中断"); return }
                        }
                        val nowElapsed = SystemClock.elapsedRealtime()
                        if (last || nowElapsed - lastEmitMs >= 150L) {
                            lastEmitMs = nowElapsed
                            setUploadState(_uploadState.value.copy(sent = sentBytes))
                        }
                    }
                }
            }
            // Wait until all queued bytes have actually flushed to the network before
            // declaring sender->server done (otherwise OkHttp's async queue makes the
            // sender animation stop prematurely while still uploading).
            while (!uploadCancel.get() && (ws.queueSize() > 0L || activeRelays.any { it.queueSize() > 0L })) {
                delay(30)
            }
            sentAll = true
            ws.send(Frame.TransferDone(id, devId, 0).encode().toByteString())
            setUploadState(_uploadState.value.copy(phase = "done", sent = total))
            val targetName = if (target == null) {
                "全体设备"
            } else {
                _probeState.value.devices.firstOrNull { it.deviceId == target.toHex() }?.name
                    ?: target.toHex().take(8)
            }
            val preview = "→ $targetName: $nameSummary"
            historyDb.insert(
                HistoryRecord(
                    id = id.toHex(), createdMs = System.currentTimeMillis(), direction = Direction.UP,
                    source = config.deviceName, kind = "file", primaryMime = "application/octet-stream",
                    preview = preview, totalBytes = total, sha256 = "",
                    localUri = files.firstOrNull()?.first?.toString(), localDisplayPath = null, inlineText = null,
                ),
                config.historyMaxItems,
            )
            updateState { copy(lastSummary = preview, historyVersion = historyVersion + 1) }
        } catch (e: Exception) {
            Log.w(TAG, "Direct upload failed", e)
            setUploadError(e.message ?: "上传失败")
        } finally {
            val idHex = startedIdHex
            if (idHex != null) {
                if (sentAll) onSenderDone(idHex) else onAbortFlow(idHex)
            }
        }
    }

    private fun handleDirectReceived(rec: com.sy.android.net.ReceivedClip) {
        val names = mutableListOf<String>()
        var firstSaved: com.sy.android.data.SavedFileResult? = null
        for (rep in rec.clip.reps) {
            val name = rep.fileName ?: continue
            val saved = runCatching {
                storage.saveSyncedFile(rec.createdMs, rec.source, rep.mime, name, rep.payload::openInput, subDir = "Received")
            }.onFailure { Log.w(TAG, "Direct save failed: ${it.message}") }.getOrNull()
            if (saved != null) {
                names.add(saved.fileName)
                if (firstSaved == null) firstSaved = saved
            }
        }
        val totalBytes = rec.clip.totalBytes
        rec.clip.cleanupTemps()
        if (names.isNotEmpty()) {
            val preview = "← ${rec.source}: ${names.joinToString(", ")}"
            historyDb.insert(
                HistoryRecord(
                    id = rec.id.toHex(), createdMs = rec.createdMs, direction = Direction.DOWN,
                    source = rec.source, kind = "file", primaryMime = "application/octet-stream",
                    preview = preview, totalBytes = totalBytes, sha256 = "",
                    localUri = firstSaved?.contentUri?.toString(), localDisplayPath = firstSaved?.displayPath,
                    inlineText = null,
                ),
                config.historyMaxItems,
            )
            updateState { copy(lastSummary = preview, historyVersion = historyVersion + 1) }
            notifyReceived(names)
        }
    }

    private fun notifyReceived(names: List<String>) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = PendingIntent.getActivity(
            this, 10, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sync_tile)
            .setContentTitle("SyClip 收到文件")
            .setContentText(names.joinToString(", "))
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        nm.notify(NOTIF_ID + 1, n)
    }

    private fun reuse(digest: String, size: Long, mime: String, file: Boolean, time: Long,
                      restore: Boolean = true, requireSavedFile: Boolean = false): Boolean {
        for (row in historyDb.findReuseCandidates(size, file, mime, requireSavedFile)) {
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

    private fun updateProbeState(transform: ProbeState.() -> ProbeState) {
        val next = _probeState.value.transform()
        _probeState.value = next
        next.persist(this)
        broadcastIpc(SyncIpc.MSG_PROBE) { Bundle().apply { putString("json", next.toJsonString()) } }
    }

    private fun updateState(transform: SyncServiceState.() -> SyncServiceState) {
        val next = _state.value.transform()
        _state.value = next
        if (next.running) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(next))
        }
        broadcastIpc(SyncIpc.MSG_STATE) { SyncIpc.stateToBundle(next, processStartMs) }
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
        stopSync()
        ipcClients.clear()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder = ipcMessenger.binder

    private fun handleProbeRequest(target: ByteArray?) {
        if (_state.value.connected) {
            ctrlChannel.trySend(Frame.ProbeReq(target))
        } else {
            val now = System.currentTimeMillis()
            updateProbeState { record(selfIdHex, EventKind.REQUEST, now, false) }
        }
    }

    private fun handleUploadRequest(target: ByteArray?, uris: List<Uri>) {
        if (_state.value.connected) {
            uploadChannel.trySend(UploadRequest(target, uris))
        } else {
            setUploadState(UploadState("error", target?.toHex() ?: "__server__", "", 0, 0, "未连接服务器"))
        }
    }

    companion object {
        const val ACTION_START = "com.sy.android.ACTION_START"
        const val ACTION_STOP = "com.sy.android.ACTION_STOP"
        const val ACTION_TOGGLE_PAUSE = "com.sy.android.ACTION_TOGGLE_PAUSE"
        const val ACTION_UPLOAD_NOW = "com.sy.android.ACTION_UPLOAD_NOW"
        const val ACTION_RELOAD_BACKEND = "com.sy.android.ACTION_RELOAD_BACKEND"
        const val ACTION_RECONNECT = "com.sy.android.ACTION_RECONNECT"
        const val ACTION_PUSH_URI = "com.sy.android.ACTION_PUSH_URI"
        const val ACTION_DIRECT_UPLOAD = "com.sy.android.ACTION_DIRECT_UPLOAD"
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_TARGET = "extra_target"

        private val _state = MutableStateFlow(SyncServiceState())
        val state: StateFlow<SyncServiceState> = _state.asStateFlow()

        private val _probeState = MutableStateFlow(ProbeState())
        val probeState: StateFlow<ProbeState> = _probeState.asStateFlow()
        /** Process start; responses newer than this were witnessed live this session. */
        val processStartMs: Long = System.currentTimeMillis()
        private var appContext: Context? = null
        private var selfIdHex: String = ""
        private val ctrlChannel = Channel<Frame>(Channel.BUFFERED)

        /** Request a one-shot probe. target=null means all other devices. */
        fun requestProbe(target: ByteArray?) {
            if (_state.value.connected) {
                ctrlChannel.trySend(Frame.ProbeReq(target))
            } else {
                val now = System.currentTimeMillis()
                _probeState.value = _probeState.value.record(selfIdHex, EventKind.REQUEST, now, false)
                appContext?.let { _probeState.value.persist(it) }
            }
        }

        fun refreshDevices() {
            if (_state.value.connected) ctrlChannel.trySend(Frame.DeviceListReq)
        }

        fun kickDevice(target: ByteArray) {
            if (_state.value.connected) ctrlChannel.trySend(Frame.KickDevice(target))
        }

        private val _uploadState = MutableStateFlow(UploadState())
        val uploadState: StateFlow<UploadState> = _uploadState.asStateFlow()
        private val uploadChannel = Channel<UploadRequest>(Channel.BUFFERED)
        private val uploadCancel = AtomicBoolean(false)

        /** Request a targeted upload of [uris] to [target] (or null to broadcast to all). */
        fun requestUpload(target: ByteArray?, uris: List<Uri>) {
            if (_state.value.connected) {
                uploadChannel.trySend(UploadRequest(target, uris))
            } else {
                _uploadState.value = UploadState("error", target?.toHex() ?: "__server__", "", 0, 0, "未连接服务器")
            }
        }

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
