package com.sy.android.clipboard

import com.sy.android.proto.toHex
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

const val INLINE_THRESHOLD: Long = 64L * 1024L

sealed class ClipPayload {
    data class Mem(val bytes: ByteArray) : ClipPayload()
    data class TempFile(val file: File) : ClipPayload()

    fun openInput(): InputStream = when (this) {
        is Mem -> ByteArrayInputStream(bytes)
        is TempFile -> FileInputStream(file)
    }

    fun readPrefix(max: Int): ByteArray = when (this) {
        is Mem -> if (bytes.size <= max) bytes else bytes.copyOf(max)
        is TempFile -> FileInputStream(file).use { input ->
            val buf = ByteArray(max)
            val n = input.read(buf)
            if (n <= 0) ByteArray(0) else if (n == max) buf else buf.copyOf(n)
        }
    }

    fun deleteIfTemp() {
        if (this is TempFile) file.delete()
    }
}

data class ClipRep(
    val mime: String,
    val len: Long,
    val fileName: String? = null,
    val payload: ClipPayload,
    val originalUri: String? = null,
)

data class ClipItem(
    val reps: List<ClipRep>,
    val fromShare: Boolean = false,
) {
    val totalBytes: Long get() = reps.sumOf { it.len }

    fun isFiles(): Boolean = reps.isNotEmpty() && reps.all { it.fileName != null }

    fun primaryBinary() = reps.firstOrNull { it.fileName != null }
        ?: reps.firstOrNull { it.mime.startsWith("image/") }
        ?: reps.firstOrNull { !it.mime.startsWith("text/") }

    fun transferDigest(): String {
        val rep = reps.singleOrNull() ?: return contentSha256Hex()
        return rep.payload.openInput().use { it.byteDigest() }
    }

    fun contentSha256Hex(): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        for (r in reps) {
            md.update(r.mime.toByteArray(Charsets.UTF_8))
            md.update(0)
            r.fileName?.let { md.update(it.toByteArray(Charsets.UTF_8)) }
            md.update(0)
            // Little-endian u64 len matching sy-linux/src/clip.rs
            var len = r.len
            for (i in 0 until 8) {
                md.update((len and 0xFF).toByte())
                len = len ushr 8
            }
            r.payload.openInput().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
        }
        return md.digest().toHex()
    }

    fun cleanupTemps() {
        reps.forEach { it.payload.deleteIfTemp() }
    }
}

fun InputStream.byteDigest(): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        hash.update(buffer, 0, n)
    }
    return hash.digest().toHex()
}
