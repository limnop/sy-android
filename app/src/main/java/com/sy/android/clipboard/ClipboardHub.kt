package com.sy.android.clipboard

import android.content.ClipData
import android.content.Context
import android.util.Log
import com.sy.android.data.BackendPreference
import com.sy.android.data.SyConfig
import java.io.File
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "SyClipHub"

class ClipboardHub(
    private val context: Context,
    private val config: SyConfig,
) {
    private val standard = StandardClipboardBackend(context)
    private val shizuku = ShizukuClipboardBackend(context)
    private var active: ClipboardBackend? = null
    private val lastWrittenSha = AtomicReference<String?>(null)
    private val lastReadSha = AtomicReference<String?>(null)

    val activeBackendName: String
        get() = active?.name ?: "手动模式"

    private val spoolDir: File
        get() = File(context.cacheDir, "spool").apply { mkdirs() }

    fun start(onLocalClip: (ClipItem) -> Unit) {
        stop()
        val chosen: ClipboardBackend? = when (config.backendPreference) {
            BackendPreference.AUTO -> if (ShizukuClipboardBackend.isAvailable()) shizuku else standard
            BackendPreference.SHIZUKU -> if (ShizukuClipboardBackend.isAvailable()) shizuku else null
            BackendPreference.STANDARD -> standard
            BackendPreference.MANUAL -> null
        }
        active = chosen
        Log.i(TAG, "Starting clipboard monitor with backend: ${activeBackendName}")
        chosen?.start {
            val item = readCurrentClipItem() ?: return@start
            val sha = item.transferDigest()
            if (sha == lastWrittenSha.get() || sha == lastReadSha.get()) {
                item.cleanupTemps()
                return@start
            }
            lastWrittenSha.set(null)
            lastReadSha.set(sha)
            onLocalClip(item)
        }
    }

    fun stop() {
        active?.stop()
        active = null
    }

    fun readCurrentClipItem(forceStandard: Boolean = false): ClipItem? {
        val clipData = if (forceStandard) {
            standard.readPrimaryClip()
        } else {
            active?.readPrimaryClip() ?: standard.readPrimaryClip()
        } ?: return null
        return ClipDataConverter.fromClipData(
            context = context,
            clipData = clipData,
            maxItemBytes = config.maxItemBytes,
            spoolDir = spoolDir,
            ignoreSensitive = config.ignoreSensitive,
        )
    }

    fun writeClipData(clipData: ClipData, contentShaHex: String) {
        lastWrittenSha.set(contentShaHex)
        lastReadSha.set(contentShaHex)
        standard.writePrimaryClip(clipData)
    }
}
