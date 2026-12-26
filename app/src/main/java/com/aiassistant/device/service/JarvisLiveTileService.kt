package com.aiassistant.device.service

import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.aiassistant.device.core.GeminiLiveService
import com.aiassistant.device.core.LiveState

class JarvisLiveTileService : TileService() {
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        GeminiLiveService.toggle(applicationContext)
        syncTile()
    }

    private fun syncTile() {
        mainHandler.post {
            val t = qsTile ?: return@post
            val active = GeminiLiveService.state.value != LiveState.IDLE && GeminiLiveService.state.value != LiveState.ERROR
            t.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            t.label = if (active) "ג'רוויס • חי" else "ג'רוויס חי"
            t.updateTile()
        }
    }
}
