package com.sy.android.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class UploadTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (SyncForegroundService.state.value.connected) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        SyncForegroundService.sendAction(this, SyncForegroundService.ACTION_UPLOAD_NOW)
    }
}
