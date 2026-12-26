package com.sy.android.proto

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

const val PROTOCOL_VERSION: Int = 3
const val CHUNK_SIZE: Int = 64 * 1024
const val TAG_SIZE: Int = 16
const val PREFIX_SIZE: Int = 19
const val SALT_SIZE: Int = 16

sealed class Frame {
    /** 0 */
    data class Hello(val version: Int, val deviceId: ByteArray) : Frame()
    /** 1 */
    data class Challenge(val nonce: ByteArray) : Frame()
    /** 2 */
    data class Auth(val username: String, val mac: ByteArray) : Frame()
    /** 3 */
    data class Register(val username: String, val deviceName: String) : Frame()
    /** 4 */
    data class RegisterOk(
        val deviceToken: ByteArray,
        val encKey: ByteArray,
        val totpSecret: String,
        val otpauthUri: String,
    ) : Frame()
    /** 5 */
    data class Join(val username: String, val totpCode: String, val deviceName: String) : Frame()
    /** 6 */
    data class JoinOk(val deviceToken: ByteArray, val encKey: ByteArray) : Frame()
    /** 7 */
    data object AuthOk : Frame()
    /** 8 */
    data class AuthFail(val reason: String) : Frame()
    /** 9 */
    data class ClipStart(val id: ByteArray, val from: ByteArray, val prefix: ByteArray) : Frame()
    /** 10 */
    data class ClipChunk(val id: ByteArray, val last: Boolean, val data: ByteArray) : Frame()
    /** 11 */
    data class ClipAbort(val id: ByteArray) : Frame()
    /** 12 */
    data object Ping : Frame()
    /** 13 */
    data class ClipDecision(val id: ByteArray, val receive: Boolean) : Frame()
    data object Pong : Frame()
    data class CircleControl(val username: String, val action: Int, val proof: String, val confirmation: String) : Frame()
    data class CircleStatus(val remaining: Long) : Frame()
    /** 17 */
    data class DeviceInfo(val deviceType: String, val os: String) : Frame()
    /** 18 */
    data object DeviceListReq : Frame()
    /** 19 */
    data class DeviceListResp(val devices: List<DeviceEntry>) : Frame()
    /** 20 */
    data class ProbeReq(val target: ByteArray?) : Frame()
    /** 21 */
    data class ProbeResult(val results: List<ProbeEntry>) : Frame()
    /** 22 */
    data class ProbeNotice(val requester: ByteArray, val requesterName: String) : Frame()
    /** 23 */
    data class DirectStart(val id: ByteArray, val from: ByteArray, val target: ByteArray, val prefix: ByteArray) : Frame()
    /** 24 */
    data class DirectReject(val id: ByteArray, val reason: String) : Frame()
    /** 25 */
    data class KickDevice(val target: ByteArray) : Frame()
    /** 26 */
    data class ClusterRelays(val relays: List<RelayEndpoint>, val ticket: ByteArray, val expiresUnix: Long) : Frame()
    /** 27 */
    data class RelayLogin(val username: String, val deviceId: ByteArray, val ticket: ByteArray, val expiresUnix: Long) : Frame()
    /** 28 */
    data class ClipChunkSeq(val id: ByteArray, val seq: Int, val last: Boolean, val data: ByteArray) : Frame()
    /** 29 */
    data class RelayRoute(val id: ByteArray, val target: ByteArray?) : Frame()
    /** 30 */
    data object ClusterRelaysReq : Frame()
    /** 31 */
    data class TransferDone(val id: ByteArray, val peer: ByteArray, val stage: Int) : Frame()

