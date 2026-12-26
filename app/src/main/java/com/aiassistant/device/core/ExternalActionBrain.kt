package com.aiassistant.device.core

import android.content.Context
import android.content.Intent
import com.aiassistant.device.service.JarvisOverlayService
import com.aiassistant.device.tools.InternalMusicPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

sealed class PendingOverlayAction {
    data class RouteOverlay(
        val title: String,
        val summary: String,
        val profile: String,
        val originLat: Double,
        val originLon: Double,
        val destLat: Double,
        val destLon: Double,
        val polylineJson: String
    ) : PendingOverlayAction()

    data class FoodOverlay(
        val title: String,
        val centerLat: Double,
        val centerLon: Double,
        val placesJson: String
    ) : PendingOverlayAction()

    data class BusOverlay(
        val title: String,
        val linesText: String
    ) : PendingOverlayAction()
}

object ExternalActionBrain {
    @Volatile
    var pendingOverlay: PendingOverlayAction? = null
    @Volatile
    private var pendingAtMs: Long = 0L

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .build()

    private val yesWords = listOf("כן", "בטח", "פתח", "תפתח", "יאללה", "סבבה", "אוקיי", "אוקי", "תראה", "מפה", "בוא", "yes", "open", "show")
    private val noWords = listOf("לא", "בטל", "עזוב", "תעזוב", "סגור", "לא צריך", "no", "cancel", "close")

    /**
     * Unified brain for BOTH outside voice commands (from GeminiLiveService / Vosk)
     * and inside-app commands (from CommandPanel).
     * Returns a Hebrew response string if handled, or null to let the general LLM answer.
     */
    suspend fun tryHandle(context: Context, raw: String): String? {
        val text = raw.trim()
        if (text.isBlank()) return null
        val low = text.lowercase(Locale.getDefault())

        // 1. Handle close overlay command anytime
        if (low.contains("סגור מפה") || low.contains("סגור חלון") || low.contains("תסגור את המפה")) {
            JarvisOverlayService.hide(context)
            pendingOverlay = null
            return "סגרתי את המפה."
        }

        // 2. Check pending "want me to open a map?" confirmation (valid for 60 seconds)
        val pending = pendingOverlay
        if (pending != null && System.currentTimeMillis() - pendingAtMs < 60_000L) {
            val cleaned = low.replace(Regex("[.,!?״\"']"), "").trim()
            val isYes = yesWords.any { cleaned == it || cleaned.startsWith("$it ") || cleaned.contains("כן ") || cleaned.contains("תפתח") }
            val isNo = noWords.any { cleaned == it || cleaned.startsWith("$it ") }
            if (isYes) {
                pendingOverlay = null
                return launchOverlay(context, pending)
            }
            if (isNo) {
                pendingOverlay = null
                return "סבבה, לא פותח מפה."
            }
        }

        // 3. Music controls (direct internal shuffled player)
        if (low.contains("שים מוזיקה") || low.contains("תנגן מוזיקה") || low.contains("הפעל מוזיקה") || low.contains("מוזיקה בערבוב")) {
            InternalMusicPlayer.playShuffle(context)
            return "מפעיל מוזיקה בערבוב."
        }
        if (low.contains("כבה מוזיקה") || low.contains("תכבה מוזיקה") || low.contains("תפסיק מוזיקה")) {
            InternalMusicPlayer.stop(context)
            return "כיביתי את המוזיקה."
        }

        // 4. New songs check for local artists
        if (low.contains("שיר חדש") || low.contains("שירים חדשים") || low.contains("בדוק זמרים")) {
            return withContext(Dispatchers.IO) {
                val rep = NewSongWatcher.checkForNewSongs(context)
                if (rep.newReleases.isEmpty()) {
                    "בדקתי ${rep.artistCount} זמרים מהמכשיר, לא נמצא שיר חדש כרגע."
                } else {
                    val names = rep.newReleases.joinToString(", ") { "${it.first} (${it.second})" }
                    "נמצאו שירים חדשים: $names"
                }
            }
        }

        // 5. Fast local router (Silent SMS/Chat, time, date, status, torch, volume)
        LocalRouter.tryHandle(context, text)?.let { return it }

        // 6. Waze / Driving route & ETA ("תעשה לי וויז מ-X ל-Y" / "כמה זמן ברכב מ-X ל-Y")
        parseRouteQuery(text)?.let { (originStr, destStr, isWalking) ->
            return handleRouteQuery(context, originStr, destStr, isWalking)
        }

        // 7. Food & specific food search ("איפה יש המבורגר באזור" / "פיצה קרובה")
        parseFoodKeyword(low)?.let { keyword ->
            return handleFoodQuery(context, keyword)
        }

        // 8. Live buses & nearby stops ("מתי מגיע קו X" / "אוטובוסים קרובים")
        if (low.contains("אוטובוס") || low.contains("תחנה קרובה") || low.contains("מתי מגיע קו") || low.contains("איזה קו")) {
            return handleBusQuery(context, text)
        }

        return null
    }

