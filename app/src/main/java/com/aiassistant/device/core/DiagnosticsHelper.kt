package com.aiassistant.device.core

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.CancellationSignal
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import androidx.core.content.ContextCompat

data class SystemTelemetry(
    val micOk: Boolean,
    val audioRoute: String,
    val btConnected: Boolean,
    val batteryPct: Int,
    val charging: Boolean,
    val gpsAccuracyMeters: Int?,
    val musicActive: Boolean
) {
    fun shortLine(): String {
        val micTxt = if (micOk) "מיקרופון תקין" else "אין הרשאת מיקרופון"
        val gpsTxt = if (gpsAccuracyMeters != null) "GPS ±${gpsAccuracyMeters} מ׳" else "GPS לא זמין"
        val batTxt = if (batteryPct >= 0) "$batteryPct%${if (charging) " (טוען)" else ""}" else "--%"
        return "$micTxt • $audioRoute • $gpsTxt • $batTxt"
    }
}

object DiagnosticsHelper {
    fun snapshot(context: Context): SystemTelemetry {
        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val btDev = outs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        val btName = btDev?.productName?.toString()?.trim().orEmpty()
        val audioRoute = if (btDev != null) (if (btName.isNotBlank()) "בלוטות׳ $btName" else "בלוטות׳") else "רמקול"

        val bm = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val lvl = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bm?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = bm?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val pct = if (lvl >= 0 && scale > 0) (lvl * 100) / scale else -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val acc = getBestLastLocation(context)?.accuracy?.toInt()
        return SystemTelemetry(
            micOk = micOk,
            audioRoute = audioRoute,
            btConnected = btDev != null,
            batteryPct = pct,
            charging = charging,
            gpsAccuracyMeters = acc,
            musicActive = am.isMusicActive
        )
    }

    fun getBestLastLocation(context: Context): Location? {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val gps = try { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: SecurityException) { null }
        val net = try { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) } catch (_: SecurityException) { null }
        return when {
            gps != null && gps.accuracy <= 60f -> gps
            gps != null && net != null -> if (gps.time > net.time - 120_000L || gps.accuracy <= net.accuracy) gps else net
            gps != null -> gps
            else -> net
        }
    }

    suspend fun fetchFreshLocation(context: Context, timeoutMs: Long = 5500L): Location? {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val cached = getBestLastLocation(context)
        if (cached != null && System.currentTimeMillis() - cached.time < 25_000L && cached.accuracy <= 45f) {
            return cached
        }
        val provider = when {
            fine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> return cached
        }
        val fresh = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val cs = CancellationSignal()
                    cont.invokeOnCancellation { cs.cancel() }
                    try {
                        lm.getCurrentLocation(provider, cs, context.mainExecutor) { loc ->
                            if (cont.isActive) cont.resume(loc)
                        }
                    } catch (_: Throwable) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        } else {
            null
        }
        return fresh ?: cached
    }
}
