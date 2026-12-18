package com.sy.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sy.android.data.SyConfig

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val cfg = SyConfig(context)
            if (cfg.autoStart && cfg.isPaired()) {
                SyncForegroundService.start(context)
            }
        }
    }
}
