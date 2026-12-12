package com.aiassistant.device.agent

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.aiassistant.device.service.AssistantNotificationListenerService
import com.aiassistant.device.tools.CalendarTool
import com.aiassistant.device.tools.CallLogTool
import org.json.JSONObject

class JarvisProactiveMonitor(private val context: Context) {
    private val calendarTool = CalendarTool(context)
    private val callLogTool = CallLogTool(context)
    private var lastLowBatteryAlert = 0L
    private var lastScreenHash = 0

    fun collectContextSnapshot(): String? {
        val signals = mutableListOf<String>()

        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 100

        val now = System.currentTimeMillis()
        if (pct <= 15 && !isCharging && now - lastLowBatteryAlert > 15 * 60_000L) {
            lastLowBatteryAlert = now
            signals.add("Battery is critically low at $pct% and not charging.")
        }

        val calls = callLogTool.getRecentCalls(3).optJSONArray("calls")
        if (calls != null && calls.length() > 0) {
            val latestCall = calls.optJSONObject(0)
            if (latestCall?.optString("type") == "missed") {
                val who = latestCall.optString("name").ifBlank { latestCall.optString("number") }
                signals.add("Recent missed call from $who at ${latestCall.optString("date")}.")
            }
        }

        val notifJson: JSONObject = AssistantNotificationListenerService.getRecentNotifications(5)
        val notifCount = notifJson.optInt("count", 0)
        if (notifCount > 0) {
            val latest = notifJson.optJSONArray("notifications")?.optJSONObject(0)
            val title = latest?.optString("title").orEmpty()
            if (title.isNotBlank()) {
                signals.add("$notifCount recent notifications (latest from $title).")
            }
        }

        val calJson = calendarTool.listUpcomingEvents(1)
        val events = calJson.optJSONArray("events")
        if (events != null && events.length() > 0) {
            val first = events.optJSONObject(0)
            val title = first?.optString("title").orEmpty()
            val start = first?.optString("start").orEmpty()
            if (title.isNotBlank()) {
                signals.add("Upcoming calendar event: $title at $start.")
            }
        }

        val screenObj = com.aiassistant.device.service.AssistantAccessibilityService.instance?.dumpScreenTree()
        if (screenObj != null) {
            val pkg = screenObj.optString("package", "")
            val nodesStr = screenObj.optJSONArray("nodes")?.toString()?.take(450).orEmpty()
            if (pkg.isNotBlank() && pkg != context.packageName) {
                val screenSummary = "User is currently viewing app '$pkg': $nodesStr"
                val h = screenSummary.hashCode()
                if (h != lastScreenHash) {
                    lastScreenHash = h
                    signals.add(screenSummary)
                }
            }
        }

        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
            @Suppress("MissingPermission")
            val loc = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
            if (loc != null && loc.hasSpeed() && loc.speed > 5.0f) {
                signals.add("User appears to be driving/traveling (${(loc.speed * 3.6f).toInt()} km/h)—offer navigation or music.")
            }
        } catch (_: Throwable) {}

        return if (signals.isEmpty()) null else signals.joinToString(" ")
    }
}
