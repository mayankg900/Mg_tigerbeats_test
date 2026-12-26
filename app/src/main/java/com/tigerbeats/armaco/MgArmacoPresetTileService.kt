package com.tigerbeats.armaco

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Android Quick Settings tile that cycles through MG ARMAC-O acoustic presets
 * (Song Lover -> Cinema 3D -> Music Studio -> Bass Beast -> Gaming 3D -> Vocal Clear)
 * directly from the notification shade.
 */
class MgArmacoPresetTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        SystemArmacoEngine.initialize(applicationContext)
        syncTileUi()
    }

    override fun onClick() {
        super.onClick()
        SystemArmacoEngine.initialize(applicationContext)
        val current = SystemArmacoEngine.state.value.config.preset
        val presets = ArmacoPreset.entries
        val next = presets[(presets.indexOf(current) + 1) % presets.size]
        SystemArmacoEngine.setPreset(applicationContext, next)
        if (!SystemArmacoEngine.state.value.isEnabled) {
            SystemArmacoEngine.start(applicationContext)
        }
        syncTileUi()
        MgArmacoTileService.requestSync(applicationContext)
    }

    private fun syncTileUi() {
        val tile = qsTile ?: return
        val state = SystemArmacoEngine.state.value
        val active = state.isEnabled
        val preset = state.config.preset
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (state.config.signatureProfile != ArmacoSignatureProfile.NONE) {
            state.config.signatureProfile.shortBadge
        } else {
            preset.displayName
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = "MGarmac-o Preset"
        }
        tile.contentDescription = "Cycle MGarmac-o preset, currently ${tile.label}"
        tile.updateTile()
    }

    companion object {
        fun requestSync(context: Context) {
            try {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, MgArmacoPresetTileService::class.java)
                )
            } catch (_: Exception) {}
        }
    }
}
