package com.sy.android.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.sy.android.clipboard.byteDigest
import com.sy.android.proto.toHex
import java.io.InputStream
import java.security.MessageDigest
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

    /** Mirrors sy-linux `sanitize_file_name`: keep the base name, never escape the directory. */
    fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .filter { it != '\u0000' && !it.isISOControl() }
            .trim().trimStart('.')
        return if (base.isEmpty() || base == "." || base == "..") "file" else base.take(200)
    }

    /** Keep the original file name; content-conflicting duplicates get `-2`, `-3`… before the extension. */
    fun buildNamedFileName(originalFileName: String, seq: Int = 1): String {
        val name = sanitizeFileName(originalFileName)
        if (seq <= 1) return name
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)}-$seq${name.substring(dot)}" else "$name-$seq"
    }
}

class FileStorage(
    private val context: Context,
    private val config: SyConfig,
) {
    /**
     * Persists a synced file/image into:
     * 1) The user-selected SAF tree directory (`ACTION_OPEN_DOCUMENT_TREE`), if set and accessible;
     * 2) Otherwise, the default `Download/SyClip/` folder via MediaStore.Downloads.
     *
     * Named files keep their original name: an existing file with the same name
     * and identical content is reused; a different-content clash gets `-2`, `-3`…
     * Unnamed content (clipboard images) keeps `YYYYMMDD-HHMMSS-<source>.<ext>`.
     */
    fun saveSyncedFile(
        createdMs: Long,
        source: String,
        mime: String,
        originalFileName: String?,
        openInput: () -> InputStream,
        subDir: String? = null,
    ): SavedFileResult {
        val ext = FileNaming.extractExtension(originalFileName, mime)
        val cleanMime = mime.substringBefore(';').trim().ifEmpty { "application/octet-stream" }
        val named = originalFileName?.takeIf { it.isNotBlank() }
        // Computed at most once, only when a same-name file actually exists.
        val incoming: Pair<Long, String> by lazy { digestAndCount(openInput) }

        // 1. Try user-selected SAF tree URI first
        val treeUri = config.storageTreeUri
        if (treeUri != null) {
            val saved = runCatching {
                saveToSafTree(treeUri, createdMs, source, ext, cleanMime, named, openInput, subDir) { incoming }
            }.getOrNull()
            if (saved != null) return saved
        }

        // 2. Default: create/use Download/SyClip via MediaStore.Downloads
        return saveToDownloadsDefault(createdMs, source, ext, cleanMime, named, openInput, subDir) { incoming }
    }

    /** SHA-256 plus byte count of the incoming payload, in one pass. */
    private fun digestAndCount(open: () -> InputStream): Pair<Long, String> {
        val md = MessageDigest.getInstance("SHA-256")
        var count = 0L
        open().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                count += n
            }
        }
        return count to md.digest().toHex()
    }

    private fun uriSha256(uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.byteDigest() }
    }.getOrNull()

    private fun saveToSafTree(
        treeUri: Uri,
        createdMs: Long,
        source: String,
        ext: String,
        mime: String,
        originalFileName: String?,
        openInput: () -> InputStream,
        subDir: String?,
        incoming: () -> Pair<Long, String>,
    ): SavedFileResult? {
        val root0 = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        if (!root0.canWrite()) return null
        val root = if (subDir != null) {
            (root0.findFile(subDir)?.takeIf { it.isDirectory } ?: root0.createDirectory(subDir)) ?: return null
        } else root0

        fun nameFor(seq: Int) =
            if (originalFileName != null) FileNaming.buildNamedFileName(originalFileName, seq)
            else FileNaming.buildFileName(createdMs, source, ext, seq)

        var seq = 1
        var fileName = nameFor(seq)
        var existing = root.findFile(fileName)
        while (existing != null && seq < 1000) {
            if (originalFileName != null && existing.isFile) {
                val (len, sha) = incoming()
                if (existing.length() == len && uriSha256(existing.uri) == sha) {
                    val name = existing.name ?: fileName
                    return SavedFileResult(name, existing.uri, "${config.storageDisplayLabel}/$name")
                }
            }
            seq++
            fileName = nameFor(seq)
            existing = root.findFile(fileName)
        }

        // Passing octet-stream avoids DocumentProvider auto-appending a duplicate extension.
        val doc = root.createFile("application/octet-stream", fileName) ?: return null
        openInput().use { input ->
            context.contentResolver.openOutputStream(doc.uri)?.use { out ->
                input.copyTo(out)
            } ?: return null
        }
        val name = doc.name ?: fileName
        val display = "${config.storageDisplayLabel}/$name"
        return SavedFileResult(name, doc.uri, display)
    }

    private fun saveToDownloadsDefault(
        createdMs: Long,
        source: String,
        ext: String,
        mime: String,
        originalFileName: String?,
        openInput: () -> InputStream,
        subDir: String?,
        incoming: () -> Pair<Long, String>,
    ): SavedFileResult {
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/SyClip" + (subDir?.let { "/$it" } ?: "")
        val resolver = context.contentResolver

        var fileName = FileNaming.buildFileName(createdMs, source, ext, 1)
        if (originalFileName != null) {
            var seq = 1
            while (seq < 1000) {
                fileName = FileNaming.buildNamedFileName(originalFileName, seq)
                val existing = findExistingDownload(relPath, fileName)
                if (existing == null) break
                val (len, sha) = incoming()
                if (existing.second == len && uriSha256(existing.first) == sha) {
                    return SavedFileResult(fileName, existing.first, "Download/SyClip/$fileName")
                }
                seq++
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, relPath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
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

    /** Finds our own previously saved file in Download/SyClip; returns uri and size. */
    private fun findExistingDownload(relPath: String, fileName: String): Pair<Uri, Long>? {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        return runCatching {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.SIZE),
                "${MediaStore.Downloads.RELATIVE_PATH}=? AND ${MediaStore.Downloads.DISPLAY_NAME}=?",
                arrayOf("$relPath/", fileName),
                null,
            )?.use { c ->
                if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) to c.getLong(1)
                else null
            }
        }.getOrNull()
    }
}
