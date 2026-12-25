package com.sy.android.data

import android.content.Context
import android.net.Uri
import android.os.Build
import com.sy.android.proto.Keys
import com.sy.android.proto.SyCrypto
import com.sy.android.proto.hexToBytes
import com.sy.android.proto.toHex
import java.io.File

enum class BackendPreference(val label: String) {
    AUTO("自动（优先 Shizuku）"),
    SHIZUKU("仅 Shizuku"),
    STANDARD("标准 ClipboardManager（Root/LSPosed）"),
    MANUAL("仅手动上传（免特权）"),
}

class SyConfig(private val context: Context) {
    private val prefs = context.getSharedPreferences("sy_config", Context.MODE_PRIVATE)
    private val keysFile = File(context.filesDir, "keys")

    var server: String
        get() = prefs.getString("server", "") ?: ""
        set(value) = prefs.edit().putString("server", value.trim()).apply()

    var certSha256: String
        get() = prefs.getString("cert_sha256", "") ?: ""
        set(value) = prefs.edit().putString("cert_sha256", value.trim().lowercase()).apply()

    var username: String
        get() = prefs.getString("username", "") ?: ""
        set(value) = prefs.edit().putString("username", value.trim().lowercase()).apply()

    // Never persist new enrollment secrets. Consume legacy preferences on first access.
    var pendingOtpauthUri: String?
        get() {
            if (prefs.contains("pending_otpauth_uri")) {
                pending = prefs.getString("pending_otpauth_uri", null)
                prefs.edit().remove("pending_otpauth_uri").remove("pending_totp_secret").apply()
            }
            return pending
        }
        set(value) {
            pending = value
            prefs.edit().remove("pending_otpauth_uri").remove("pending_totp_secret").apply()
        }

    var deviceIdHex: String
        get() {
            var id = prefs.getString("device_id", null)
            if (id.isNullOrEmpty() || id.length != 32) {
                id = SyCrypto.randomBytes(16).toHex()
                prefs.edit().putString("device_id", id).apply()
            }
            return id
        }
        set(value) = prefs.edit().putString("device_id", value.trim().lowercase()).apply()

    fun deviceIdBytes(): ByteArray = deviceIdHex.hexToBytes()

    var deviceName: String
        get() = prefs.getString("device_name", null)?.takeIf { it.isNotBlank() }
            ?: defaultDeviceName()
        set(value) = prefs.edit().putString("device_name", value.trim()).apply()

    var maxItemBytes: Long
        get() = prefs.getLong("max_item_bytes", 20L * 1024 * 1024)
        set(value) = prefs.edit().putLong("max_item_bytes", value).apply()

    /** Cap for targeted (direct) uploads; 0 = unlimited. Bypasses maxItemBytes. */
    var directUploadMaxBytes: Long
        get() = prefs.getLong("direct_upload_max_bytes", 2L * 1024 * 1024 * 1024)
        set(value) = prefs.edit().putLong("direct_upload_max_bytes", value).apply()

    /** Custom SAF tree URI chosen via ACTION_OPEN_DOCUMENT_TREE; null means default Download/SyClip. */
    var storageTreeUri: Uri?
        get() = prefs.getString("storage_tree_uri", null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        set(value) = prefs.edit().putString("storage_tree_uri", value?.toString()).apply()

    var storageDisplayLabel: String
        get() = storageTreeUri?.let { prefs.getString("storage_display_label", null) } ?: "Download/SyClip（默认）"
        set(value) = prefs.edit().putString("storage_display_label", value).apply()

    var backendPreference: BackendPreference
        get() = runCatching {
            BackendPreference.valueOf(prefs.getString("backend_pref", BackendPreference.AUTO.name)!!)
        }.getOrDefault(BackendPreference.AUTO)
        set(value) = prefs.edit().putString("backend_pref", value.name).apply()

    var ignoreSensitive: Boolean
        get() = prefs.getBoolean("ignore_sensitive", true)
        set(value) = prefs.edit().putBoolean("ignore_sensitive", value).apply()

    var autoStart: Boolean
        get() = prefs.getBoolean("auto_start", true)
        set(value) = prefs.edit().putBoolean("auto_start", value).apply()

    var historyMaxItems: Int
        get() = prefs.getInt("history_max_items", 500)
        set(value) = prefs.edit().putInt("history_max_items", value).apply()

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
        prefs.edit()
            .remove("server")
            .remove("cert_sha256")
            .remove("username")
            .remove("pending_totp_secret")
            .remove("pending_otpauth_uri")
            .apply()
        keysFile.delete()
    }

    companion object {
        private var pending: String? = null
        fun defaultDeviceName(): String {
            val model = Build.MODEL?.trim().orEmpty()
            return if (model.isNotEmpty()) model else "Android"
        }
    }
}
