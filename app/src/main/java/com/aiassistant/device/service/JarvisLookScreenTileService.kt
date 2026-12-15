package com.aiassistant.device.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

class JarvisLookScreenTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.state = Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = "הסבר מסך"
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val acc = AssistantAccessibilityService.instance
        if (acc == null) {
            Toast.makeText(this, "יש להפעיל שירות נגישות לג'ארוויס בהגדרות", Toast.LENGTH_LONG).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
        Handler(Looper.getMainLooper()).postDelayed({
            acc.triggerBackgroundScreenExplain()
        }, 480L)
    }
}
