package com.sy.android.data

import android.content.Context
import android.net.Uri
import android.os.Build
import com.sy.android.proto.Keys
import com.sy.android.proto.SyCrypto
import com.sy.android.proto.hexToBytes
import com.sy.android.proto.toHex
import org.json.JSONObject
import java.io.File

enum class BackendPreference(val label: String) {
    AUTO("自动（优先 Shizuku）"),
    SHIZUKU("仅 Shizuku"),
    STANDARD("标准 ClipboardManager（Root/LSPosed）"),
    MANUAL("仅手动上传（免特权）"),
}

/**
 * Multi-process-safe configuration backed by an atomically-written JSON file
 * with stat()-based reload caching. Migrates legacy SharedPreferences once.
 */
class SyConfig(context: Context) {
    private val appContext = context.applicationContext
    private val configFile = File(appContext.filesDir, "sy_config.json")
    private val keysFile = File(appContext.filesDir, "keys")

    private fun readObj(): JSONObject = synchronized(lock) {
        ensureMigratedLocked()
        val mod = configFile.lastModified()
        val len = configFile.length()
        if (cachedObj == null || mod != cachedLastMod || len != cachedLength) {
            cachedObj = if (configFile.exists()) {
                runCatching { JSONObject(configFile.readText()) }.getOrDefault(JSONObject())
            } else {
                JSONObject()
            }
            cachedLastMod = mod
            cachedLength = len
        }
        cachedObj!!
    }

    private fun mutate(block: JSONObject.() -> Unit) = synchronized(lock) {
        val obj = readObj()
        obj.block()
        val tmp = File(appContext.filesDir, "sy_config.json.tmp.${android.os.Process.myPid()}")
        tmp.writeText(obj.toString())
        if (!tmp.renameTo(configFile)) {
            configFile.writeText(obj.toString())
            tmp.delete()
        }
        cachedObj = obj
        cachedLastMod = configFile.lastModified()
        cachedLength = configFile.length()
    }

    private fun ensureMigratedLocked() {
        if (migrated || configFile.exists()) {
            migrated = true
            return
        }
        migrated = true
        val prefs = appContext.getSharedPreferences("sy_config", Context.MODE_PRIVATE)
        val all = prefs.all
        if (all.isEmpty()) return
        val obj = JSONObject()
        for ((k, v) in all) {
            if (k == "pending_otpauth_uri" || k == "pending_totp_secret") continue
            if (v != null) obj.put(k, v)
        }
        val tmp = File(appContext.filesDir, "sy_config.json.tmp.${android.os.Process.myPid()}")
        tmp.writeText(obj.toString())
        if (!tmp.renameTo(configFile)) {
            configFile.writeText(obj.toString())
            tmp.delete()
        }
        cachedObj = obj
        cachedLastMod = configFile.lastModified()
        cachedLength = configFile.length()
    }

    var server: String
        get() = readObj().optString("server", "")
        set(value) = mutate { put("server", value.trim()) }

    var certSha256: String
        get() = readObj().optString("cert_sha256", "")
        set(value) = mutate { put("cert_sha256", value.trim().lowercase()) }

    var username: String
        get() = readObj().optString("username", "")
        set(value) = mutate { put("username", value.trim().lowercase()) }

    // Never persist new enrollment secrets. Consume legacy preferences on first access.
    var pendingOtpauthUri: String?
        get() {
            val prefs = appContext.getSharedPreferences("sy_config", Context.MODE_PRIVATE)
            if (prefs.contains("pending_otpauth_uri")) {
                pending = prefs.getString("pending_otpauth_uri", null)
                prefs.edit().remove("pending_otpauth_uri").remove("pending_totp_secret").apply()
            }
            return pending
        }
        set(value) {
            pending = value
            val prefs = appContext.getSharedPreferences("sy_config", Context.MODE_PRIVATE)
            if (prefs.contains("pending_otpauth_uri") || prefs.contains("pending_totp_secret")) {
                prefs.edit().remove("pending_otpauth_uri").remove("pending_totp_secret").apply()
            }
        }

