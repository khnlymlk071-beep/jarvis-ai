package com.aiassistant.device.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.os.IBinder
import android.os.PowerManager
import android.media.AudioManager as SysAudioManager
import android.media.ToneGenerator
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.aiassistant.device.MainActivity
import com.aiassistant.device.agent.GeminiAgentEngine
import com.aiassistant.device.agent.GeminiApiClient
import com.aiassistant.device.agent.GeminiLiveClient
import com.aiassistant.device.agent.ToolRegistry
import com.aiassistant.device.data.MemoryManager
import com.aiassistant.device.data.PreferencesManager
import com.aiassistant.device.voice.VoiceManager
import com.aiassistant.device.voice.VoiceProfileManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class JarvisBackgroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var voiceManager: VoiceManager

    override fun onCreate() {
        super.onCreate()
        createChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, buildNotification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, buildNotification())
        }
        // No permanent WakeLock: saves battery when screen is off
        voiceManager = VoiceManager(this)
        VoiceManager.ensureMicReady(this)
        try { stopService(Intent(this, JarvisOverlayService::class.java)) } catch (_: Throwable) {}
        startScreenOffLoop()
        startRedAlertMonitor()
        startUltronDeparturePredictor()
        startNewMusicMonitor()
    }

    @Volatile
    private var awakeUntilMs: Long = 0L
    @Volatile
    private var pendingWazeDestination: String = ""
    @Volatile
    private var pendingWazeExpiresMs: Long = 0L

    private fun isScreenExplainQuery(cmd: String): Boolean {
        val triggers = listOf(
            "תסתכל", "הסתכל", "תראה מה", "תגיד לי מה יש פה", "מה יש פה", "מה זה",
            "מה אני רואה", "מה קורה פה", "מה כתוב פה", "מה מופיע", "מה על המסך",
            "על מה אני מסתכל", "תסביר לי מה", "תסביר מה", "הסבר מסך", "בדוק מסך",
            "what is this", "whats on screen", "look at this"
        )
        if (cmd.contains("לאכול")) return false
        return triggers.any { cmd.contains(it) }
    }

    private fun extractTravelDestination(cmd: String): Pair<String, Boolean>? {
        val walkOnly = cmd.contains("הליכה") || cmd.contains("ברגל")
        val rx1 = Regex("(?:כמה זמן|כמה דקות|כמה רחוק|מה המרחק|כמה זמן נסיעה|כמה זמן הליכה|כמה זמן לוקח להגיע)(?:\\s+זה)?(?:\\s+מפה|\\s+מכאן)?\\s+(?:ל|אל|עד\\s+ל?)?(.+)")
        rx1.find(cmd)?.let { m ->
            val d = m.groupValues[1].trim().removePrefix("ל").trim()
            if (d.length >= 2) return d to walkOnly
        }
        val rx2 = Regex("(?:מפה|מכאן)\\s+(?:ל|אל)(.+?)\\s+(?:כמה זמן|כמה דקות|כמה רחוק)")
        rx2.find(cmd)?.let { m ->
            val d = m.groupValues[1].trim()
            if (d.length >= 2) return d to walkOnly
        }
        return null
    }

    private fun extractNewSongArtistQuery(cmd: String): Pair<Boolean, String> {
        val rxArtist = Regex("(?:האם |תבדוק אם |בדוק אם |בדוק לי אם )?(.+?)\\s+(?:הוציא|הוציאה|שחרר|שחררה)\\s+(?:שיר|אלבום|סינגל|קליפ)(?:\\s+חדש)?")
        rxArtist.find(cmd)?.let { m ->
            val artist = m.groupValues[1].trim()
            if (artist.length in 2..40) return true to artist
        }
        val triggers = listOf("שירים חדשים", "שיר חדש", "מה חדש ביוטיוב", "עדכוני שירים", "זמרים הוציאו")
        if (triggers.any { cmd.contains(it) }) return true to ""
        return false to ""
    }

    private fun startNewMusicMonitor() {
        serviceScope.launch(Dispatchers.IO) {
            delay(30_000L)
            while (isActive) {
                try {
                    com.aiassistant.device.tools.MusicYouTubeBridge(this@JarvisBackgroundService).syncAndCheck(forceCheck = false)
                } catch (_: Throwable) {}
                delay(6 * 3600_000L)
            }
        }
    }

    private fun isNearbyFoodQuery(cmd: String): Boolean {
        val foodTriggers = listOf(
            "מה יש פה לאכול", "מה יש לאכול", "איפה יש לאכול", "איפה אוכלים",
            "אוכל פה", "אוכל בסביבה", "אוכל לידי", "מסעדות פה", "מסעדות בסביבה",
            "יש פה אוכל", "מה יש באזור לאכול", "איפה אפשר לאכול", "בא לי לאכול"
        )
        return foodTriggers.any { cmd.contains(it) }
    }

    private fun getCurrentBestLocation(): android.location.Location? {
        return try {
            val hasLoc = androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
                androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!hasLoc) return null
            val lm = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
            val gps = try { lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER) } catch (_: Throwable) { null }
            val net = try { lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER) } catch (_: Throwable) { null }
            val pas = try { lm.getLastKnownLocation(android.location.LocationManager.PASSIVE_PROVIDER) } catch (_: Throwable) { null }
            listOfNotNull(gps, net, pas).maxByOrNull { it.time }
        } catch (_: Throwable) { null }
    }

    private suspend fun checkTravelTimeOnly(destQuery: String, walkOnly: Boolean): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val loc = getCurrentBestLocation() ?: return@withContext "אין לי כרגע קליטת מיקום כדי לחשב זמן נסיעה, אדוני."
        val client = okhttp3.OkHttpClient.Builder()
            .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        try {
            val encDest = java.net.URLEncoder.encode(destQuery, "UTF-8")
            val geoUrl = "https://nominatim.openstreetmap.org/search?q=$encDest&format=json&limit=1&countrycodes=il&accept-language=he"
            val geoBody = client.newCall(okhttp3.Request.Builder().url(geoUrl).header("User-Agent", "JarvisAI/1.0").build()).execute().use { r ->
                if (r.isSuccessful) r.body?.string().orEmpty() else ""
            }
            val arr = org.json.JSONArray(geoBody)
            if (arr.length() == 0) return@withContext "לא מצאתי את היעד $destQuery, אדוני."
            val first = arr.getJSONObject(0)
            val dLat = first.optString("lat").toDoubleOrNull() ?: return@withContext "לא מצאתי קואורדינטות ל$destQuery."
            val dLon = first.optString("lon").toDoubleOrNull() ?: return@withContext "לא מצאתי קואורדינטות ל$destQuery."
            val cleanName = first.optString("display_name", destQuery).split(",").take(2).joinToString(", ").ifBlank { destQuery }

            val driveUrl = "https://router.project-osrm.org/route/v1/driving/${loc.longitude},${loc.latitude};$dLon,$dLat?overview=false"
            val driveBody = client.newCall(okhttp3.Request.Builder().url(driveUrl).build()).execute().use { r ->
                if (r.isSuccessful) r.body?.string().orEmpty() else ""
            }
            val routes = org.json.JSONObject(driveBody).optJSONArray("routes")
            if (routes == null || routes.length() == 0) return@withContext "לא הצלחתי לחשב מסלול ל$destQuery."
            val route0 = routes.getJSONObject(0)
            val distMeters = route0.optDouble("distance", 0.0)
            val driveSec = route0.optDouble("duration", 0.0)
            val driveMin = kotlin.math.ceil(driveSec / 60.0).toInt().coerceAtLeast(1)
            val km = distMeters / 1000.0
            val kmStr = String.format(java.util.Locale.US, "%.1f", km)

            // Walking time (~4.8 km/h -> 12.5 min/km, or OSRM foot if short)
            var walkMin = kotlin.math.ceil(km * 12.5).toInt().coerceAtLeast(1)
            if (km <= 8.0) {
                try {
                    val footUrl = "https://router.project-osrm.org/route/v1/foot/${loc.longitude},${loc.latitude};$dLon,$dLat?overview=false"
                    val footBody = client.newCall(okhttp3.Request.Builder().url(footUrl).build()).execute().use { r ->
                        if (r.isSuccessful) r.body?.string().orEmpty() else ""
                    }
                    val fRoutes = org.json.JSONObject(footBody).optJSONArray("routes")
                    if (fRoutes != null && fRoutes.length() > 0) {
                        val fSec = fRoutes.getJSONObject(0).optDouble("duration", 0.0)
                        if (fSec > 0) walkMin = kotlin.math.ceil(fSec / 60.0).toInt().coerceAtLeast(1)
                    }
                } catch (_: Throwable) {}
            }

            pendingWazeDestination = destQuery
            pendingWazeExpiresMs = System.currentTimeMillis() + 22_000L
            awakeUntilMs = System.currentTimeMillis() + 22_000L

            if (walkOnly) {
                "ל$cleanName המרחק הוא $kmStr קילומטר, כ-$walkMin דקות הליכה (וברכב כ-$driveMin דקות). רוצה שאפתח ניווט?"
            } else {
                "ל$cleanName המרחק הוא $kmStr קילומטר: ברכב כ-$driveMin דקות, וברגל כ-$walkMin דקות. רוצה שאפתח את וויז?"
            }
        } catch (_: Throwable) {
            "היתה תקלה בבדיקת המסלול ל$destQuery, אדוני."
        }
    }

    private suspend fun checkNearbyFoodVoice(): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val loc = getCurrentBestLocation() ?: return@withContext "אין לי כרגע קליטת מיקום כדי לבדוק אוכל בסביבה, אדוני."
        val client = okhttp3.OkHttpClient.Builder()
            .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        data class Spot(val name: String, val dist: Int, val cat: String)
        val spots = mutableListOf<Spot>()
        try {
            val query = "[out:json][timeout:8];(node['amenity'~'restaurant|fast_food|cafe|bakery'](around:1500,${loc.latitude},${loc.longitude});way['amenity'~'restaurant|fast_food|cafe|bakery'](around:1500,${loc.latitude},${loc.longitude}););out center 35;"
            val enc = java.net.URLEncoder.encode(query, "UTF-8")
            val endpoints = listOf(
                "https://overpass-api.de/api/interpreter?data=$enc",
                "https://overpass.kumi.systems/api/interpreter?data=$enc"
            )
            var body = ""
            for (ep in endpoints) {
                body = try {
                    client.newCall(okhttp3.Request.Builder().url(ep).header("User-Agent", "JarvisAI/1.0").build()).execute().use { r ->
                        if (r.isSuccessful) r.body?.string().orEmpty() else ""
                    }
                } catch (_: Throwable) { "" }
                if (body.trim().startsWith("{")) break
            }
            if (body.trim().startsWith("{")) {
                val elements = org.json.JSONObject(body).optJSONArray("elements")
                if (elements != null) {
                    for (i in 0 until elements.length()) {
                        val el = elements.getJSONObject(i)
                        val tags = el.optJSONObject("tags") ?: continue
                        val name = tags.optString("name:he", "").ifBlank { tags.optString("name", "") }.trim()
                        if (name.isBlank()) continue
                        val pLat = el.optDouble("lat", Double.NaN).let { if (it.isNaN()) el.optJSONObject("center")?.optDouble("lat", Double.NaN) ?: Double.NaN else it }
                        val pLon = el.optDouble("lon", Double.NaN).let { if (it.isNaN()) el.optJSONObject("center")?.optDouble("lon", Double.NaN) ?: Double.NaN else it }
                        if (pLat.isNaN() || pLon.isNaN()) continue
                        val res = FloatArray(1)
                        android.location.Location.distanceBetween(loc.latitude, loc.longitude, pLat, pLon, res)
                        val dist = res[0].toInt()
                        val comb = (name + " " + tags.optString("cuisine", "") + " " + tags.optString("amenity", "")).lowercase()
                        val cat = when {
                            comb.contains("meat") || comb.contains("burger") || comb.contains("shawarma") || comb.contains("grill") || comb.contains("steak") || comb.contains("בשרי") || comb.contains("שווארמה") || comb.contains("בורגר") || comb.contains("פלאפל") || comb.contains("בגט") || comb.contains("באגט") || comb.contains("שניצל") -> "בשרי ובגטים"
                            comb.contains("dairy") || comb.contains("pizza") || comb.contains("cafe") || comb.contains("coffee") || comb.contains("bakery") || comb.contains("ice_cream") || comb.contains("חלבי") || comb.contains("פיצה") || comb.contains("קפה") || comb.contains("מאפייה") || comb.contains("טוסט") -> "חלבי"
                            else -> "מסעדות"
                        }
                        spots.add(Spot(name, dist, cat))
                    }
                }
            }
        } catch (_: Throwable) {}

        if (spots.isEmpty()) {
            return@withContext "לא מצאתי מקומות אוכל ממופים ברדיוס קילומטר וחצי, אדוני."
        }
        val sorted = spots.distinctBy { it.name }.sortedBy { it.dist }
        val meat = sorted.filter { it.cat == "בשרי ובגטים" }.take(2)
        val dairy = sorted.filter { it.cat == "חלבי" }.take(2)
        val other = sorted.filter { it.cat == "מסעדות" }.take(2)
        val parts = mutableListOf<String>()
        if (meat.isNotEmpty()) parts.add("בבשרי ובגטים יש את " + meat.joinToString(" ו-") { "${it.name} (${it.dist} מטר)" })
        if (dairy.isNotEmpty()) parts.add("בחלבי יש את " + dairy.joinToString(" ו-") { "${it.name} (${it.dist} מטר)" })
        if (other.isNotEmpty()) parts.add("ובמסעדות יש את " + other.joinToString(" ו-") { "${it.name} (${it.dist} מטר)" })
        "בסביבה שלך, אדוני: " + parts.joinToString("; ") + "."
    }

    private fun normalizeHebrewSpeech(raw: String): String {
        return raw.trim()
            .replace("'", "")
            .replace("׳", "")
            .replace("״", "")
            .replace(",", " ")
            .replace(".", " ")
            .replace("?", " ")
            .replace("!", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun stripWakePrefix(norm: String): Pair<Boolean, String> {
        val prefixes = listOf(
            "היי בוט", "הי בוט", "היי גרוויס", "הי גרוויס", "היי גארוויס", "הי גארוויס",
            "היי גרויס", "היי גארויס", "hey bot", "hey jarvis", "jarvis",
            "גרוויס", "גארוויס", "גרויס", "בוט"
        )
        val lower = norm.lowercase()
        for (p in prefixes) {
            if (lower == p) return true to ""
            if (lower.startsWith("$p ")) {
                return true to norm.substring(p.length).trim()
            }
        }
        return false to norm
    }

    private fun tryExecuteInstantCommand(rawSpoken: String): String? {
        val norm = normalizeHebrewSpeech(rawSpoken)
        if (norm.isBlank()) return null
        val (hasWake, cmdRaw) = stripWakePrefix(norm)
        if (hasWake && cmdRaw.isBlank()) {
            awakeUntilMs = System.currentTimeMillis() + 12_000L
            return voiceManager.randomWakeAck(PreferencesManager(this).assistantName)
        }
        val cmd = cmdRaw.lowercase()
        val appAliases = linkedMapOf(
            "יוטיוב" to ("YouTube" to "יוטיוב"),
            "youtube" to ("YouTube" to "יוטיוב"),
            "וואטסאפ" to ("WhatsApp" to "וואטסאפ"),
            "ווטסאפ" to ("WhatsApp" to "וואטסאפ"),
            "whatsapp" to ("WhatsApp" to "וואטסאפ"),
            "וויז" to ("Waze" to "וויז"),
            "וייז" to ("Waze" to "וויז"),
            "waze" to ("Waze" to "וויז"),
            "מפות" to ("Maps" to "מפות"),
            "טלפון" to ("Phone" to "טלפון"),
            "חייגן" to ("Phone" to "טלפון"),
            "הגדרות" to ("Settings" to "הגדרות"),
            "מצלמה" to ("Camera" to "מצלמה"),
            "כרום" to ("Chrome" to "כרום"),
            "דפדפן" to ("Chrome" to "דפדפן"),
            "גוגל" to ("Google" to "גוגל"),
            "טלגרם" to ("Telegram" to "טלגרם"),
            "ספוטיפיי" to ("Spotify" to "ספוטיפיי"),
            "ג'ימייל" to ("Gmail" to "ג'ימייל"),
            "גמייל" to ("Gmail" to "ג'ימייל"),
            "מייל" to ("Gmail" to "מייל")
        )
        val openPrefixes = listOf("פתח לי את ", "תפתח לי את ", "פתח את ", "תפתח את ", "פתח לי ", "תפתח לי ", "פתח ", "תפתח ", "לפתוח ", "הפעל ", "תפעיל ", "open ")
        for (op in openPrefixes) {
            if (cmd.startsWith(op)) {
                val targetRaw = cmd.removePrefix(op).removePrefix("את ").trim()
                if (targetRaw.isNotBlank()) {
                    val match = appAliases.entries.firstOrNull { targetRaw.contains(it.key) }
                    val pkgTarget = match?.value?.first ?: targetRaw
                    val spokenTarget = match?.value?.second ?: targetRaw
                    val res = com.aiassistant.device.tools.AppLauncherTool(this).launchApp(pkgTarget)
                    return if (res.has("error")) {
                        "לא מצאתי את $spokenTarget, אדוני."
                    } else {
                        "פתחתי את $spokenTarget, אדוני."
                    }
                }
            }
        }
        if (cmd == "מה השעה" || cmd == "שעה" || cmd == "תגיד לי מה השעה") {
            val cal = java.util.Calendar.getInstance()
            val hh = cal.get(java.util.Calendar.HOUR_OF_DAY)
            val mm = cal.get(java.util.Calendar.MINUTE).toString().padStart(2, '0')
            return "השעה עכשיו היא $hh:$mm, אדוני."
        }
        if (cmd.contains("הפעל מוזיקה") || cmd.contains("תנגן מוזיקה") || cmd.contains("שים מוזיקה") || cmd == "מוזיקה") {
            com.aiassistant.device.tools.InternalMusicPlayer.playShuffle(this)
            return "מפעיל מוזיקה, אדוני."
        }
        if (cmd.contains("עצור מוזיקה") || cmd.contains("כבה מוזיקה") || cmd.contains("תפסיק מוזיקה") || cmd.contains("כבה שירים")) {
            com.aiassistant.device.tools.InternalMusicPlayer.stop(this)
            return "כיביתי את המוזיקה, אדוני."
        }
        if (cmd.contains("כבה רמקול") || cmd.contains("בטל רמקול") || cmd.contains("חזור לאוזנייה") || cmd.contains("דבר מהאוזנייה")) {
            PreferencesManager(this).forceExternalSpeaker = false
            return "חזרתי לשמע רגיל, אדוני."
        }
        if (cmd.contains("דבר מהרמקול") || cmd.contains("הפעל רמקול חיצוני")) {
            PreferencesManager(this).forceExternalSpeaker = true
            return "עברתי לרמקול החיצוני, אדוני."
        }
        if (pendingWazeDestination.isNotBlank() && System.currentTimeMillis() < pendingWazeExpiresMs &&
            (cmd == "כן" || cmd == "בטח" || cmd == "פתח" || cmd == "תפתח" || cmd.contains("פתח וויז") || cmd.contains("פתח את וויז") || cmd == "סע")
        ) {
            val dest = pendingWazeDestination
            pendingWazeDestination = ""
            pendingWazeExpiresMs = 0L
            try {
                val enc = java.net.URLEncoder.encode(dest, "UTF-8")
                val wazeIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://waze.com/ul?q=$enc&navigate=yes")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val acc = AssistantAccessibilityService.instance
                if (acc != null) acc.startActivity(wazeIntent) else startActivity(wazeIntent)
            } catch (_: Throwable) {}
            return "פותח את וויז ל$dest, אדוני."
        }
        if (isScreenExplainQuery(cmd)) {
            AssistantAccessibilityService.instance?.triggerBackgroundScreenExplain(cmdRaw)
            return ""
        }
        return null
    }

    private fun startScreenOffLoop() {
        val prefs = PreferencesManager(this)
        val memoryManager = MemoryManager(this)
        val apiClient = GeminiApiClient()
        val registry = ToolRegistry(this, prefs, apiClient, memoryManager)
        val engine = GeminiAgentEngine(apiClient, registry, memoryManager, prefs)
        val voiceProfile = VoiceProfileManager(this, prefs)

        serviceScope.launch {
            while (isActive) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                val bm = getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
                val bgEnabled = prefs.runWhenScreenOff
                val shouldListenNow = bgEnabled && (pm.isInteractive || bm.isCharging || VoiceManager.isBluetoothHeadsetConnected(this@JarvisBackgroundService))
                if (!shouldListenNow || isForegroundMicBusy || VoiceManager.isSpeaking) {
                    if (isForegroundMicBusy || !shouldListenNow) VoiceProfileManager.forceReleaseSharedRecorder()
                    if (!bgEnabled) {
                        stopSelf()
                        break
                    }
                    delay(if (!shouldListenNow) 1200 else 180)
                    continue
                }
                val hasSr = kotlinx.coroutines.withContext(Dispatchers.Main) {
                    SpeechRecognizer.isRecognitionAvailable(this@JarvisBackgroundService)
                }
                if (hasSr) {
                    VoiceProfileManager.forceReleaseSharedRecorder()
                    if (System.currentTimeMillis() >= awakeUntilMs) {
                        val amCheck = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                        if (amCheck.isMusicActive && !VoiceManager.isBluetoothHeadsetConnected(this@JarvisBackgroundService)) {
                            delay(900)
                            continue
                        }
                        val heardSpeech = waitForSpeechOnset()
                        if (!heardSpeech || !isActive || isForegroundMicBusy || VoiceManager.isSpeaking) {
                            delay(350)
                            continue
                        }
                    }
                    val spoken = listenOnceViaSpeechRecognizer().trim()
                    if (spoken.isBlank() || isForegroundMicBusy || VoiceManager.isSpeaking) {
                        delay(1400)
                        continue
                    }
                    val instantReply = tryExecuteInstantCommand(spoken)
                    if (instantReply != null) {
                        if (instantReply.isNotBlank()) {
                            val done = CompletableDeferred<Unit>()
                            voiceManager.speak(instantReply, instantLocal = true) { done.complete(Unit) }
                            kotlinx.coroutines.withTimeoutOrNull(8_000L) { done.await() }
                        }
                        delay(80)
                        continue
                    }
                    val norm = normalizeHebrewSpeech(spoken)
                    val (hasWake, cmdText) = stripWakePrefix(norm)
                    val cmdLower = cmdText.lowercase()
                    val travelMatch = extractTravelDestination(cmdLower)
                    if (travelMatch != null) {
                        val reply = checkTravelTimeOnly(travelMatch.first, travelMatch.second)
                        val done = CompletableDeferred<Unit>()
                        voiceManager.speak(reply, instantLocal = true) { done.complete(Unit) }
                        kotlinx.coroutines.withTimeoutOrNull(14_000L) { done.await() }
                        delay(80)
                        continue
                    }
                    val (isSongCheck, songArtist) = extractNewSongArtistQuery(cmdLower)
                    if (isSongCheck) {
                        val reply = kotlinx.coroutines.withContext(Dispatchers.IO) {
                            com.aiassistant.device.tools.MusicYouTubeBridge(this@JarvisBackgroundService).checkArtistOrAllVoice(songArtist)
                        }
                        val done = CompletableDeferred<Unit>()
                        voiceManager.speak(reply) { done.complete(Unit) }
                        kotlinx.coroutines.withTimeoutOrNull(18_000L) { done.await() }
                        delay(80)
                        continue
                    }
                    if (isNearbyFoodQuery(cmdLower)) {
                        val reply = checkNearbyFoodVoice()
                        val done = CompletableDeferred<Unit>()
                        voiceManager.speak(reply, instantLocal = true) { done.complete(Unit) }
                        kotlinx.coroutines.withTimeoutOrNull(16_000L) { done.await() }
                        delay(80)
                        continue
                    }
                    val isAwake = hasWake || System.currentTimeMillis() < awakeUntilMs
                    if (isAwake && cmdText.isNotBlank() && prefs.apiKey.isNotBlank()) {
                        awakeUntilMs = 0L
                        val bgModel = prefs.modelName.ifBlank { "gemini-2.5-flash-lite" }
                        val res = engine.runTurn(
                            userMessage = cmdText,
                            apiKey = prefs.apiKey,
                            model = bgModel,
                            systemPrompt = "אתה ג'ארוויס (גרוויס), העוזר הקולי המהיר. בצע מיד את בקשת המשתמש וענה בעברית קצרה וטבעית (משפט אחד).",
                            requireConfirmationForSensitive = false,
                            maxSteps = 4,
                            onToolLog = { _, _, _, _ -> },
                            onConfirmSensitiveTool = { true }
                        )
                        res.onSuccess { reply ->
                            val clean = reply.trim()
                            if (clean.isNotBlank() && !clean.contains("[SILENT]")) {
                                val done = CompletableDeferred<Unit>()
                                voiceManager.speak(clean, instantLocal = true) { done.complete(Unit) }
                                kotlinx.coroutines.withTimeoutOrNull(12_000L) { done.await() }
                            }
                        }.onFailure {
                            val done = CompletableDeferred<Unit>()
                            voiceManager.speak("יש תקלה בחיבור, אדוני.", instantLocal = true) { done.complete(Unit) }
                            kotlinx.coroutines.withTimeoutOrNull(6_000L) { done.await() }
                        }
                    }
                    if (!hasWake && System.currentTimeMillis() >= awakeUntilMs) {
                        delay(2500)
                    } else {
                        delay(150)
                    }
                } else {
                    val samples = try {
                        voiceProfile.recordUtteranceWithVad(
                            maxDurationMs = 20000,
                            silenceTimeoutMs = 450,
                            shouldStop = { !isActive || isForegroundMicBusy || VoiceManager.isSpeaking }
                        )
                    } catch (_: Throwable) { null }
                    if (samples == null || isForegroundMicBusy || VoiceManager.isSpeaking || prefs.apiKey.isBlank()) {
                        delay(180)
                        continue
                    }
                    val wavB64 = Base64.encodeToString(voiceProfile.pcmToWavBytes(samples), Base64.NO_WRAP)
                    val bgModel = prefs.modelName.ifBlank { "gemini-2.5-flash-lite" }
                    val res = engine.runAudioTurn(
                        wavBase64 = wavB64,
                        apiKey = prefs.apiKey,
                        model = bgModel,
                        systemPrompt = "אתה סוכן הקשבה חיצונית של ג'ארוויס. אם המשתמש אומר 'היי בוט' או 'היי גרוויס' ענה 'כן אדוני?'. אם הוא אומר פקודה (כגון פתח יוטיוב), בצע מיד וענה בקצרה בעברית. אם זה רעש רקע החזר [SILENT].",
                        requireConfirmationForSensitive = false,
                        maxSteps = 4,
                        onToolLog = { _, _, _, _ -> },
                        onConfirmSensitiveTool = { true }
                    )
                    res.onSuccess { reply ->
                        val clean = reply.trim()
                        if (clean.isNotBlank() && !clean.contains("[SILENT]")) {
                            val done = CompletableDeferred<Unit>()
                            voiceManager.speak(clean, instantLocal = true) { done.complete(Unit) }
                            kotlinx.coroutines.withTimeoutOrNull(10_000L) { done.await() }
                        }
                    }
                    delay(150)
                }
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun waitForSpeechOnset(): Boolean = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val sr = 16000
        val minBuf = android.media.AudioRecord.getMinBufferSize(
            sr,
            android.media.AudioFormat.CHANNEL_IN_MONO,
            android.media.AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            delay(400)
            return@withContext false
        }
        var rec: android.media.AudioRecord? = null
        try {
            rec = android.media.AudioRecord(
                android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sr,
                android.media.AudioFormat.CHANNEL_IN_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, sr / 2)
            )
            if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) {
                delay(500)
                return@withContext false
            }
            rec.startRecording()
            val frame = ShortArray(320)
            var loudStreak = 0
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val bm = getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
            while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                val shouldListen = pm.isInteractive || bm.isCharging || VoiceManager.isBluetoothHeadsetConnected(this@JarvisBackgroundService)
                if (!shouldListen || isForegroundMicBusy || VoiceManager.isSpeaking || System.currentTimeMillis() < awakeUntilMs) {
                    return@withContext System.currentTimeMillis() < awakeUntilMs
                }
                val n = rec.read(frame, 0, frame.size)
                if (n > 0) {
                    var sum = 0.0
                    for (i in 0 until n) {
                        val v = frame[i].toDouble()
                        sum += v * v
                    }
                    val rms = kotlin.math.sqrt(sum / n)
                    if (rms > 950.0) {
                        loudStreak++
                        if (loudStreak >= 4) return@withContext true
                    } else {
                        loudStreak = 0
                    }
                } else {
                    delay(40)
                }
            }
            false
        } catch (_: Throwable) {
            delay(500)
            false
        } finally {
            try { rec?.stop() } catch (_: Throwable) {}
            try { rec?.release() } catch (_: Throwable) {}
        }
    }

    private suspend fun listenOnceViaSpeechRecognizer(): String {
        val deferred = CompletableDeferred<String>()
        kotlinx.coroutines.withContext(Dispatchers.Main) {
            try {
                if (!SpeechRecognizer.isRecognitionAvailable(this@JarvisBackgroundService)) {
                    deferred.complete("")
                    return@withContext
                }
                val sr = SpeechRecognizer.createSpeechRecognizer(this@JarvisBackgroundService)
                var lastPartial = ""
                var done = false
                var silenceJob: kotlinx.coroutines.Job? = null
                fun finish(txt: String) {
                    if (done) return
                    done = true
                    silenceJob?.cancel()
                    try { sr.destroy() } catch (_: Throwable) {}
                    deferred.complete(txt)
                }
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 350L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 220L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 550L)
                }
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        if (lastPartial.isNotBlank()) {
                            finish(lastPartial)
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                        if (partial.isNotEmpty()) {
                            lastPartial = partial
                            silenceJob?.cancel()
                            silenceJob = serviceScope.launch {
                                delay(520)
                                kotlinx.coroutines.withContext(Dispatchers.Main) { finish(lastPartial) }
                            }
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                        finish(spoken.ifBlank { lastPartial })
                    }
                    override fun onError(error: Int) {
                        finish(lastPartial)
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                sr.startListening(intent)
            } catch (_: Throwable) {
                if (!deferred.isCompleted) deferred.complete("")
            }
        }
        return kotlinx.coroutines.withTimeoutOrNull(12_000L) { deferred.await() } ?: ""
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "J.A.R.V.I.S. Always-On Service",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }


    private fun startUltronDeparturePredictor() {
        serviceScope.launch(Dispatchers.IO) {
            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val alertedKeys = HashSet<String>()
            delay(20_000L)
            while (isActive) {
                try {
                    val hasCal = androidx.core.content.ContextCompat.checkSelfPermission(
                        this@JarvisBackgroundService,
                        android.Manifest.permission.READ_CALENDAR
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    val hasLoc = androidx.core.content.ContextCompat.checkSelfPermission(
                        this@JarvisBackgroundService,
                        android.Manifest.permission.ACCESS_FINE_LOCATION
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
                        androidx.core.content.ContextCompat.checkSelfPermission(
                            this@JarvisBackgroundService,
                            android.Manifest.permission.ACCESS_COARSE_LOCATION
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

                    if (hasCal && hasLoc) {
                        val lm = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
                        val loc = try {
                            lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                                ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
                        } catch (_: SecurityException) { null }

                        if (loc != null) {
                            val now = System.currentTimeMillis()
                            val startWin = now + 10 * 60_000L
                            val endWin = now + 120 * 60_000L
                            val builder = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon()
                            android.content.ContentUris.appendId(builder, startWin)
                            android.content.ContentUris.appendId(builder, endWin)
                            val proj = arrayOf(
                                android.provider.CalendarContract.Instances.EVENT_ID,
                                android.provider.CalendarContract.Instances.TITLE,
                                android.provider.CalendarContract.Instances.EVENT_LOCATION,
                                android.provider.CalendarContract.Instances.BEGIN
                            )
                            contentResolver.query(
                                builder.build(),
                                proj,
                                null,
                                null,
                                android.provider.CalendarContract.Instances.BEGIN + " ASC"
                            )?.use { cur ->
                                while (cur.moveToNext()) {
                                    val evId = cur.getLong(0)
                                    val title = cur.getString(1).orEmpty().trim()
                                    val evLoc = cur.getString(2).orEmpty().trim()
                                    val beginMs = cur.getLong(3)
                                    val key = "${evId}_${beginMs}"
                                    if (evLoc.isNotBlank() && !alertedKeys.contains(key)) {
                                        val encLoc = java.net.URLEncoder.encode(evLoc, "UTF-8")
                                        val geoReq = okhttp3.Request.Builder()
                                            .url("https://nominatim.openstreetmap.org/search?format=json&limit=1&accept-language=he&q=$encLoc")
                                            .header("User-Agent", "JarvisAI/1.0")
                                            .build()
                                        val geoBody = client.newCall(geoReq).execute().use { r ->
                                            if (r.isSuccessful) r.body?.string().orEmpty() else ""
                                        }
                                        val geoArr = try { org.json.JSONArray(geoBody) } catch (_: Throwable) { org.json.JSONArray() }
                                        if (geoArr.length() > 0) {
                                            val first = geoArr.getJSONObject(0)
                                            val dLat = first.optString("lat").toDoubleOrNull()
                                            val dLon = first.optString("lon").toDoubleOrNull()
                                            if (dLat != null && dLon != null) {
                                                val osrmUrl = "https://router.project-osrm.org/route/v1/driving/${loc.longitude},${loc.latitude};$dLon,$dLat?overview=false"
                                                val osrmReq = okhttp3.Request.Builder().url(osrmUrl).build()
                                                val osrmBody = client.newCall(osrmReq).execute().use { r ->
                                                    if (r.isSuccessful) r.body?.string().orEmpty() else ""
                                                }
                                                val routes = try { org.json.JSONObject(osrmBody).optJSONArray("routes") } catch (_: Throwable) { null }
                                                if (routes != null && routes.length() > 0) {
                                                    val durSec = routes.getJSONObject(0).optDouble("duration", 0.0)
                                                    val driveMin = (durSec / 60.0).toInt().coerceAtLeast(3)
                                                    val minsUntil = ((beginMs - now) / 60_000L).toInt()
                                                    if (minsUntil <= driveMin + 8) {
                                                        alertedKeys.add(key)
                                                        val msg = "אולטרון: יש לך $title בעוד $minsUntil דקות ב-$evLoc. זמן הנסיעה כעת כ-$driveMin דקות, מומלץ לצאת עכשיו."
                                                        voiceManager.speak(msg, instantLocal = true)
                                                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                                                        val chId = "jarvis_ultron"
                                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                                            nm.createNotificationChannel(
                                                                android.app.NotificationChannel(
                                                                    chId,
                                                                    "אולטרון - התראות יציאה",
                                                                    android.app.NotificationManager.IMPORTANCE_HIGH
                                                                )
                                                            )
                                                        }
                                                        val n = NotificationCompat.Builder(this@JarvisBackgroundService, chId)
                                                            .setSmallIcon(android.R.drawable.ic_dialog_map)
                                                            .setContentTitle("אולטרון • זמן לצאת ל-$title")
                                                            .setContentText(msg)
                                                            .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                                                            .setAutoCancel(true)
                                                            .build()
                                                        nm.notify((evId % 10000).toInt() + 5500, n)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {}
                delay(4 * 60_000L)
            }
        }
    }

    private fun startRedAlertMonitor() {
        serviceScope.launch(Dispatchers.IO) {
            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            var cachedCity = "בני ברק"
            var lastCityCheck = 0L
            val seenAlerts = HashSet<String>()
            while (isActive) {
                try {
                    val now = System.currentTimeMillis()
                    if (now - lastCityCheck > 20 * 60 * 1000L) {
                        lastCityCheck = now
                        val locTool = com.aiassistant.device.tools.LocationTool(this@JarvisBackgroundService)
                        val locJson = locTool.getCurrentLocation()
                        val lat = locJson.optDouble("latitude", Double.NaN)
                        val lon = locJson.optDouble("longitude", Double.NaN)
                        if (!lat.isNaN() && !lon.isNaN()) {
                            val revUrl = "https://nominatim.openstreetmap.org/reverse?lat=$lat&lon=$lon&format=json&accept-language=he"
                            val revReq = okhttp3.Request.Builder().url(revUrl).header("User-Agent", "JarvisAI/1.0").build()
                            client.newCall(revReq).execute().use { r ->
                                if (r.isSuccessful) {
                                    val addr = org.json.JSONObject(r.body?.string().orEmpty()).optJSONObject("address")
                                    val c = addr?.optString("city")?.ifBlank { addr.optString("town") }?.ifBlank { addr.optString("village") }.orEmpty()
                                    if (c.isNotBlank()) cachedCity = c
                                }
                            }
                        }
                    }

                    val orefReq = okhttp3.Request.Builder()
                        .url("https://www.oref.org.il/WarningMessages/alert/alerts.json")
                        .header("Referer", "https://www.oref.org.il/")
                        .header("X-Requested-With", "XMLHttpRequest")
                        .header("User-Agent", "Mozilla/5.0")
                        .build()
                    val orefRaw = try {
                        client.newCall(orefReq).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                    } catch (_: Throwable) { "" }
                    val clean = orefRaw.replace("﻿", "").trim()
                    if (clean.startsWith("{")) {
                        val obj = org.json.JSONObject(clean)
                        val id = obj.optString("id", "")
                        val cat = obj.optString("cat", "")
                        val title = obj.optString("title", "")
                        val dataArr = obj.optJSONArray("data")
                        val areas = mutableListOf<String>()
                        if (dataArr != null) {
                            for (i in 0 until dataArr.length()) areas.add(dataArr.optString(i))
                        }
                        val matchesCity = areas.any { it.contains(cachedCity) || cachedCity.contains(it) || it.contains("כל הארץ") }
                        if (matchesCity && id.isNotBlank() && !seenAlerts.contains(id)) {
                            seenAlerts.add(id)
                            if (seenAlerts.size > 40) seenAlerts.clear()
                            val spokenMsg = when (cat) {
                                "14" -> "התרעה מוקדמת של פיקוד העורף ב$cachedCity: צפי לאזעקה בדקות הקרובות. היערך לכניסה למרחב מוגן."
                                "13" -> "פיקוד העורף ב$cachedCity: האירוע הסתיים, ניתן לצאת מהמרחב המוגן."
                                else -> "צבע אדום ב$cachedCity! $title. היכנס למרחב מוגן מיד."
                            }
                            postUrgentSecurityNotification(title.ifBlank { "התרעת פיקוד העורף ($cachedCity)" }, spokenMsg)
                            val done = CompletableDeferred<Unit>()
                            voiceManager.speak(spokenMsg, instantLocal = true) { done.complete(Unit) }
                            kotlinx.coroutines.withTimeoutOrNull(10_000L) { done.await() }
                        }
                    }
                } catch (_: Throwable) {}
                delay(15_000L)
            }
        }
    }

    private fun postUrgentSecurityNotification(title: String, body: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            val chId = "jarvis_security_alert"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(chId, "התרעות ביטחון", NotificationManager.IMPORTANCE_HIGH)
                nm.createNotificationChannel(ch)
            }
            val pi = PendingIntent.getActivity(this, 4299, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val notif = NotificationCompat.Builder(this, chId)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(4299, notif)
        } catch (_: Throwable) {}
    }

    private fun buildNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("J.A.R.V.I.S.")
            .setContentText("פעיל ברקע")
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        voiceManager.release()
        if (wakeLock?.isHeld == true) wakeLock?.release()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "jarvis_bg_min_v2"
        const val NOTIF_ID = 4201
        @Volatile
        var isForegroundMicBusy: Boolean = false
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val prefs = PreferencesManager(context)
            if (prefs.runWhenScreenOff && prefs.apiKey.isNotBlank()) {
                val svc = Intent(context, JarvisBackgroundService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(svc)
                } else {
                    context.startService(svc)
                }
            }
        }
    }
}