    fun encode(): ByteArray {
        val w = PostcardWriter()
        when (this) {
            is Hello -> {
                w.writeVarint(0)
                w.writeVarint(version.toLong())
                w.writeFixedBytes(deviceId, 16)
            }
            is Challenge -> {
                w.writeVarint(1)
                w.writeFixedBytes(nonce, 32)
            }
            is Auth -> {
                w.writeVarint(2)
                w.writeString(username)
                w.writeFixedBytes(mac, 32)
            }
            is Register -> {
                w.writeVarint(3)
                w.writeString(username)
                w.writeString(deviceName)
            }
            is RegisterOk -> {
                w.writeVarint(4)
                w.writeFixedBytes(deviceToken, 32)
                w.writeFixedBytes(encKey, 32)
                w.writeString(totpSecret)
                w.writeString(otpauthUri)
            }
            is Join -> {
                w.writeVarint(5)
                w.writeString(username)
                w.writeString(totpCode)
                w.writeString(deviceName)
            }
            is JoinOk -> {
                w.writeVarint(6)
                w.writeFixedBytes(deviceToken, 32)
                w.writeFixedBytes(encKey, 32)
            }
            AuthOk -> w.writeVarint(7)
            is AuthFail -> {
                w.writeVarint(8)
                w.writeString(reason)
            }
            is ClipStart -> {
                w.writeVarint(9)
                w.writeFixedBytes(id, 16)
                w.writeFixedBytes(from, 16)
                w.writeFixedBytes(prefix, PREFIX_SIZE)
            }
            is ClipChunk -> {
                w.writeVarint(10)
                w.writeFixedBytes(id, 16)
                w.writeBool(last)
                w.writeBytes(data)
            }
            is ClipAbort -> {
                w.writeVarint(11)
                w.writeFixedBytes(id, 16)
            }
            Ping -> w.writeVarint(12)
            is ClipDecision -> {
                w.writeVarint(14)
                w.writeFixedBytes(id, 16)
                w.writeBool(receive)
            }
            Pong -> w.writeVarint(13)
            is CircleControl -> {
                w.writeVarint(15)
                w.writeString(username)
                w.writeVarint(action.toLong())
                w.writeString(proof)
                w.writeString(confirmation)
            }
            is CircleStatus -> {
                w.writeVarint(16)
                w.writeVarint(remaining)
            }
            is DeviceInfo -> {
                w.writeVarint(17)
                w.writeString(deviceType)
                w.writeString(os)
            }
            DeviceListReq -> w.writeVarint(18)
            is DeviceListResp -> {
                w.writeVarint(19)
                w.writeVarint(devices.size.toLong())
                devices.forEach { d ->
                    w.writeFixedBytes(d.deviceId, 16)
                    w.writeString(d.name)
                    w.writeString(d.deviceType)
                    w.writeString(d.os)
                    w.writeVarint(d.joinedUnix)
                }
            }
            is ProbeReq -> {
                w.writeVarint(20)
                if (target == null) w.writeByte(0) else { w.writeByte(1); w.writeFixedBytes(target, 16) }
            }
            is ProbeResult -> {
                w.writeVarint(21)
                w.writeVarint(results.size.toLong())
                results.forEach { r ->
                    w.writeFixedBytes(r.deviceId, 16)
                    w.writeBool(r.responded)
                    w.writeVarint(r.unixMs)
                }
            }
            is ProbeNotice -> {
                w.writeVarint(22)
                w.writeFixedBytes(requester, 16)
                w.writeString(requesterName)
            }
            is DirectStart -> {
                w.writeVarint(23)
                w.writeFixedBytes(id, 16)
                w.writeFixedBytes(from, 16)
                w.writeFixedBytes(target, 16)
                w.writeFixedBytes(prefix, PREFIX_SIZE)
            }
            is DirectReject -> {
                w.writeVarint(24)
                w.writeFixedBytes(id, 16)
                w.writeString(reason)
            }
            is KickDevice -> {
                w.writeVarint(25)
                w.writeFixedBytes(target, 16)
            }
            is ClusterRelays -> {
                w.writeVarint(26)
                w.writeVarint(relays.size.toLong())
                relays.forEach { ep ->
                    w.writeString(ep.addr)
                    w.writeString(ep.fingerprint)
                }
                w.writeBytes(ticket)
                w.writeVarint(expiresUnix)
            }
            is RelayLogin -> {
                w.writeVarint(27)
                w.writeString(username)
                w.writeFixedBytes(deviceId, 16)
                w.writeBytes(ticket)
                w.writeVarint(expiresUnix)
            }
            is ClipChunkSeq -> {
                w.writeVarint(28)
                w.writeFixedBytes(id, 16)
                w.writeVarint(seq.toLong() and 0xFFFFFFFFL)
                w.writeBool(last)
                w.writeBytes(data)
            }
            is RelayRoute -> {
                w.writeVarint(29)
                w.writeFixedBytes(id, 16)
                if (target == null) w.writeByte(0) else { w.writeByte(1); w.writeFixedBytes(target, 16) }
            }
            ClusterRelaysReq -> w.writeVarint(30)
            is TransferDone -> {
                w.writeVarint(31)
                w.writeFixedBytes(id, 16)
                w.writeFixedBytes(peer, 16)
                w.writeByte(stage)
            }
        }
        return w.toByteArray()
    }

