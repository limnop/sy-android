package com.sy.android.clipboard

import android.content.ClipData
import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.Method
import java.lang.reflect.Proxy

private const val TAG = "SyShizukuClip"

/**
 * Silent background clipboard monitor & reader powered by Shizuku (ADB shell / Root UID).
 * Uses ShizukuBinderWrapper around the system `clipboard` service (`IClipboard`) with
 * multi-API reflection covering Android 10 through Android 16+.
 */
class ShizukuClipboardBackend(private val context: Context) : ClipboardBackend {
    override val name: String = "Shizuku (IClipboard)"

    private var iClipboard: Any? = null
    private var registeredListener: Any? = null

    private fun callingPkg(): String =
        if (Shizuku.getUid() == 0) context.packageName else "com.android.shell"

    private fun ensureService(): Any? {
        iClipboard?.let { return it }
        if (!isAvailable()) return null
        return runCatching {
            val rawBinder = SystemServiceHelper.getSystemService("clipboard") ?: return null
            val wrapped = ShizukuBinderWrapper(rawBinder)
            val stubClass = Class.forName("android.content.IClipboard\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            asInterface.invoke(null, wrapped)?.also { iClipboard = it }
        }.onFailure { Log.w(TAG, "Failed to bind IClipboard via Shizuku", it) }.getOrNull()
    }

    override fun start(onChanged: () -> Unit) {
        stop()
        val svc = ensureService() ?: return
        runCatching {
            val listenerIface = Class.forName("android.content.IOnPrimaryClipChangedListener")
            val stubClass = Class.forName("android.content.IOnPrimaryClipChangedListener\$Stub")
            val proxy = createListenerStub(stubClass, listenerIface, onChanged)
            val addMethod = findBestMethod(svc.javaClass, "addPrimaryClipChangedListener")
                ?: error("addPrimaryClipChangedListener not found")
            val args = buildArgsForMethod(addMethod, listener = proxy)
            addMethod.invoke(svc, *args)
            registeredListener = proxy
            Log.i(TAG, "Registered Shizuku IClipboard listener (${addMethod.parameterTypes.size} args)")
        }.onFailure {
            Log.w(TAG, "Failed to register Shizuku clipboard listener", it)
        }
    }

    override fun stop() {
        val svc = iClipboard
        val listener = registeredListener
        registeredListener = null
        if (svc != null && listener != null) {
            runCatching {
                val removeMethod = findBestMethod(svc.javaClass, "removePrimaryClipChangedListener")
                if (removeMethod != null) {
                    val args = buildArgsForMethod(removeMethod, listener = listener)
                    removeMethod.invoke(svc, *args)
                }
            }
        }
        iClipboard = null
    }

    override fun readPrimaryClip(): ClipData? {
        val svc = ensureService() ?: return null
        return runCatching {
            val getMethod = findBestMethod(svc.javaClass, "getPrimaryClip")
                ?: error("getPrimaryClip not found")
            val args = buildArgsForMethod(getMethod, listener = null)
            getMethod.invoke(svc, *args) as? ClipData
        }.onFailure {
            Log.w(TAG, "Shizuku getPrimaryClip failed", it)
        }.getOrNull()
    }

    private fun createListenerStub(stubClass: Class<*>, listenerIface: Class<*>, onChanged: () -> Unit): Any {
        // Subclassing Stub dynamically via Binder directly handles transaction code 1 (dispatchPrimaryClipChanged).
        val descriptor = "android.content.IOnPrimaryClipChangedListener"
        val binder = object : android.os.Binder() {
            override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
                if (code == FIRST_CALL_TRANSACTION) {
                    runCatching { data.enforceInterface(descriptor) }
                    onChanged()
                    return true
                }
                return super.onTransact(code, data, reply, flags)
            }
        }
        val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
        return asInterface.invoke(null, binder) ?: Proxy.newProxyInstance(
            listenerIface.classLoader,
            arrayOf(listenerIface)
        ) { _, m, _ ->
            if (m.name == "dispatchPrimaryClipChanged") onChanged()
            null
        }
    }

    private fun findBestMethod(clazz: Class<*>, name: String): Method? =
        clazz.methods.filter { it.name == name }.maxByOrNull { it.parameterTypes.size }

    private fun buildArgsForMethod(method: Method, listener: Any?): Array<Any?> {
        val params = method.parameterTypes
        val out = arrayOfNulls<Any?>(params.size)
        val pkg = callingPkg()
        var stringIdx = 0
        var intIdx = 0
        for (i in params.indices) {
            val t = params[i]
            out[i] = when {
                listener != null && t.name.contains("IOnPrimaryClipChangedListener") -> listener
                t == String::class.java -> {
                    val v = if (stringIdx == 0) pkg else null // 1st String = callingPackage, 2nd = attributionTag
                    stringIdx++
                    v
                }
                t == Int::class.javaPrimitiveType || t == Int::class.javaObjectType -> {
                    val v = if (intIdx == 0) 0 else 0 // userId=0, deviceId=0 (DEVICE_ID_DEFAULT)
                    intIdx++
                    v
                }
                t == Boolean::class.javaPrimitiveType -> false
                else -> null
            }
        }
        return out
    }

    companion object {
        fun isAvailable(): Boolean = runCatching {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        fun isBinderAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    }
}
