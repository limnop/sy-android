package com.sy.android.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

class StandardClipboardBackend(context: Context) : ClipboardBackend {
    override val name: String = "标准 ClipboardManager"

    private val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null

    override fun start(onChanged: () -> Unit) {
        stop()
        val l = ClipboardManager.OnPrimaryClipChangedListener { onChanged() }
        listener = l
        cm.addPrimaryClipChangedListener(l)
    }

    override fun stop() {
        listener?.let { runCatching { cm.removePrimaryClipChangedListener(it) } }
        listener = null
    }

    override fun readPrimaryClip(): ClipData? = runCatching { cm.primaryClip }.getOrNull()

    fun writePrimaryClip(clipData: ClipData) {
        cm.setPrimaryClip(clipData)
    }
}
