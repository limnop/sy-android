package com.sy.android.data

import android.content.Context
import com.sy.android.proto.DeviceEntry
import com.sy.android.proto.ProbeEntry
import com.sy.android.proto.toHex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Bright-green window for a response witnessed live in this UI session. */
const val LIVE_WINDOW_MS: Long = 15 * 60 * 1000L

enum class EventKind { REQUEST, RESPONSE }

data class ProbeEvent(val kind: EventKind, val unixMs: Long, val ok: Boolean)

data class DeviceInfo(
    val deviceId: String, // hex
    val name: String,
    val deviceType: String,
    val os: String,
    val joinedUnix: Long,
)

/**
 * Static roster + one latest event per device. No online state is kept: an event
 * is recorded only when this device requests a probe or is itself probed.
 * Immutable; the service replaces it and persists to filesDir/probe-state.json.
 */
data class ProbeState(
    val devices: List<DeviceInfo> = emptyList(),
    val events: Map<String, ProbeEvent> = emptyMap(),
) {
    fun record(deviceId: String, kind: EventKind, unixMs: Long, ok: Boolean): ProbeState =
        copy(events = events + (deviceId to ProbeEvent(kind, unixMs, ok)))

    fun withRoster(entries: List<DeviceEntry>): ProbeState = copy(
        devices = entries.map {
            DeviceInfo(it.deviceId.toHex(), it.name, it.deviceType, it.os, it.joinedUnix)
        },
    )

    /** We requested: our own request succeeded; each target responded or not. */
    fun applyResult(selfId: String, results: List<ProbeEntry>, nowMs: Long): ProbeState {
        var s = record(selfId, EventKind.REQUEST, nowMs, true)
        for (r in results) {
            s = s.record(r.deviceId.toHex(), EventKind.RESPONSE, r.unixMs, r.responded)
        }
        return s
    }

    /** We were probed by [requesterHex]: we responded, and we saw their request. */
    fun applyNotice(selfId: String, requesterHex: String, nowMs: Long): ProbeState =
        record(selfId, EventKind.RESPONSE, nowMs, true)
            .record(requesterHex, EventKind.REQUEST, nowMs, true)

    fun toJsonString(): String {
        val obj = JSONObject()
        val arr = JSONArray()
        for (d in devices) {
            arr.put(JSONObject().apply {
                put("id", d.deviceId); put("name", d.name)
                put("type", d.deviceType); put("os", d.os); put("joined", d.joinedUnix)
            })
        }
        obj.put("devices", arr)
        val ev = JSONObject()
        for ((id, e) in events) {
            ev.put(id, JSONObject().apply {
                put("kind", e.kind.name); put("ms", e.unixMs); put("ok", e.ok)
            })
        }
        obj.put("events", ev)
        return obj.toString()
    }

    fun persist(context: Context) {
        runCatching {
            val f = File(context.filesDir, "probe-state.json")
            val tmp = File(context.filesDir, "probe-state.json.tmp")
            tmp.writeText(toJsonString())
            tmp.renameTo(f)
        }
    }

    companion object {
        fun fromJsonString(raw: String): ProbeState = runCatching {
            val obj = JSONObject(raw)
            val devArr = obj.optJSONArray("devices") ?: JSONArray()
            val devices = (0 until devArr.length()).map { i ->
                val d = devArr.getJSONObject(i)
                DeviceInfo(
                    d.optString("id"), d.optString("name"),
                    d.optString("type"), d.optString("os"), d.optLong("joined"),
                )
            }
            val evObj = obj.optJSONObject("events") ?: JSONObject()
            val events = HashMap<String, ProbeEvent>()
            for (id in evObj.keys()) {
                val e = evObj.getJSONObject(id)
                val kind = runCatching { EventKind.valueOf(e.optString("kind")) }.getOrDefault(EventKind.RESPONSE)
                events[id] = ProbeEvent(kind, e.optLong("ms"), e.optBoolean("ok"))
            }
            ProbeState(devices, events)
        }.getOrDefault(ProbeState())

        fun load(context: Context): ProbeState = runCatching {
            val f = File(context.filesDir, "probe-state.json")
            if (!f.exists()) return ProbeState()
            fromJsonString(f.readText())
        }.getOrDefault(ProbeState())
    }
}