    private fun launchOverlay(context: Context, action: PendingOverlayAction): String {
        if (!JarvisOverlayService.canDraw(context)) {
            JarvisOverlayService.openOverlayPermissionSettings(context)
            return "כדי לפתוח מפה על המסך בלי לצאת לאפליקציה אחרת, אשר עכשיו הרשאת תצוגה מעל אפליקציות."
        }
        when (action) {
            is PendingOverlayAction.RouteOverlay -> {
                JarvisOverlayService.showRoute(
                    context = context,
                    title = action.title,
                    summary = action.summary,
                    profile = action.profile,
                    originLat = action.originLat,
                    originLon = action.originLon,
                    destLat = action.destLat,
                    destLon = action.destLon,
                    polylineJson = action.polylineJson
                )
            }
            is PendingOverlayAction.FoodOverlay -> {
                JarvisOverlayService.showFood(
                    context = context,
                    title = action.title,
                    centerLat = action.centerLat,
                    centerLon = action.centerLon,
                    placesJson = action.placesJson
                )
            }
            is PendingOverlayAction.BusOverlay -> {
                JarvisOverlayService.showBus(
                    context = context,
                    title = action.title,
                    linesText = action.linesText
                )
            }
        }
        return "פותח מפה על המסך."
    }

    private fun parseRouteQuery(raw: String): Triple<String?, String, Boolean>? {
        val low = raw.lowercase(Locale.getDefault())
        val isRouteIntent = low.contains("וויז") || low.contains("וייז") || low.contains("waze") ||
            low.contains("מסלול") || low.contains("ניווט") || low.contains("כמה זמן זה") ||
            low.contains("כמה זמן נסיעה") || low.contains("כמה זמן הליכה") || low.contains("תנווט")
        if (!isRouteIntent) return null

        val isWalking = low.contains("הליכה") || low.contains("ברגל") || low.contains("ללכת")

        // Pattern: "מ X ל Y"
        val fromTo = Regex("""(?:מ|מ־|מ-|from)\s*([^,]+?)\s+(?:ל|ל־|ל-|אל|עד|to)\s+(.+)""").find(raw)
        if (fromTo != null) {
            val orig = cleanPlace(fromTo.groupValues[1])
            val dest = cleanPlace(fromTo.groupValues[2])
            if (orig.isNotBlank() && dest.isNotBlank()) {
                return Triple(orig, dest, isWalking)
            }
        }

        // Pattern: "ל Y" / "אל Y"
        val toOnly = Regex("""(?:וויז|וייז|ניווט|מסלול|תנווט|הליכה|נסיעה)(?:\s+לי|\s+אותי)?\s+(?:ל|ל־|ל-|אל|עד)\s*(.+)""").find(raw)
        if (toOnly != null) {
            val dest = cleanPlace(toOnly.groupValues[1])
            if (dest.isNotBlank()) {
                return Triple(null, dest, isWalking)
            }
        }
        return null
    }

    private fun cleanPlace(s: String): String {
        return s.replace(Regex("""[?!.,]"""), "")
            .replace(Regex("""\b(בבקשה|עכשיו|בלי|לפתוח|אפליקציה|ברכב|בהליכה|ברגל|מפה)\b"""), "")
            .trim()
    }

