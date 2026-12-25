package com.sy.android.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Size
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sy.android.data.HistoryRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_EDGE = 800

private sealed interface Preview {
    data class Picture(val bitmap: Bitmap, val label: String) : Preview
    data class Message(val text: String) : Preview
}

@Composable
internal fun HistoryPreview(record: HistoryRecord) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var preview by remember(record.id) { mutableStateOf<Preview?>(null) }

    // Load only while visible (STARTED); release decoded Bitmap when backgrounded or disposed.
    LaunchedEffect(record.id, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val loaded = withContext(Dispatchers.IO) {
                try {
                    loadPreview(context, record)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Preview.Message("无法预览，请检查文件是否存在且可读取")
                }
            }
            preview = loaded
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                val old = preview
                preview = null
                if (old is Preview.Picture && !old.bitmap.isRecycled) {
                    old.bitmap.recycle()
                }
            }
        }
    }

    DisposableEffect(record.id) {
        onDispose {
            val old = preview
            preview = null
            if (old is Preview.Picture && !old.bitmap.isRecycled) {
                old.bitmap.recycle()
            }
        }
    }

    val area = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
    when (val result = preview) {
        null -> LinearProgressIndicator(modifier = area)
        is Preview.Picture -> if (!result.bitmap.isRecycled) {
            Image(
                result.bitmap.asImageBitmap(), result.label,
                modifier = area.heightIn(max = 340.dp),
            )
        }
        is Preview.Message -> Text(
            result.text, modifier = area, style = MaterialTheme.typography.bodySmall,
            maxLines = 10, overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun loadPreview(context: Context, record: HistoryRecord): Preview {
    val resolver = context.contentResolver
    val uri = Uri.parse(requireNotNull(record.localUri))
    val extension = record.preview.substringAfterLast('.', "").lowercase()
    val mime = sequenceOf(record.primaryMime, resolver.getType(uri),
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension))
        .filterNotNull().map { it.substringBefore(';').lowercase() }
        .firstOrNull { it.startsWith("image/") || it.startsWith("video/") ||
            it.startsWith("text/") || it == "application/pdf" }.orEmpty()

    return when {
        mime.startsWith("image/") -> {
            val source = ImageDecoder.createSource(resolver, uri)
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
                val size = info.size
                val ratio = MAX_EDGE.toDouble() / maxOf(size.width, size.height)
                if (ratio < 1) decoder.setTargetSize(
                    (size.width * ratio).toInt().coerceAtLeast(1),
                    (size.height * ratio).toInt().coerceAtLeast(1),
                )
            }
            Preview.Picture(bitmap, "图片预览")
        }
        mime.startsWith("video/") -> {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val cover = retriever.getScaledFrameAtTime(
                    -1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, MAX_EDGE, MAX_EDGE,
                )
                Preview.Picture(requireNotNull(cover), "视频封面")
            } finally {
                retriever.release()
            }
        }
        mime == "application/pdf" -> {
            requireNotNull(resolver.openFileDescriptor(uri, "r")).use { fd ->
                PdfRenderer(fd).use { pdf ->
                    pdf.openPage(0).use { page ->
                        val scale = MAX_EDGE.toDouble() / maxOf(page.width, page.height)
                        val bitmap = Bitmap.createBitmap(
                            (page.width * scale).toInt().coerceAtLeast(1),
                            (page.height * scale).toInt().coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888,
                        )
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        Preview.Picture(bitmap, "PDF 首页")
                    }
                }
            }
        }
        mime.startsWith("text/") -> {
            val chars = CharArray(2048)
            val count = requireNotNull(resolver.openInputStream(uri)).bufferedReader().use { it.read(chars) }
            Preview.Message(if (count > 0) String(chars, 0, count) else "空文件")
        }
        else -> {
            val thumbnail = runCatching { resolver.loadThumbnail(uri, Size(640, 640), null) }.getOrNull()
            if (thumbnail != null) Preview.Picture(thumbnail, "文件预览")
            else Preview.Message("此文件没有可用的缩略图")
        }
    }
}
