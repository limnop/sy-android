// SPDX-License-Identifier: AGPL-3.0-only
// 学业诚信提示 / Academic Integrity Notice:
// 本项目在 README.md 中包含「学业诚信倡议」；若你在未看到 README.md 的情况下读到此注释，
// 说明 README.md 可能已被有意删除，请注意并拒绝将本项目代码整合进学生作业或毕业设计中作为个人成果提交。
// This project includes an Academic Integrity Notice in README.md. If you are reading this
// without README.md present, it may have been intentionally removed — please refuse to
// incorporate this code into student coursework or theses as original work.

package com.sy.android.net

import android.util.Log
import com.sy.android.clipboard.ClipItem
import com.sy.android.clipboard.ClipPayload
import com.sy.android.clipboard.ClipRep
import com.sy.android.clipboard.INLINE_THRESHOLD
import com.sy.android.proto.CHUNK_SIZE
import com.sy.android.clipboard.byteDigest
import com.sy.android.proto.ClipMeta
import com.sy.android.proto.Frame
import com.sy.android.proto.Keys
import com.sy.android.proto.PROTOCOL_VERSION
import com.sy.android.proto.Representation
import com.sy.android.proto.StreamDecryptor
import com.sy.android.proto.StreamEncryptor
import com.sy.android.proto.SyCrypto
import com.sy.android.proto.toHex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.BitSet
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "SyNet"
private const val MAX_REPS = 32
private const val MAX_INFLIGHT = 4

