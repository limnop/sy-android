package com.sy.android.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.sy.android.service.SyncForegroundService

class ShareUploadActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleShare(intent)
        finish()
    }

    private fun handleShare(intent: Intent?) {
        if (intent == null) return
        val svcIntent = Intent(this, SyncForegroundService::class.java).setAction(SyncForegroundService.ACTION_PUSH_URI)
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (uri != null) {
                    if (uri.scheme != "content") return
                    svcIntent.data = uri
                    svcIntent.putExtra(SyncForegroundService.EXTRA_URI, uri)
                    svcIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else if (!text.isNullOrEmpty()) {
                    svcIntent.putExtra(SyncForegroundService.EXTRA_TEXT, text)
                } else {
                    return
                }
            }
            Intent.ACTION_PROCESS_TEXT -> {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
                if (text.isNullOrEmpty()) return
                svcIntent.putExtra(SyncForegroundService.EXTRA_TEXT, text)
            }
            else -> return
        }
        ContextCompat.startForegroundService(this, svcIntent)
        Toast.makeText(this, "已加入同步上传队列", Toast.LENGTH_SHORT).show()
    }
}
