package com.pulsereply.autoresponder.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.pulsereply.autoresponder.data.AppRepository

class AutomationTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        AppRepository.init(applicationContext)
        AutoReplyListenerService.ensureReboundIfGranted(applicationContext)
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        AppRepository.init(applicationContext)
        AutoReplyListenerService.ensureReboundIfGranted(applicationContext)
        AppRepository.toggleMaster()
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val enabled = AppRepository.snapshot.settings.masterEnabled
        val hasPerm = AutoReplyListenerService.isNotificationAccessGranted(applicationContext)

        tile.state = when {
            !hasPerm -> Tile.STATE_UNAVAILABLE
            enabled -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "PulseReply"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !hasPerm -> "Needs access"
                enabled -> "Active"
                else -> "Paused"
            }
        }
        tile.updateTile()
    }
}