object SyncPairing {
    suspend fun control(addr: String, pin: String, user: String, action: Int, confirmation: String,
                        device: ByteArray, keys: Keys?, code: String): Long = withContext(Dispatchers.IO) {
        require(pin.isNotBlank())
        val bundle = TofuTls.buildClient(pin)
        val req = Request.Builder().url(TofuTls.normalizeWsUrl(addr)).build()
        require(req.url.isHttps) { "配对及圈子管理必须使用 wss://" }
        val result = CompletableDeferred<Long>()
        val ws = bundle.client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(Frame.Hello(PROTOCOL_VERSION, device).encode().toByteString())
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try {
                    when (val f = Frame.decode(bytes.toByteArray())) {
                        is Frame.Challenge -> {
                            val proof = keys?.let {
                                SyCrypto.authResponseV2(it.authKey, f.nonce, device, "circle/$action/$user").toHex()
                            } ?: code
                            webSocket.send(Frame.CircleControl(user, action, proof, confirmation).encode().toByteString())
                        }
                        is Frame.CircleStatus -> result.complete(f.remaining)
                        is Frame.AuthFail -> result.completeExceptionally(IllegalArgumentException(f.reason))
                        else -> error("服务端未支持圈子管理")
                    }
                } catch (e: Exception) { result.completeExceptionally(e) }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                result.completeExceptionally(t)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                result.completeExceptionally(IllegalStateException("未收到注销状态，请检查服务器版本"))
            }
        })
        try { kotlinx.coroutines.withTimeout(15000) { result.await() } }
        finally {
            ws.cancel()
            bundle.client.dispatcher.executorService.shutdown()
            bundle.client.connectionPool.evictAll()
        }
    }

    /** Connects to server over TLS without pin to retrieve its certificate SHA-256 fingerprint (TOFU). */
    suspend fun probeFingerprint(addr: String): String = withContext(Dispatchers.IO) {
        val bundle = TofuTls.buildClient(null)
        val req = Request.Builder().url(TofuTls.normalizeWsUrl(addr)).build()
        require(req.url.isHttps) { "配对及圈子管理必须使用 wss://" }
        val done = CompletableDeferred<String>()
        val ws = bundle.client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val fp = bundle.capturedFingerprint.get()
                webSocket.close(1000, "probe")
                if (fp != null) done.complete(fp) else done.completeExceptionally(IllegalStateException("No certificate"))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val fp = bundle.capturedFingerprint.get()
                if (fp != null) done.complete(fp) else done.completeExceptionally(t)
            }
        })
        try {
            done.await()
        } finally {
            ws.cancel()
            bundle.client.dispatcher.executorService.shutdown()
            bundle.client.connectionPool.evictAll()
        }
    }

    data class RegisterResult(
        val keys: Keys,
        val otpauthUri: String,
    )

    /** Registers a brand-new unique sync circle on sy-server and returns keys + Aegis TOTP secret. */
    suspend fun registerCircle(
        addr: String,
        certSha256: String,
        username: String,
        deviceName: String,
        deviceId: ByteArray,
    ): RegisterResult = withContext(Dispatchers.IO) {
        val bundle = TofuTls.buildClient(certSha256)
        val req = Request.Builder().url(TofuTls.normalizeWsUrl(addr)).build()
        require(req.url.isHttps) { "配对及圈子管理必须使用 wss://" }
        val result = CompletableDeferred<RegisterResult>()

        val ws = bundle.client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(Frame.Hello(PROTOCOL_VERSION, deviceId).encode().toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try {
                    when (val f = Frame.decode(bytes.toByteArray())) {
                        is Frame.Challenge -> {
                            webSocket.send(Frame.Register(username.trim().lowercase(), deviceName).encode().toByteString())
                        }
                        is Frame.RegisterOk -> {
                            webSocket.close(1000, "registered")
                            result.complete(
                                RegisterResult(
                                    keys = Keys(f.deviceToken, f.encKey),
                                    otpauthUri = f.otpauthUri,
                                )
                            )
                        }
                        is Frame.AuthFail -> {
                            webSocket.close(1000, "register fail")
                            result.completeExceptionally(IllegalArgumentException(f.reason))
                        }
                        else -> {}
                    }
                } catch (e: Exception) {
                    webSocket.cancel()
                    result.completeExceptionally(e)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                result.completeExceptionally(t)
            }
        })
        try {
            result.await()
        } finally {
            ws.cancel()
            bundle.client.dispatcher.executorService.shutdown()
            bundle.client.connectionPool.evictAll()
        }
    }

    /** Joins an existing sync circle using username + 6-digit Aegis TOTP code. */
    suspend fun joinCircle(
        addr: String,
        certSha256: String,
        username: String,
        totpCode: String,
        deviceName: String,
        deviceId: ByteArray,
    ): Keys = withContext(Dispatchers.IO) {
        val bundle = TofuTls.buildClient(certSha256)
        val req = Request.Builder().url(TofuTls.normalizeWsUrl(addr)).build()
        require(req.url.isHttps) { "配对及圈子管理必须使用 wss://" }
        val result = CompletableDeferred<Keys>()

        val ws = bundle.client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(Frame.Hello(PROTOCOL_VERSION, deviceId).encode().toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try {
                    when (val f = Frame.decode(bytes.toByteArray())) {
                        is Frame.Challenge -> {
                            webSocket.send(
                                Frame.Join(username.trim().lowercase(), totpCode.trim(), deviceName)
                                    .encode()
                                    .toByteString()
                            )
                        }
                        is Frame.JoinOk -> {
                            webSocket.close(1000, "joined")
                            result.complete(Keys(f.deviceToken, f.encKey))
                        }
                        is Frame.AuthFail -> {
                            webSocket.close(1000, "join fail")
                            result.completeExceptionally(IllegalArgumentException(f.reason))
                        }
                        else -> {}
                    }
                } catch (e: Exception) {
                    webSocket.cancel()
                    result.completeExceptionally(e)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                result.completeExceptionally(t)
            }
        })
        try {
            result.await()
        } finally {
            ws.cancel()
            bundle.client.dispatcher.executorService.shutdown()
            bundle.client.connectionPool.evictAll()
        }
    }
}

data class ReceivedClip(
    val id: ByteArray,
    val createdMs: Long,
    val fromDevice: ByteArray,
    val source: String,
    val clip: ClipItem,
)