    companion object {
        fun decode(bytes: ByteArray): Frame {
            val r = PostcardReader(bytes)
            return when (val tag = r.readVarint().toInt()) {
                0 -> Hello(r.readVarint().toInt(), r.readFixedBytes(16))
                1 -> Challenge(r.readFixedBytes(32))
                2 -> Auth(r.readString(), r.readFixedBytes(32))
                3 -> Register(r.readString(), r.readString())
                4 -> RegisterOk(r.readFixedBytes(32), r.readFixedBytes(32), r.readString(), r.readString())
                5 -> Join(r.readString(), r.readString(), r.readString())
                6 -> JoinOk(r.readFixedBytes(32), r.readFixedBytes(32))
                7 -> AuthOk
                8 -> AuthFail(r.readString())
                9 -> ClipStart(r.readFixedBytes(16), r.readFixedBytes(16), r.readFixedBytes(PREFIX_SIZE))
                10 -> ClipChunk(r.readFixedBytes(16), r.readBool(), r.readBytes())
                11 -> ClipAbort(r.readFixedBytes(16))
                12 -> Ping
                13 -> Pong
                15 -> CircleControl(r.readString(), r.readVarint().toInt(), r.readString(), r.readString())
                16 -> CircleStatus(r.readVarint())
                14 -> ClipDecision(r.readFixedBytes(16), r.readBool())
                17 -> DeviceInfo(r.readString(), r.readString())
                18 -> DeviceListReq
                19 -> {
                    val n = r.readVarint().toInt()
                    DeviceListResp(List(n) { DeviceEntry(r.readFixedBytes(16), r.readString(), r.readString(), r.readString(), r.readVarint()) })
                }
                20 -> ProbeReq(if (r.readByte() == 0) null else r.readFixedBytes(16))
                21 -> {
                    val n = r.readVarint().toInt()
                    ProbeResult(List(n) { ProbeEntry(r.readFixedBytes(16), r.readBool(), r.readVarint()) })
                }
                22 -> ProbeNotice(r.readFixedBytes(16), r.readString())
                23 -> DirectStart(r.readFixedBytes(16), r.readFixedBytes(16), r.readFixedBytes(16), r.readFixedBytes(PREFIX_SIZE))
                24 -> DirectReject(r.readFixedBytes(16), r.readString())
                25 -> KickDevice(r.readFixedBytes(16))
                26 -> {
                    val n = r.readVarint().toInt()
                    ClusterRelays(
                        relays = List(n) { RelayEndpoint(r.readString(), r.readString()) },
                        ticket = r.readBytes(),
                        expiresUnix = r.readVarint(),
                    )
                }
                27 -> RelayLogin(r.readString(), r.readFixedBytes(16), r.readBytes(), r.readVarint())
                28 -> ClipChunkSeq(r.readFixedBytes(16), r.readVarint().toInt(), r.readBool(), r.readBytes())
                29 -> RelayRoute(r.readFixedBytes(16), if (r.readByte() == 0) null else r.readFixedBytes(16))
                30 -> ClusterRelaysReq
                31 -> TransferDone(r.readFixedBytes(16), r.readFixedBytes(16), r.readByte())
                else -> throw IllegalArgumentException("Unknown Frame tag: $tag")
            }
        }
    }
}

