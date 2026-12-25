package com.sy.android

import android.app.Application
import android.os.Build
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.ShizukuProvider

class SyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val isMainProcess = getProcessName() == packageName
        runCatching { ShizukuProvider.enableMultiProcessSupport(isMainProcess) }
        if (isMainProcess) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
            }
        } else {
            runCatching { ShizukuProvider.requestBinderForNonProviderProcess(this) }
        }
    }
}