    var deviceIdHex: String
        get() {
            var id = readObj().optString("device_id", "")
            if (id.length != 32) {
                id = SyCrypto.randomBytes(16).toHex()
                mutate { put("device_id", id) }
            }
            return id
        }
        set(value) = mutate { put("device_id", value.trim().lowercase()) }

    fun deviceIdBytes(): ByteArray = deviceIdHex.hexToBytes()

    var deviceName: String
        get() = readObj().optString("device_name", "").takeIf { it.isNotBlank() }
            ?: defaultDeviceName()
        set(value) = mutate { put("device_name", value.trim()) }

    var maxItemBytes: Long
        get() = readObj().optLong("max_item_bytes", 20L * 1024 * 1024)
        set(value) = mutate { put("max_item_bytes", value) }

    /** Cap for targeted (direct) uploads; 0 = unlimited. Bypasses maxItemBytes. */
    var directUploadMaxBytes: Long
        get() = readObj().optLong("direct_upload_max_bytes", 2L * 1024 * 1024 * 1024)
        set(value) = mutate { put("direct_upload_max_bytes", value) }

    /** Custom SAF tree URI chosen via ACTION_OPEN_DOCUMENT_TREE; null means default Download/SyClip. */
    var storageTreeUri: Uri?
        get() = readObj().optString("storage_tree_uri", "").takeIf { it.isNotEmpty() }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        set(value) = mutate {
            if (value == null) remove("storage_tree_uri") else put("storage_tree_uri", value.toString())
        }

    var storageDisplayLabel: String
        get() = storageTreeUri?.let {
            readObj().optString("storage_display_label", "").takeIf { s -> s.isNotEmpty() }
        } ?: "Download/SyClip（默认）"
        set(value) = mutate { put("storage_display_label", value) }

    var backendPreference: BackendPreference
        get() = runCatching {
            BackendPreference.valueOf(readObj().optString("backend_pref", BackendPreference.AUTO.name))
        }.getOrDefault(BackendPreference.AUTO)
        set(value) = mutate { put("backend_pref", value.name) }

    var ignoreSensitive: Boolean
        get() = readObj().optBoolean("ignore_sensitive", true)
        set(value) = mutate { put("ignore_sensitive", value) }

    var autoStart: Boolean
        get() = readObj().optBoolean("auto_start", true)
        set(value) = mutate { put("auto_start", value) }

    var historyMaxItems: Int
        get() = readObj().optInt("history_max_items", 500)
        set(value) = mutate { put("history_max_items", value) }

    var federated: Boolean
        get() = readObj().optBoolean("federated", false)
        set(value) = mutate { put("federated", value) }

    fun isPaired(): Boolean = server.isNotBlank() && certSha256.length == 64 && username.isNotBlank() && keysFile.exists()

    fun saveKeys(keys: Keys) {
        keysFile.writeBytes(keys.toBytes())
        keysFile.setReadable(false, false)
        keysFile.setReadable(true, true)
        keysFile.setWritable(false, false)
        keysFile.setWritable(true, true)
    }

    fun loadKeys(): Keys? {
        if (!keysFile.exists()) return null
        val raw = keysFile.readBytes()
        if (raw.size != 64) return null
        return Keys.fromBytes(raw)
    }

    fun clearPairing() {
        pending = null
        mutate {
            remove("server")
            remove("cert_sha256")
            remove("username")
            remove("federated")
        }
        keysFile.delete()
    }

    companion object {
        private val lock = Any()
        private var migrated = false
        private var cachedObj: JSONObject? = null
        private var cachedLastMod: Long = -1L
        private var cachedLength: Long = -1L
        private var pending: String? = null

        fun defaultDeviceName(): String {
            val model = Build.MODEL?.trim().orEmpty()
            return if (model.isNotEmpty()) model else "Android"
        }
    }
}
