package com.sy.android.proto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SyProtoTest {
    @Test
    fun circleRustWire() {
        val request = Frame.CircleControl("a", 1, "123456", "a")
        assertArrayEquals(byteArrayOf(15, 1, 97, 1, 6, 49, 50, 51, 52, 53, 54, 1, 97), request.encode())
        assertEquals(Frame.CircleStatus(900), Frame.decode(byteArrayOf(16, 132.toByte(), 7)))
    }

    @Test
    fun frameRoundtrip() {
        val frames = listOf(
            Frame.Hello(PROTOCOL_VERSION, ByteArray(16) { 1 }),
            Frame.Challenge(ByteArray(32) { 3 }),
            Frame.Auth("alice", ByteArray(32) { 4 }),
            Frame.Register("alice", "K70"),
            Frame.RegisterOk(
                ByteArray(32) { 2 },
                ByteArray(32) { 3 },
                "GEZDGNBVGY3TQOJQ",
                "otpauth://totp/SyClip:alice?secret=GEZDGNBVGY3TQOJQ",
            ),
            Frame.Join("alice", "123456", "arch"),
            Frame.JoinOk(ByteArray(32) { 5 }, ByteArray(32) { 6 }),
            Frame.AuthOk,
            Frame.AuthFail("invalid totp"),
            Frame.ClipStart(ByteArray(16) { 5 }, ByteArray(16) { 6 }, ByteArray(19) { 7 }),
            Frame.ClipChunk(ByteArray(16) { 5 }, true, ByteArray(100) { 9 }),
            Frame.ClipAbort(ByteArray(16) { 5 }),
            Frame.ClipDecision(ByteArray(16) { 5 }, false),
            Frame.Ping,
            Frame.Pong,
            Frame.CircleControl("alice", 1, "123456", "alice"),
            Frame.CircleStatus(900),
            Frame.ClusterRelays(
                listOf(RelayEndpoint("sy.limnop.com:7788", "abcd")),
                ByteArray(32) { 0xAA.toByte() },
                1_800_000_000L,
            ),
            Frame.RelayLogin("alice", ByteArray(16) { 9 }, ByteArray(32) { 0xBB.toByte() }, 1_800_000_000L),
            Frame.ClipChunkSeq(ByteArray(16) { 4 }, 7, false, byteArrayOf(1, 2, 3, 4)),
            Frame.RelayRoute(ByteArray(16) { 4 }, null),
            Frame.RelayRoute(ByteArray(16) { 4 }, ByteArray(16) { 6 }),
            Frame.ClusterRelaysReq,
        )
        for (f in frames) {
            val encoded = f.encode()
            val decoded = Frame.decode(encoded)
            assertEquals(f::class, decoded::class)
            assertArrayEquals(encoded, decoded.encode())
        }
    }

    @Test
    fun clipMetaRoundtripAndLegacyFallback() {
        val meta = ClipMeta(
            createdUnixMs = 1_766_063_299_123L,
            reps = listOf(
                Representation("image/png", 123456L, null),
                Representation("application/pdf", 999L, "report.pdf"),
            ),
            source = "Pixel-9",
            digest = "ab".repeat(32),
        )
        val encoded = meta.encode()
        assertEquals(meta, ClipMeta.decode(encoded))

        // Legacy ClipMeta without trailing source string
        val w = PostcardWriter()
        w.writeVarint(12345L)
        w.writeVarint(1L)
        w.writeString("text/plain")
        w.writeVarint(5L)
        w.writeByte(0)
        val legacy = ClipMeta.decode(w.toByteArray())
        assertEquals(12345L, legacy.createdUnixMs)
        assertEquals(1, legacy.reps.size)
        assertEquals("", legacy.source)
    }

    @Test
    fun cryptoStreamRoundtripAndIntegrity() {
        val keys = Keys(SyCrypto.randomBytes(32), SyCrypto.randomBytes(32))
        assertFalse(keys.authKey.contentEquals(keys.encKey))
        val keys2 = Keys.fromBytes(keys.toBytes())
        assertArrayEquals(keys.toBytes(), keys2.toBytes())

        val itemId = "item-1234567890!".toByteArray()
        val data = ByteArray(CHUNK_SIZE * 2 + 17) { (it and 0xFF).toByte() }
        val enc = StreamEncryptor.create(keys.encKey, itemId)
        val chunks = mutableListOf<ByteArray>()
        var off = 0
        while (off < data.size) {
            val end = minOf(off + CHUNK_SIZE, data.size)
            val last = end == data.size
            chunks.add(enc.seal(data.copyOfRange(off, end), last))
            off = end
        }

        val dec = StreamDecryptor(keys.encKey, itemId, enc.prefix)
        val out = java.io.ByteArrayOutputStream()
        for (i in chunks.indices) {
            out.write(dec.open(chunks[i], i + 1 == chunks.size))
        }
        assertTrue(dec.isComplete)
        assertArrayEquals(data, out.toByteArray())

        // Wrong item id must fail
        try {
            StreamDecryptor(keys.encKey, "wrong-id-0000000".toByteArray(), enc.prefix).open(chunks[0], false)
            fail("Expected AEAD failure for wrong AAD")
        } catch (_: Exception) {
        }

        // Truncated stream must fail
        try {
            val d2 = StreamDecryptor(keys.encKey, itemId, enc.prefix)
            d2.open(chunks[0], false)
            d2.open(chunks[1], true)
            fail("Expected AEAD failure for truncated stream")
        } catch (_: Exception) {
        }
    }

    @Test
    fun federatedWireMatchesRustAndOutOfOrderOpenAt() {
        assertArrayEquals(byteArrayOf(30), Frame.ClusterRelaysReq.encode())
        val routeNone = ByteArray(18).apply {
            this[0] = 29
            for (i in 1..16) this[i] = 4
            this[17] = 0
        }
        assertArrayEquals(routeNone, Frame.RelayRoute(ByteArray(16) { 4 }, null).encode())

        val key = SyCrypto.randomBytes(32)
        val itemId = ByteArray(16) { 0x33 }
        val data = ByteArray(CHUNK_SIZE * 3 + 77) { ((it * 7) and 0xFF).toByte() }
        val enc = StreamEncryptor.create(key, itemId)
        val sealed = mutableListOf<Triple<Int, Boolean, ByteArray>>()
        var off = 0
        while (off < data.size) {
            val end = minOf(off + CHUNK_SIZE, data.size)
            val last = end == data.size
            val (seq, ct) = enc.sealIndexed(data.copyOfRange(off, end), last)
            sealed.add(Triple(seq, last, ct))
            off = end
        }
        val dec = StreamDecryptor(key, itemId, enc.prefix)
        val restored = ByteArray(data.size)
        for ((seq, last, ct) in sealed.reversed()) {
            val pt = dec.openAt(seq, ct, last)
            System.arraycopy(pt, 0, restored, seq * CHUNK_SIZE, pt.size)
        }
        assertArrayEquals(data, restored)
    }
}
