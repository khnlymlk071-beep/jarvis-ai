package com.aiassistant.device.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.aiassistant.device.tools.InternalMusicPlayer

class JarvisMusicTileService : TileService() {

    private fun syncTile() {
        val tile = qsTile ?: return
        val playing = InternalMusicPlayer.isPlayingNow
        tile.state = if (playing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (playing) "מנגן (מעורבב)" else "כבוי"
        }
        tile.updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onClick() {
        super.onClick()
        if (!InternalMusicPlayer.isPlayingNow) {
            InternalMusicPlayer.playShuffle(this)
        } else {
            InternalMusicPlayer.stop(this)
        }
        mainHandler.post { syncTile() }
    }
}