    private suspend fun handleRouteQuery(
        context: Context,
        originStr: String?,
        destStr: String,
        isWalking: Boolean
    ): String = withContext(Dispatchers.IO) {
        val originCoord = if (originStr.isNullOrBlank()) {
            val loc = DiagnosticsHelper.getBestLastLocation(context)
                ?: return@withContext "אין נעילת GPS כרגע כדי לחשב מוצא. תגיד לי מאיפה לאן או הפעל מיקום."
            Triple(loc.latitude, loc.longitude, "המיקום שלך")
        } else {
            geocode(originStr)
                ?: return@withContext "לא מצאתי את המיקום $originStr במפה."
        }

        val destCoord = geocode(destStr)
            ?: return@withContext "לא מצאתי את היעד $destStr במפה."

        val profile = if (isWalking) "foot" else "driving"
        val url = "https://router.project-osrm.org/route/v1/$profile/" +
            "${originCoord.second},${originCoord.first};${destCoord.second},${destCoord.first}" +
            "?overview=full&geometries=geojson"

        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "JarvisAndroid/2.5 (personal assistant)")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext "שגיאה בחישוב המסלול (${resp.code})."
                }
                val body = JSONObject(resp.body?.string().orEmpty())
                val routes = body.optJSONArray("routes")
                if (routes == null || routes.length() == 0) {
                    return@withContext "לא נמצא מסלול מ־${originCoord.third} ל־${destCoord.third}."
                }
                val r = routes.getJSONObject(0)
                val minutes = (r.optDouble("duration", 0.0) / 60.0).roundToInt().coerceAtLeast(1)
                val km = r.optDouble("distance", 0.0) / 1000.0
                val distText = if (km < 1.0) "${(km * 1000).roundToInt()} מטר" else String.format(Locale.US, "%.1f ק״מ", km)

                val coords = r.optJSONObject("geometry")?.optJSONArray("coordinates") ?: JSONArray()
                val latLonArr = JSONArray()
                val step = (coords.length() / 180).coerceAtLeast(1)
                var i = 0
                while (i < coords.length()) {
                    val c = coords.getJSONArray(i)
                    latLonArr.put(JSONArray().put(c.getDouble(1)).put(c.getDouble(0)))
                    i += step
                }

                val modeHe = if (isWalking) "הליכה" else "נסיעה"
                val title = "$modeHe: ${originCoord.third} ← ${destCoord.third}"
                val summary = "כ־$minutes דקות • $distText"

                pendingOverlay = PendingOverlayAction.RouteOverlay(
                    title = title,
                    summary = summary,
                    profile = profile,
                    originLat = originCoord.first,
                    originLon = originCoord.second,
                    destLat = destCoord.first,
                    destLon = destCoord.second,
                    polylineJson = latLonArr.toString()
                )
                pendingAtMs = System.currentTimeMillis()

                "$modeHe מ־${originCoord.third} ל־${destCoord.third} תיקח בערך $minutes דקות ($distText). רוצה שאפתח מפה על המסך?"
            }
        } catch (_: Throwable) {
            "לא הצלחתי לחשב את המסלול כרגע. בדוק חיבור אינטרנט."
        }
    }

    private fun parseFoodKeyword(low: String): String? {
        val specifics = mapOf(
            "המבורגר" to "בורגר",
            "המבוגר" to "בורגר",
            "בורגר" to "בורגר",
            "פיצה" to "פיצה",
            "שווארמה" to "שווארמה",
            "פלאפל" to "פלאפל",
            "סושי" to "סושי",
            "מאפייה" to "מאפי",
            "מאפיה" to "מאפי",
            "בית קפה" to "קפה",
            "קפה" to "קפה",
            "גלידה" to "גליד",
            "סופר" to "סופר",
            "מכולת" to "מכולת",
            "מסעדה" to "מסעדה",
            "מסעדות" to "מסעדה"
        )
        val foodAsk = low.contains("איפה יש") || low.contains("אוכל") || low.contains("קרוב") ||
            low.contains("באזור") || low.contains("בסביבה") || low.contains("רעב") || low.contains("לאכול")
        if (!foodAsk) return null

        for ((spoken, key) in specifics) {
            if (low.contains(spoken)) return key
        }
        return ""
    }

    private suspend fun handleFoodQuery(context: Context, keyword: String): String =
        withContext(Dispatchers.IO) {
            val loc = DiagnosticsHelper.getBestLastLocation(context)
                ?: return@withContext "אין נעילת GPS כרגע. הפעל מיקום במכשיר כדי שאמצא אוכל קרוב."

            val res = NearbyFoodClient.fetchNearbyFood(loc.latitude, loc.longitude)
            val all = res.getOrElse {
                return@withContext "לא הצלחתי לבדוק חנויות אוכל כרגע (${it.message ?: "שגיאה"})."
            }
            if (all.isEmpty()) {
                return@withContext "לא מצאתי חנויות אוכל ממופות ברדיוס רבע שעה הליכה מכאן."
            }

            val matched = if (keyword.isBlank()) {
                all
            } else {
                val m = all.filter {
                    it.name.lowercase(Locale.getDefault()).contains(keyword) ||
                        it.categoryHe.lowercase(Locale.getDefault()).contains(keyword) ||
                        it.cuisine.lowercase(Locale.getDefault()).contains(keyword)
                }
                if (m.isNotEmpty()) m else all
            }

            val isExact = keyword.isNotBlank() && matched !== all
            val top = matched.first()
            val arr = JSONArray()
            for (p in matched.take(40)) {
                arr.put(
                    JSONObject()
                        .put("name", p.name)
                        .put("emoji", p.emoji)
                        .put("cat", p.categoryHe)
                        .put("kosher", p.kosherStatus)
                        .put("addr", p.address)
                        .put("dist", p.distanceMeters)
                        .put("walk", p.walkMinutes)
                        .put("lat", p.lat)
                        .put("lon", p.lon)
                )
            }

            val title = if (isExact) "אוכל קרוב: $keyword (${matched.size})" else "אוכל קרוב עד 15 דק׳ (${matched.size})"
            pendingOverlay = PendingOverlayAction.FoodOverlay(
                title = title,
                centerLat = loc.latitude,
                centerLon = loc.longitude,
                placesJson = arr.toString()
            )
            pendingAtMs = System.currentTimeMillis()

            val prefix = if (keyword.isNotBlank() && !isExact) {
                "לא מצאתי בדיוק $keyword במפה בטווח 15 דקות הליכה, אבל יש ${matched.size} מקומות אוכל קרובים. "
            } else {
                "מצאתי ${matched.size} מקומות. "
            }
            "${prefix}הכי קרוב: ${top.name}, כ־${top.walkMinutes} דקות הליכה. כשרות: ${top.kosherStatus}. רוצה שאפתח מפה על המסך?"
        }

    private suspend fun handleBusQuery(context: Context, raw: String): String =
        withContext(Dispatchers.IO) {
            val loc = DiagnosticsHelper.getBestLastLocation(context)
                ?: return@withContext "אין נעילת GPS כרגע כדי לבדוק אוטובוסים קרובים."
            val stops = TransitClient.fetchNearbyStops(loc.latitude, loc.longitude)
            if (stops.isEmpty()) {
                return@withContext "לא מצאתי תחנות אוטובוס פעילות באזור כרגע."
            }

            val requestedLine = Regex("""\b(\d{1,3}[א-ת]?)\b""").find(raw)?.groupValues?.get(1)
            val sb = StringBuilder()
            var spokenMatch: String? = null

            for (st in stops.take(4)) {
                val arr = TransitClient.fetchLiveArrivals(st.code)
                sb.append("• ").append(st.name).append(" (").append(st.code).append(")\n")
                if (arr.isEmpty()) {
                    sb.append("  אין הגעות חיות כרגע\n")
                } else {
                    for (a in arr.take(5)) {
                        val etaText = if (a.etaMinutes <= 0) "עכשיו" else "עוד ${a.etaMinutes} דק׳"
                        sb.append("  קו ").append(a.line).append(": ").append(etaText).append("\n")
                        if (requestedLine != null && a.line == requestedLine && spokenMatch == null) {
                            spokenMatch = "קו $requestedLine מגיע לתחנת ${st.name} $etaText."
                        }
                    }
                }
            }

            pendingOverlay = PendingOverlayAction.BusOverlay(
                title = "תחנות ואוטובוסים קרובים",
                linesText = sb.toString().trim()
            )
            pendingAtMs = System.currentTimeMillis()

            val baseAns = spokenMatch ?: run {
                val first = stops.first()
                "התחנה הכי קרובה היא ${first.name} (${first.distMeters} מטר)."
            }
            "$baseAns רוצה שאפתח לוח תחנות על המסך?"
        }

    private fun geocode(query: String): Triple<Double, Double, String>? {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://nominatim.openstreetmap.org/search?format=json&limit=1&accept-language=he&countrycodes=il&q=$encoded"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "JarvisAndroid/2.5 (personal assistant)")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val arr = JSONArray(resp.body?.string().orEmpty())
                if (arr.length() == 0) return null
                val o = arr.getJSONObject(0)
                val lat = o.optDouble("lat")
                val lon = o.optDouble("lon")
                val shortName = o.optString("display_name").split(",").firstOrNull()?.trim().orEmpty().ifBlank { query }
                Triple(lat, lon, shortName)
            }
        } catch (_: Throwable) {
            null
        }
    }
}
