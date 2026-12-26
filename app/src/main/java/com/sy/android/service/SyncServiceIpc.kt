package com.sy.android.service

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.core.content.ContextCompat
import com.sy.android.data.ProbeState
import com.sy.android.data.UploadState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object SyncIpc {
    const val MSG_REGISTER = 1
    const val MSG_UNREGISTER = 2
    const val MSG_REQUEST_PROBE = 3
    const val MSG_REFRESH_DEVICES = 4
    const val MSG_KICK_DEVICE = 5

    const val MSG_STATE = 101
    const val MSG_PROBE = 102
    const val MSG_UPLOAD = 103

    fun stateToBundle(st: SyncServiceState, processStartMs: Long): Bundle = Bundle().apply {
        putBoolean("running", st.running)
        putBoolean("connected", st.connected)
        putBoolean("paused", st.paused)
        putString("backendName", st.backendName)
        putString("statusText", st.statusText)
        putString("lastSummary", st.lastSummary)
        putLong("historyVersion", st.historyVersion)
        putString("activeSendIds", st.activeSendIds)
        putString("activeRecvIds", st.activeRecvIds)
        putInt("activeRelays", st.activeRelays)
        putLong("processStartMs", processStartMs)
    }

    fun bundleToState(b: Bundle): Pair<SyncServiceState, Long> =
        SyncServiceState(
            running = b.getBoolean("running"),
            connected = b.getBoolean("connected"),
            paused = b.getBoolean("paused"),
            backendName = b.getString("backendName", "未启动"),
            statusText = b.getString("statusText", "未运行"),
            lastSummary = b.getString("lastSummary", "等待剪贴板同步..."),
            historyVersion = b.getLong("historyVersion"),
            activeSendIds = b.getString("activeSendIds", ""),
            activeRecvIds = b.getString("activeRecvIds", ""),
            activeRelays = b.getInt("activeRelays", 0),
        ) to b.getLong("processStartMs", 0L)

    fun uploadToBundle(u: UploadState): Bundle = Bundle().apply {
        putString("phase", u.phase)
        putString("target", u.target)
        putString("name", u.name)
        putLong("total", u.total)
        putLong("sent", u.sent)
        putString("error", u.error)
    }

    fun bundleToUpload(b: Bundle): UploadState = UploadState(
        phase = b.getString("phase", "idle"),
        target = b.getString("target", ""),
        name = b.getString("name", ""),
        total = b.getLong("total"),
        sent = b.getLong("sent"),
        error = b.getString("error", ""),
    )
}

/**
 * UI-process client for [SyncForegroundService].
 * Binds only while the Activity is visible (onStart..onStop), so the background
 * sync process sends zero IPC traffic while the UI is backgrounded.
 */
class SyncServiceClient(context: Context) {
    private val appContext = context.applicationContext

    private val _state = MutableStateFlow(SyncServiceState())
    val state: StateFlow<SyncServiceState> = _state.asStateFlow()

    private val _probeState = MutableStateFlow(ProbeState.load(appContext))
    val probeState: StateFlow<ProbeState> = _probeState.asStateFlow()

    private val _uploadState = MutableStateFlow(UploadState())
    val uploadState: StateFlow<UploadState> = _uploadState.asStateFlow()

    private val _serviceStartMs = MutableStateFlow(0L)
    val serviceStartMs: StateFlow<Long> = _serviceStartMs.asStateFlow()

    private var serviceMessenger: Messenger? = null
    private var bound = false

    private val incomingMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val data = msg.data ?: return
            when (msg.what) {
                SyncIpc.MSG_STATE -> {
                    val (st, startMs) = SyncIpc.bundleToState(data)
                    _state.value = st
                    if (startMs > 0L) _serviceStartMs.value = startMs
                }
                SyncIpc.MSG_PROBE -> {
                    val raw = data.getString("json") ?: return
                    _probeState.value = ProbeState.fromJsonString(raw)
                }
                SyncIpc.MSG_UPLOAD -> {
                    _uploadState.value = SyncIpc.bundleToUpload(data)
                }
            }
        }
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val remote = Messenger(binder)
            serviceMessenger = remote
            sendToService(SyncIpc.MSG_REGISTER)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            serviceMessenger = null
        }
    }

    fun bind() {
        if (bound) return
        val intent = Intent(appContext, SyncForegroundService::class.java)
        bound = runCatching {
            appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
    }

    fun unbind() {
        if (!bound) return
        sendToService(SyncIpc.MSG_UNREGISTER)
        runCatching { appContext.unbindService(connection) }
        serviceMessenger = null
        bound = false
    }

    fun requestProbe(target: ByteArray?) {
        val bundle = Bundle().apply {
            if (target != null) putByteArray("target", target)
        }
        sendToService(SyncIpc.MSG_REQUEST_PROBE, bundle)
    }

    fun refreshDevices() {
        sendToService(SyncIpc.MSG_REFRESH_DEVICES)
    }

    fun kickDevice(target: ByteArray) {
        val bundle = Bundle().apply { putByteArray("target", target) }
        sendToService(SyncIpc.MSG_KICK_DEVICE, bundle)
    }

    fun requestUpload(target: ByteArray?, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val intent = Intent(appContext, SyncForegroundService::class.java)
            .setAction(SyncForegroundService.ACTION_DIRECT_UPLOAD)
            .apply {
                if (target != null) putExtra(SyncForegroundService.EXTRA_TARGET, target)
            }
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val clip = ClipData.newRawUri("upload", uris[0])
        for (i in 1 until uris.size) {
            clip.addItem(ClipData.Item(uris[i]))
        }
        intent.clipData = clip
        ContextCompat.startForegroundService(appContext, intent)
    }

    private fun sendToService(what: Int, data: Bundle? = null) {
        val remote = serviceMessenger ?: return
        val msg = Message.obtain(null, what).apply {
            replyTo = incomingMessenger
            if (data != null) this.data = data
        }
        runCatching { remote.send(msg) }
    }
}
