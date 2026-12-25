package com.sy.android.data

import com.sy.android.proto.DeviceEntry
import com.sy.android.proto.Frame
import com.sy.android.proto.ProbeEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeStateTest {
    @Test
    fun resultRecordsRequestAndResponses() {
        val st = ProbeState().applyResult(
            "aa",
            listOf(
                ProbeEntry(ByteArray(16) { 2 }, true, 1000),
                ProbeEntry(ByteArray(16) { 3 }, false, 900),
            ),
            1100,
        )
        val own = st.events["aa"]!!
        assertEquals(EventKind.REQUEST, own.kind)
        assertTrue(own.ok)
        val r2 = st.events[ByteArray(16) { 2 }.joinToString("") { "%02x".format(it) }]!!
        assertEquals(EventKind.RESPONSE, r2.kind)
        assertTrue(r2.ok)
        val r3 = st.events[ByteArray(16) { 3 }.joinToString("") { "%02x".format(it) }]!!
        assertFalse(r3.ok)
    }

    @Test
    fun noticeRecordsOwnResponseAndRequester() {
        val st = ProbeState().applyNotice("aa", "bb", 2000)
        assertEquals(EventKind.RESPONSE, st.events["aa"]!!.kind)
        assertEquals(EventKind.REQUEST, st.events["bb"]!!.kind)
    }

    @Test
    fun onlyLatestEventKept() {
        val st = ProbeState()
            .record("aa", EventKind.REQUEST, 100, true)
            .record("aa", EventKind.RESPONSE, 200, true)
        assertEquals(1, st.events.size)
        assertEquals(200, st.events["aa"]!!.unixMs)
    }

    @Test
    fun rosterMapsEntries() {
        val st = ProbeState().withRoster(
            listOf(DeviceEntry(ByteArray(16) { 1 }, "arch", "computer", "Arch Linux", 300)),
        )
        assertEquals(1, st.devices.size)
        assertEquals("arch", st.devices[0].name)
        assertEquals("computer", st.devices[0].deviceType)
    }

    @Test
    fun newFramesRoundTrip() {
        val frames = listOf(
            Frame.DeviceInfo("phone", "Android 16"),
            Frame.DeviceListReq,
            Frame.DeviceListResp(listOf(DeviceEntry(ByteArray(16) { 8 }, "k70", "phone", "Android 16", 1_766_000_000))),
            Frame.ProbeReq(null),
            Frame.ProbeReq(ByteArray(16) { 8 }),
            Frame.ProbeResult(listOf(ProbeEntry(ByteArray(16) { 8 }, true, 1_766_000_000_000))),
            Frame.ProbeNotice(ByteArray(16) { 9 }, "Pixel-9"),
            Frame.DirectStart(ByteArray(16) { 4 }, ByteArray(16) { 5 }, ByteArray(16) { 6 }, ByteArray(19) { 7 }),
            Frame.DirectReject(ByteArray(16) { 4 }, "目标设备未连接"),
        )
        for (f in frames) {
            val encoded = f.encode()
            val decoded = Frame.decode(encoded)
            assertEquals(f::class, decoded::class)
            assertArrayEquals(encoded, decoded.encode())
        }
    }

    @Test
    fun probeReqWireMatchesRust() {
        // Option is a single 0/1 byte (matches sy-proto postcard).
        assertTrue(Frame.ProbeReq(null).encode().contentEquals(byteArrayOf(20, 0)))
        val some = byteArrayOf(20, 1) + ByteArray(16) { 8 }
        assertTrue(Frame.ProbeReq(ByteArray(16) { 8 }).encode().contentEquals(some))
        assertTrue(Frame.DeviceListReq.encode().contentEquals(byteArrayOf(18)))
    }
}
