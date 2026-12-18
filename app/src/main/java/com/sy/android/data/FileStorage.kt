package com.sy.android.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SavedFileResult(
    val fileName: String,
    val contentUri: Uri,
    val displayPath: String,
)

object FileNaming {
    private val tsFmt = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    }

    fun formatTimestamp(createdMs: Long): String = tsFmt.get()!!.format(Date(createdMs))

    fun sanitizeSource(raw: String): String {
        val sb = StringBuilder()
        for (c in raw.trim()) {
            if (c.isLetterOrDigit() || c == '_' || c == '-') {
                sb.append(c)
            } else {
                sb.append('_')
            }
        }
        val trimmed = sb.toString().trim('_', '-')
        return if (trimmed.isEmpty()) "unknown" else trimmed.take(32)
    }

    fun extractExtension(rawFileName: String?, mime: String): String {
        if (!rawFileName.isNullOrBlank()) {
            val base = rawFileName.substringAfterLast('/').substringAfterLast('\\')
            val dot = base.lastIndexOf('.')
            if (dot > 0 && dot < base.length - 1) {
                val ext = base.substring(dot + 1)
                    .filter { it.isLetterOrDigit() }
                    .take(16)
                    .lowercase(Locale.US)
                if (ext.isNotEmpty()) return ext
            }
        }
        return mimeToExt(mime)
    }

    fun mimeToExt(mime: String): String = when (mime.substringBefore(';').trim().lowercase(Locale.US)) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/svg+xml" -> "svg"
        "image/bmp" -> "bmp"
        "text/html" -> "html"
        "text/plain" -> "txt"
        "application/pdf" -> "pdf"
        "application/zip" -> "zip"
        "video/mp4" -> "mp4"
        "audio/mpeg" -> "mp3"
        else -> "bin"
    }

    fun buildBaseName(createdMs: Long, source: String): String =
        "${formatTimestamp(createdMs)}-${sanitizeSource(source)}"

    fun buildFileName(createdMs: Long, source: String, ext: String, seq: Int = 1): String {
        val base = buildBaseName(createdMs, source)
        return if (seq <= 1) "$base.$ext" else "$base-$seq.$ext"
    }
}

class FileStorage(
    private val context: Context,
    private val config: SyConfig,
) {
    /**
     * Persists a synced file/image using `YYYYMMDD-HHMMSS-<source>.<ext>` into:
     * 1) The user-selected SAF tree directory (`ACTION_OPEN_DOCUMENT_TREE`), if set and accessible;
     * 2) Otherwise, the default `Download/SyClip/` folder via MediaStore.Downloads.
     */
    fun saveSyncedFile(
        createdMs: Long,
        source: String,
        mime: String,
        originalFileName: String?,
        openInput: () -> InputStream,
    ): SavedFileResult {
        val ext = FileNaming.extractExtension(originalFileName, mime)
        val cleanMime = mime.substringBefore(';').trim().ifEmpty { "application/octet-stream" }

        // 1. Try user-selected SAF tree URI first
        val treeUri = config.storageTreeUri
        if (treeUri != null) {
            val saved = runCatching {
                saveToSafTree(treeUri, createdMs, source, ext, cleanMime, openInput)
            }.getOrNull()
            if (saved != null) return saved
        }

        // 2. Default: create/use Download/SyClip via MediaStore.Downloads
        return saveToDownloadsDefault(createdMs, source, ext, cleanMime, openInput)
    }

    private fun saveToSafTree(
        treeUri: Uri,
        createdMs: Long,
        source: String,
        ext: String,
        mime: String,
        openInput: () -> InputStream,
    ): SavedFileResult? {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        if (!root.canWrite()) return null

        var seq = 1
        var fileName = FileNaming.buildFileName(createdMs, source, ext, seq)
        while (root.findFile(fileName) != null && seq < 1000) {
            seq++
            fileName = FileNaming.buildFileName(createdMs, source, ext, seq)
        }

        // Passing octet-stream avoids DocumentProvider auto-appending a duplicate extension.
        val doc = root.createFile("application/octet-stream", fileName) ?: return null
        openInput().use { input ->
            context.contentResolver.openOutputStream(doc.uri)?.use { out ->
                input.copyTo(out)
            } ?: return null
        }
        val display = "${config.storageDisplayLabel}/$fileName"
        return SavedFileResult(fileName, doc.uri, display)
    }

    private fun saveToDownloadsDefault(
        createdMs: Long,
        source: String,
        ext: String,
        mime: String,
        openInput: () -> InputStream,
    ): SavedFileResult {
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/SyClip"
        val fileName = FileNaming.buildFileName(createdMs, source, ext, 1)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, relPath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Failed to insert into MediaStore.Downloads")

        try {
            openInput().use { input ->
                resolver.openOutputStream(uri)?.use { out ->
                    input.copyTo(out)
                } ?: error("Failed to open output stream for $uri")
            }
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }

        return SavedFileResult(fileName, uri, "Download/SyClip/$fileName")
    }

}
