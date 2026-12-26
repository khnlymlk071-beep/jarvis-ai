package com.aiassistant.device.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class NearbyStop(
    val code: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val distMeters: Int
)

data class LiveArrival(
    val line: String,
    val etaMinutes: Int,
    val hhmm: String,
    val dest: String
)

/**
 * Date-partitioned Israeli MOT lookup (Open Bus Stride with Asia/Jerusalem date_from/date_to)
 * + real-time SIRI arrivals from curlbus.app.
 */
object TransitClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun fetchNearbyStops(lat: Double, lon: Double): List<NearbyStop> = withContext(Dispatchers.IO) {
        val ilTz = TimeZone.getTimeZone("Asia/Jerusalem")
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = ilTz }
        val cal = Calendar.getInstance(ilTz)
        val today = fmt.format(cal.time)
        cal.add(Calendar.DAY_OF_YEAR, -1)
        val yesterday = fmt.format(cal.time)

        val byCode = LinkedHashMap<String, NearbyStop>()
        for (datePair in listOf(today to today, yesterday to yesterday)) {
            for (delta in listOf(0.0045, 0.009)) {
                val url = "https://open-bus-stride-api.hasadna.org.il/gtfs_stops/list" +
                    "?date_from=${datePair.first}&date_to=${datePair.second}" +
                    "&lat__greater=${lat - delta}&lat__less=${lat + delta}" +
                    "&lon__greater=${lon - delta}&lon__less=${lon + delta}" +
                    "&limit=500"
                val body = try {
                    http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                        if (r.isSuccessful) r.body?.string().orEmpty() else ""
                    }
                } catch (_: Throwable) { "" }
                if (!body.trim().startsWith("[")) continue
                val arr = JSONArray(body)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val code = o.optString("code", "").trim()
                    val name = o.optString("name", "תחנה").trim()
                    val sLat = o.optDouble("lat", Double.NaN)
                    val sLon = o.optDouble("lon", Double.NaN)
                    if (code.length >= 4 && !sLat.isNaN() && !sLon.isNaN() && !byCode.containsKey(code)) {
                        byCode[code] = NearbyStop(code, name, sLat, sLon, haversineMeters(lat, lon, sLat, sLon))
                    }
                }
                if (byCode.size >= 6) break
            }
            if (byCode.isNotEmpty()) break
        }
        byCode.values.sortedBy { it.distMeters }.take(6)
    }

    suspend fun fetchLiveArrivals(stopCode: String): List<LiveArrival> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://curlbus.app/$stopCode")
            .header("Accept", "application/json")
            .build()
        val body = try {
            http.newCall(req).execute().use { r ->
                if (r.isSuccessful) r.body?.string().orEmpty() else ""
            }
        } catch (_: Throwable) { "" }
        if (!body.trim().startsWith("{")) return@withContext emptyList()
        val visits = JSONObject(body).optJSONObject("visits")?.optJSONArray(stopCode) ?: return@withContext emptyList()

        val ilTz = TimeZone.getTimeZone("Asia/Jerusalem")
        val nowCal = Calendar.getInstance(ilTz)
        val nowMins = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)
        val out = mutableListOf<LiveArrival>()
        for (i in 0 until visits.length()) {
            val v = visits.optJSONObject(i) ?: continue
            val line = v.optString("line_name", "").trim()
                .ifBlank { v.optString("line", "").trim() }
                .ifBlank { v.optString("published_line_name", "").trim() }
            if (line.isBlank()) continue
            val etaIso = v.optString("eta", "").trim()
                .ifBlank { v.optString("expected_arrival_time", "").trim() }
                .ifBlank { v.optString("aimed_arrival_time", "").trim() }
            val etaMins = parseIsoMinutes(etaIso) ?: continue
            var diff = etaMins - nowMins
            if (diff < -60) diff += 1440
            if (diff < 0) diff = 0
            val dest = v.optString("destination", "").trim().ifBlank { v.optString("static_info", "").trim() }
            val hhmm = String.format(Locale.US, "%02d:%02d", (etaMins / 60) % 24, etaMins % 60)
            out.add(LiveArrival(line, diff, hhmm, dest))
        }
        out.sortedBy { it.etaMinutes }.take(12)
    }

    private fun parseIsoMinutes(iso: String): Int? {
        val m = Regex("T(\\d{2}):(\\d{2})").find(iso) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: return null
        return h * 60 + min
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return (2 * r * asin(sqrt(a))).toInt()
    }
}