data class RelayEndpoint(
    val addr: String,
    val fingerprint: String,
)

data class DeviceEntry(
    val deviceId: ByteArray,
    val name: String,
    val deviceType: String,
    val os: String,
    val joinedUnix: Long,
)

data class ProbeEntry(
    val deviceId: ByteArray,
    val responded: Boolean,
    val unixMs: Long,
)

data class Representation(
    val mime: String,
    val len: Long,
    val fileName: String? = null,
)

data class ClipMeta(
    val createdUnixMs: Long,
    val reps: List<Representation>,
    val source: String = "",
    val digest: String = "",
    val primaryDigest: String = "",
) {
    fun encode(): ByteArray {
        val w = PostcardWriter()
        w.writeVarint(createdUnixMs)
        w.writeVarint(reps.size.toLong())
        for (rep in reps) {
            w.writeString(rep.mime)
            w.writeVarint(rep.len)
            if (rep.fileName == null) {
                w.writeByte(0)
            } else {
                w.writeByte(1)
                w.writeString(rep.fileName)
            }
        }
        w.writeString(source)
        w.writeString(digest)
        w.writeString(primaryDigest)
        return w.toByteArray()
    }

    companion object {
        fun decode(bytes: ByteArray): ClipMeta {
            val r = PostcardReader(bytes)
            val createdMs = r.readVarint()
            val count = r.readVarint().toInt()
            require(count in 0..1024) { "Invalid rep count: $count" }
            val reps = ArrayList<Representation>(count)
            for (i in 0 until count) {
                val mime = r.readString()
                val len = r.readVarint()
                val hasName = r.readBool()
                val fileName = if (hasName) r.readString() else null
                reps.add(Representation(mime, len, fileName))
            }
            val source = if (r.hasRemaining()) r.readString() else ""
            val digest = if (r.hasRemaining()) r.readString() else ""
            return ClipMeta(createdMs, reps, source, digest, if (r.hasRemaining()) r.readString() else "")
        }
    }
}

internal class PostcardWriter {
    private val out = ByteArrayOutputStream()

    fun writeByte(b: Int) {
        out.write(b and 0xFF)
    }

    fun writeBool(v: Boolean) {
        out.write(if (v) 1 else 0)
    }

    fun writeVarint(value: Long) {
        var v = value
        while (true) {
            val low = (v and 0x7FL).toInt()
            v = v ushr 7
            if (v == 0L) {
                out.write(low)
                break
            } else {
                out.write(low or 0x80)
            }
        }
    }

    fun writeFixedBytes(b: ByteArray, expectedLen: Int) {
        require(b.size == expectedLen) { "Expected $expectedLen bytes, got ${b.size}" }
        out.write(b)
    }

    fun writeBytes(b: ByteArray) {
        writeVarint(b.size.toLong())
        out.write(b)
    }

    fun writeString(s: String) {
        writeBytes(s.toByteArray(StandardCharsets.UTF_8))
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

internal class PostcardReader(private val buf: ByteArray) {
    private var pos = 0

    fun hasRemaining(): Boolean = pos < buf.size

    fun readByte(): Int {
        if (pos >= buf.size) throw IllegalArgumentException("Unexpected EOF")
        return buf[pos++].toInt() and 0xFF
    }

    fun readBool(): Boolean = when (val b = readByte()) {
        0 -> false
        1 -> true
        else -> throw IllegalArgumentException("Invalid bool byte: $b")
    }

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = readByte()
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
            if (shift >= 64) throw IllegalArgumentException("Varint overflow")
        }
    }

    fun readFixedBytes(len: Int): ByteArray {
        if (pos + len > buf.size) throw IllegalArgumentException("Unexpected EOF reading $len bytes")
        val out = buf.copyOfRange(pos, pos + len)
        pos += len
        return out
    }

    fun readBytes(): ByteArray {
        val len = readVarint().toInt()
        if (len < 0 || pos + len > buf.size) throw IllegalArgumentException("Invalid length: $len")
        return readFixedBytes(len)
    }

    fun readString(): String = String(readBytes(), StandardCharsets.UTF_8)
}
