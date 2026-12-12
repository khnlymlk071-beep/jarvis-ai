package com.aiassistant.device.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.json.JSONObject

class DeviceControlTool(private val context: Context) {

    fun getDeviceStatus(): JSONObject {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val wifiConnected = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val mediaVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

        return JSONObject().apply {
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("androidVersion", Build.VERSION.RELEASE)
            put("batteryPercent", batteryPct)
            put("wifiConnected", wifiConnected)
            put("mediaVolume", "$mediaVol/$maxVol")
            put("currentTimeMillis", System.currentTimeMillis())
        }
    }

    fun setFlashlight(enabled: Boolean): JSONObject {
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = camManager.cameraIdList.firstOrNull()
            ?: return JSONObject().put("error", "No camera flash available.")
        camManager.setTorchMode(cameraId, enabled)
        return JSONObject().put("status", "flashlight_${if (enabled) "on" else "off"}")
    }

    fun makePhoneCall(phoneNumber: String): JSONObject {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return JSONObject().put("error", "CALL_PHONE permission is not granted.")
        }
        val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$phoneNumber")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return JSONObject().put("status", "calling").put("phoneNumber", phoneNumber)
    }

    fun openUrl(url: String): JSONObject {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return JSONObject().put("status", "opened_url").put("url", url)
    }

    fun setAlarm(hour: Int, minute: Int, message: String): JSONObject {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_MESSAGE, message)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return JSONObject().put("status", "alarm_set").put("time", "%02d:%02d".format(hour, minute))
    }

    fun setTimer(seconds: Int, message: String): JSONObject {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceAtLeast(1))
            putExtra(AlarmClock.EXTRA_MESSAGE, message)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return JSONObject().put("status", "timer_started").put("seconds", seconds)
    }

    fun setBrightness(level: Int): JSONObject {
        if (!Settings.System.canWrite(context)) {
            return JSONObject().put("error", "WRITE_SETTINGS permission not granted.")
        }
        val clamped = level.coerceIn(0, 255)
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        )
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, clamped)
        return JSONObject().put("status", "brightness_updated").put("level", clamped)
    }

    fun setMediaVolume(percent: Int): JSONObject {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = ((percent.coerceIn(0, 100) / 100.0) * max).toInt()
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        return JSONObject().put("status", "volume_updated").put("volume", "$target/$max")
    }

    fun openWifiPanel(): JSONObject {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return JSONObject().put("status", "opened_wifi_panel")
    }

    fun openBluetoothSettings(): JSONObject {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return JSONObject().put("status", "opened_bluetooth_settings")
    }

    fun openAirplaneSettings(): JSONObject {
        val intent = Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return JSONObject().put("status", "opened_airplane_settings")
    }

    fun setRingerMode(mode: String): JSONObject {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val target = when (mode.lowercase()) {
            "silent" -> AudioManager.RINGER_MODE_SILENT
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        return try {
            audio.ringerMode = target
            JSONObject().put("status", "ringer_updated").put("mode", mode)
        } catch (t: Throwable) {
            JSONObject().put("error", t.message ?: "Cannot change ringer mode without Do Not Disturb permission.")
        }
    }

    fun runDeviceDiagnostics(): JSONObject {
        val out = JSONObject()
        try {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            out.put("battery_percent", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            out.put("is_charging", bm.isCharging)
        } catch (_: Throwable) {}
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val mi = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            out.put("ram_free_mb", mi.availMem / (1024L * 1024L))
            out.put("ram_total_mb", mi.totalMem / (1024L * 1024L))
        } catch (_: Throwable) {}
        try {
            val stat = android.os.StatFs(android.os.Environment.getDataDirectory().path)
            val freeGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
            val totalGb = (stat.blockCountLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
            out.put("storage_free_gb", "%.1f".format(freeGb))
            out.put("storage_total_gb", "%.1f".format(totalGb))
        } catch (_: Throwable) {}
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            val netType = when {
                caps == null -> "offline"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                else -> "connected"
            }
            out.put("network", netType)
        } catch (_: Throwable) {}
        return out
    }

    fun takeSystemScreenshot(): JSONObject {
        val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance
            ?: return JSONObject().put("error", "Accessibility service is not enabled.")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val ok = acc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
            JSONObject().put("status", if (ok) "screenshot_taken" else "screenshot_failed")
        } else {
            JSONObject().put("error", "System screenshot requires Android 9+.")
        }
    }
}
