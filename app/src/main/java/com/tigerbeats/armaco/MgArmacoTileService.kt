package com.tigerbeats.armaco

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Android Quick Settings tile for one-tap MG ARMAC-O ON/OFF control.
 * Long-press opens [SystemArmacoActivity] via QS_TILE_PREFERENCES.
 */
class MgArmacoTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        SystemArmacoEngine.initialize(applicationContext)
        syncTileUi()
    }

    override fun onClick() {
        super.onClick()
        SystemArmacoEngine.initialize(applicationContext)
        SystemArmacoEngine.toggle(applicationContext)
        syncTileUi()
        MgArmacoPresetTileService.requestSync(applicationContext)
    }

    private fun syncTileUi() {
        val tile = qsTile ?: return
        val state = SystemArmacoEngine.state.value
        val active = state.isEnabled
        val profileLabel = if (state.config.signatureProfile != ArmacoSignatureProfile.NONE) {
            state.config.signatureProfile.shortBadge
        } else {
            state.config.preset.displayName
        }
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "MG ARMAC-O"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (active) profileLabel else "Tap to enable"
        }
        tile.contentDescription = if (active) {
            "MG ARMAC-O active, $profileLabel"
        } else {
            "MG ARMAC-O off, tap to enable"
        }
        tile.updateTile()
    }

    companion object {
        fun requestSync(context: Context) {
            try {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, MgArmacoTileService::class.java)
                )
            } catch (_: Exception) {}
        }
    }
}