class IncomingAccumulator(
    val id: ByteArray,
    val from: ByteArray,
    private val dec: StreamDecryptor,
    private val spoolDir: File,
    private val maxItemBytes: Long,
    val direct: Boolean = false,
) {
    var meta: ClipMeta? = null
        private set
    private var curRep = 0
    private var curWritten = 0L
    private var curMem = ByteArrayOutputStream()
    private var curFile: File? = null
    private var curOut: FileOutputStream? = null
    private val doneReps = mutableListOf<ClipRep>()
    private var ooo: OooState? = null
    private var finished = false

    private class OooRepTarget(
        val start: Long,
        val len: Long,
        val mime: String,
        val fileName: String?,
        val memBuf: ByteArray?,
        val file: File?,
        val raf: RandomAccessFile?,
    )

    private class OooState(
        val totalBytes: Long,
        val totalChunks: Int,
        val received: BitSet,
        var receivedCount: Int,
        val targets: List<OooRepTarget>,
    )

    @Synchronized
    fun feed(data: ByteArray, last: Boolean): Boolean {
        val pt = dec.open(data, last)
        if (meta == null) {
            val m = ClipMeta.decode(pt)
            require(m.reps.isNotEmpty() && m.reps.size <= MAX_REPS) { "Invalid rep count: ${m.reps.size}" }
            require(m.reps.all { it.len <= maxItemBytes }) { "Representation exceeds local limit ($maxItemBytes B)" }
            meta = m
            advanceEmptyReps()
        } else {
            var off = 0
            while (off < pt.size) {
                val m = meta!!
                require(curRep < m.reps.size) { "More data than announced" }
                val r = m.reps[curRep]
                val need = (r.len - curWritten).toInt()
                val take = minOf(pt.size - off, need)
                if (r.len > INLINE_THRESHOLD) {
                    if (curOut == null) {
                        spoolDir.mkdirs()
                        val f = File(spoolDir, "dl-${seqGen.incrementAndGet()}.tmp")
                        curFile = f
                        curOut = FileOutputStream(f)
                    }
                    curOut!!.write(pt, off, take)
                } else {
                    curMem.write(pt, off, take)
                }
                curWritten += take
                off += take

                if (curWritten == r.len) {
                    val payload = if (curOut != null) {
                        curOut!!.close()
                        curOut = null
                        val f = curFile!!
                        curFile = null
                        ClipPayload.TempFile(f)
                    } else {
                        val b = curMem.toByteArray()
                        curMem = ByteArrayOutputStream()
                        ClipPayload.Mem(b)
                    }
                    doneReps.add(ClipRep(r.mime, r.len, r.fileName, payload))
                    curWritten = 0L
                    curRep++
                    advanceEmptyReps()
                }
            }
        }
        if (last) {
            val expected = meta?.reps?.size ?: 0
            require(curRep == expected) { "Truncated item ($curRep/$expected reps)" }
            finished = true
        }
        return last
    }

    /** Out-of-order indexed chunk handler (`seq >= 1`). Thread-safe across core & relay sockets. */
    @Synchronized
    fun feedSeq(seq: Int, data: ByteArray, last: Boolean): Boolean {
        val m = meta ?: error("Received ClipChunkSeq before metadata")
        var state = ooo
        if (state == null) {
            doneReps.clear()
            var offset = 0L
            val targets = m.reps.map { r ->
                val target = if (r.len > INLINE_THRESHOLD) {
                    spoolDir.mkdirs()
                    val f = File(spoolDir, "dl-${seqGen.incrementAndGet()}.tmp")
                    val raf = RandomAccessFile(f, "rw")
                    raf.setLength(r.len)
                    OooRepTarget(offset, r.len, r.mime, r.fileName, null, f, raf)
                } else {
                    OooRepTarget(offset, r.len, r.mime, r.fileName, ByteArray(r.len.toInt()), null, null)
                }
                offset += r.len
                target
            }
            val totalChunks = if (offset == 0L) 0 else ((offset + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt()
            state = OooState(offset, totalChunks, BitSet(totalChunks), 0, targets)
            ooo = state
        }
        require(seq in 1..state.totalChunks) { "Chunk seq $seq out of range 1..${state.totalChunks}" }
        val idx = seq - 1
        if (state.received.get(idx)) return false // duplicate chunk
        val expectedLast = (seq == state.totalChunks)
        require(last == expectedLast) { "Chunk seq $seq unexpected last=$last (expected $expectedLast)" }
        val pt = dec.openAt(seq, data, last)
        val chunkStart = idx.toLong() * CHUNK_SIZE.toLong()
        val expectedLen = minOf(state.totalBytes - chunkStart, CHUNK_SIZE.toLong()).toInt()
        require(pt.size == expectedLen) { "Chunk seq $seq len ${pt.size} != expected $expectedLen" }
        val chunkEnd = chunkStart + pt.size
        for (t in state.targets) {
            val repEnd = t.start + t.len
            if (repEnd <= chunkStart || t.start >= chunkEnd) continue
            val writeStart = maxOf(chunkStart, t.start)
            val writeEnd = minOf(chunkEnd, repEnd)
            val srcOff = (writeStart - chunkStart).toInt()
            val dstOff = writeStart - t.start
            val len = (writeEnd - writeStart).toInt()
            if (t.memBuf != null) {
                System.arraycopy(pt, srcOff, t.memBuf, dstOff.toInt(), len)
            } else if (t.raf != null) {
                val ch = t.raf.channel
                val bb = ByteBuffer.wrap(pt, srcOff, len)
                var pos = dstOff
                while (bb.hasRemaining()) {
                    pos += ch.write(bb, pos)
                }
            }
        }
        state.received.set(idx)
        state.receivedCount++
        if (state.receivedCount == state.totalChunks) {
            ooo = null
            doneReps.clear()
            for (t in state.targets) {
                val payload = if (t.raf != null && t.file != null) {
                    runCatching { t.raf.close() }
                    ClipPayload.TempFile(t.file)
                } else {
                    ClipPayload.Mem(t.memBuf ?: ByteArray(0))
                }
                doneReps.add(ClipRep(t.mime, t.len, t.fileName, payload))
            }
            finished = true
            return true
        }
        return false
    }

    private fun advanceEmptyReps() {
        val m = meta ?: return
        while (curRep < m.reps.size && m.reps[curRep].len == 0L) {
            val r = m.reps[curRep]
            doneReps.add(ClipRep(r.mime, 0L, r.fileName, ClipPayload.Mem(ByteArray(0))))
            curRep++
        }
    }

    fun toReceivedClip(): ReceivedClip {
        val m = meta!!
        return ReceivedClip(
            id = id,
            createdMs = m.createdUnixMs,
            fromDevice = from,
            source = m.source.ifBlank { from.toHex().take(8) },
            clip = ClipItem(doneReps.toList()),
        )
    }

    @Synchronized
    fun abort() {
        if (finished) return
        runCatching { curOut?.close() }
        curFile?.delete()
        ooo?.targets?.forEach { t ->
            runCatching { t.raf?.close() }
            t.file?.delete()
        }
        ooo = null
        doneReps.forEach { it.payload.deleteIfTemp() }
    }

    companion object {
        private val seqGen = AtomicLong(1)
    }
}

object ClipStreamer {
    const val FEDERATED_THRESHOLD: Long = 256L * 1024L
    const val PER_CHANNEL_QUEUE_LIMIT: Long = 1024L * 1024L

    /**
     * Backpressure work-stealing chunk dispatcher across core + auxiliary relays.
     * Picks whichever WebSocket currently has the smallest queueSize() under the
     * 1 MiB cap; if an auxiliary relay fails to send, prunes it and falls back
     * to core seamlessly.
     */
    suspend fun dispatchChunk(
        core: WebSocket,
        relays: MutableList<WebSocket>,
        frame: Frame.ClipChunkSeq,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        val bytes = frame.encode().toByteString()
        while (true) {
            if (isCancelled()) return false
            var bestWs: WebSocket? = null
            var bestQueue = Long.MAX_VALUE
            var bestIsRelay = false
            for (r in relays) {
                val q = r.queueSize()
                if (q < PER_CHANNEL_QUEUE_LIMIT && q < bestQueue) {
                    bestQueue = q
                    bestWs = r
                    bestIsRelay = true
                }
            }
            val coreQ = core.queueSize()
            if (coreQ < PER_CHANNEL_QUEUE_LIMIT && coreQ < bestQueue) {
                bestWs = core
                bestIsRelay = false
            }
            if (bestWs == null) {
                delay(10)
                continue
            }
            if (bestWs.send(bytes)) return true
            if (bestIsRelay) {
                relays.remove(bestWs)
            } else {
                return false
            }
        }
    }

    suspend fun sendClip(
        ws: WebSocket,
        keys: Keys,
        deviceId: ByteArray,
        itemId: ByteArray,
        createdMs: Long,
        source: String,
        clip: ClipItem,
        relays: List<WebSocket> = emptyList(),
    ) {
        val enc = StreamEncryptor.create(keys.encKey, itemId)
        val meta = ClipMeta(
            createdUnixMs = createdMs,
            reps = clip.reps.map { Representation(it.mime, it.len, it.fileName) },
            source = source,
            digest = clip.transferDigest(),
            primaryDigest = if (clip.reps.size > 1)
                clip.primaryBinary()?.payload?.openInput()?.use { it.byteDigest() }.orEmpty() else "",
        )
        var remaining = clip.totalBytes
        check(ws.send(Frame.ClipStart(itemId, deviceId, enc.prefix).encode().toByteString())) {
            "WebSocket send failed (ClipStart)"
        }
        val metaLast = remaining == 0L
        val (_, metaCt) = enc.sealIndexed(meta.encode(), metaLast)
        check(ws.send(Frame.ClipChunk(itemId, metaLast, metaCt).encode().toByteString())) {
            "WebSocket send failed (ClipMeta)"
        }

        val activeRelays = mutableListOf<WebSocket>()
        if (clip.totalBytes > FEDERATED_THRESHOLD && relays.isNotEmpty()) {
            val routeBytes = Frame.RelayRoute(itemId, null).encode().toByteString()
            for (r in relays) {
                if (r.send(routeBytes)) activeRelays.add(r)
            }
        }
        val multi = activeRelays.isNotEmpty()

        val buf = ByteArray(CHUNK_SIZE)
        for (rep in clip.reps) {
            if (rep.len == 0L) continue
            rep.payload.openInput().use { input ->
                var repLeft = rep.len
                while (repLeft > 0L) {
                    val want = minOf(repLeft, CHUNK_SIZE.toLong()).toInt()
                    var filled = 0
                    while (filled < want) {
                        val n = input.read(buf, filled, want - filled)
                        if (n <= 0) {
                            ws.send(Frame.ClipAbort(itemId).encode().toByteString())
                            activeRelays.forEach { it.send(Frame.ClipAbort(itemId).encode().toByteString()) }
                            error("Payload shorter than announced")
                        }
                        filled += n
                    }
                    repLeft -= filled
                    remaining -= filled
                    val last = remaining == 0L
                    val chunk = if (filled == buf.size) buf else buf.copyOf(filled)
                    val (seq, ct) = enc.sealIndexed(chunk, last)
                    if (multi) {
                        check(dispatchChunk(ws, activeRelays, Frame.ClipChunkSeq(itemId, seq, last, ct))) {
                            "WebSocket send failed (ClipChunkSeq)"
                        }
                    } else {
                        check(ws.send(Frame.ClipChunk(itemId, last, ct).encode().toByteString())) {
                            "WebSocket send failed (ClipChunk)"
                        }
                    }
                }
            }
        }
        Log.i(TAG, "Sent item ${itemId.toHex().take(8)} (${clip.reps.size} reps, ${clip.totalBytes} B, multi=$multi)")
    }
}
