package com.sy.android.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.sy.android.data.FileStorage
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicLong

interface ClipboardBackend {
    val name: String
    fun start(onChanged: () -> Unit)
    fun stop()
    fun readPrimaryClip(): ClipData?
}

object ClipDataConverter {
    private val seq = AtomicLong(1)

    fun isSensitive(clipData: ClipData): Boolean {
        val extras = clipData.description?.extras ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)) return true
        }
        return extras.getBoolean("android.content.extra.IS_SENSITIVE", false)
    }

    fun fromClipData(
        context: Context,
        clipData: ClipData,
        maxItemBytes: Long,
        spoolDir: File,
        ignoreSensitive: Boolean,
    ): ClipItem? {
        if (clipData.itemCount <= 0) return null
        if (ignoreSensitive && isSensitive(clipData)) return null

        val reps = mutableListOf<ClipRep>()
        for (i in 0 until clipData.itemCount) {
            val item = clipData.getItemAt(i)
            val uri = item.uri
            if (uri != null) {
                val rep = readUriRep(context, uri, maxItemBytes, spoolDir)
                if (rep != null) reps.add(rep)
            } else {
                val text = item.text?.toString()
                if (!text.isNullOrEmpty()) {
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    if (bytes.size <= maxItemBytes) {
                        reps.add(ClipRep("text/plain;charset=utf-8", bytes.size.toLong(), null, payloadForBytes(bytes, spoolDir)))
                    }
                }
                val html = item.htmlText
                if (!html.isNullOrEmpty()) {
                    val bytes = html.toByteArray(Charsets.UTF_8)
                    if (bytes.size <= maxItemBytes) {
                        reps.add(ClipRep("text/html", bytes.size.toLong(), null, payloadForBytes(bytes, spoolDir)))
                    }
                }
            }
        }
        return if (reps.isEmpty()) null else ClipItem(reps)
    }

    private fun payloadForBytes(bytes: ByteArray, spoolDir: File): ClipPayload {
        if (bytes.size <= INLINE_THRESHOLD) return ClipPayload.Mem(bytes)
        spoolDir.mkdirs()
        val tmp = File(spoolDir, "txt-${seq.incrementAndGet()}.tmp")
        tmp.writeBytes(bytes)
        return ClipPayload.TempFile(tmp)
    }

    fun readUriRep(
        context: Context,
        uri: Uri,
        maxItemBytes: Long,
        spoolDir: File,
    ): ClipRep? {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val fileName = queryDisplayName(context, uri)
        val input = runCatching { resolver.openInputStream(uri) }.getOrNull() ?: return null
        spoolDir.mkdirs()
        val tmp = File(spoolDir, "up-${seq.incrementAndGet()}.tmp")
        var total = 0L
        try {
            input.use { src ->
                FileOutputStream(tmp).use { dst ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = src.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > maxItemBytes) {
                            tmp.delete()
                            return null
                        }
                        dst.write(buf, 0, n)
                    }
                }
            }
        } catch (_: Exception) {
            tmp.delete()
            return null
        }

        val isImage = mime.startsWith("image/")
        val repFileName = if (isImage) null else (fileName ?: "file")
        val payload = if (total <= INLINE_THRESHOLD) {
            val bytes = tmp.readBytes()
            tmp.delete()
            ClipPayload.Mem(bytes)
        } else {
            ClipPayload.TempFile(tmp)
        }
        return ClipRep(mime, total, repFileName, payload, uri.toString())
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    /**
     * Converts a received ClipItem into Android ClipData + persists files/images to FileStorage.
     * Named files keep their original name (different-content clashes get `-2`, `-3`…);
     * unnamed images use `YYYYMMDD-HHMMSS-<source>.<ext>`.
     */
    fun materializeForAndroid(
        context: Context,
        clip: ClipItem,
        createdMs: Long,
        source: String,
        storage: FileStorage,
    ): MaterializedClip {
        // 1. Files or images -> save to Download/SyClip or SAF folder, expose saved URI to clipboard
        val binaryRep = clip.primaryBinary()

        if (binaryRep != null) {
            val saved = storage.saveSyncedFile(
                createdMs = createdMs,
                source = source,
                mime = binaryRep.mime,
                originalFileName = binaryRep.fileName,
                openInput = { binaryRep.payload.openInput() },
            )
            val clipData = ClipData.newUri(context.contentResolver, saved.fileName, saved.contentUri)
            val kind = if (binaryRep.fileName != null) "file" else if (binaryRep.mime.startsWith("image/")) "image" else "other"
            return MaterializedClip(
                clipData = clipData,
                kind = kind,
                primaryMime = binaryRep.mime,
                preview = saved.fileName,
                localUri = saved.contentUri.toString(),
                localDisplayPath = saved.displayPath,
                inlineText = null,
            )
        }

        // 2. Text / HTML
        val plain = clip.reps.firstOrNull { it.mime.startsWith("text/plain") } ?: clip.reps.first()
        val text = plain.payload.openInput().use { it.readBytes().toString(Charsets.UTF_8) }
        val htmlRep = clip.reps.firstOrNull { it.mime.startsWith("text/html") }
        val clipData = if (htmlRep != null) {
            val html = htmlRep.payload.openInput().use { it.readBytes().toString(Charsets.UTF_8) }
            ClipData.newHtmlText("sy", text, html)
        } else {
            ClipData.newPlainText("sy", text)
        }
        val preview = text.replace('\n', ' ').replace('\r', ' ').take(120)
        return MaterializedClip(
            clipData = clipData,
            kind = "text",
            primaryMime = plain.mime,
            preview = preview,
            localUri = null,
            localDisplayPath = null,
            inlineText = if (text.length <= 64 * 1024) text else text.take(64 * 1024),
        )
    }
}

data class MaterializedClip(
    val clipData: ClipData,
    val kind: String,
    val primaryMime: String,
    val preview: String,
    val localUri: String?,
    val localDisplayPath: String?,
    val inlineText: String?,
)
