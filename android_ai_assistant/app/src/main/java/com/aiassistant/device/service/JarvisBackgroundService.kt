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
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JarvisAI::ScreenOffMicLock").apply {
            acquire(60 * 60 * 1000L)
        }
        voiceManager = VoiceManager(this)
        VoiceManager.ensureMicReady(this)
        try { stopService(Intent(this, JarvisOverlayService::class.java)) } catch (_: Throwable) {}
        startScreenOffLoop()
        startRedAlertMonitor()
        startUltronDeparturePredictor()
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
                if (isForegroundMicBusy || VoiceManager.isSpeaking) {
                    if (isForegroundMicBusy) VoiceProfileManager.forceReleaseSharedRecorder()
                    delay(350)
                    continue
                }
                // Local VAD with lowered 200.0 threshold + pre-roll buffer
                val samples = try {
                    voiceProfile.recordUtteranceWithVad(
                        maxDurationMs = 60000,
                        silenceTimeoutMs = 900,
                        shouldStop = { !isActive || isForegroundMicBusy || VoiceManager.isSpeaking }
                    )
                } catch (_: Throwable) { null }
                if (samples == null || isForegroundMicBusy || VoiceManager.isSpeaking) {
                    delay(160)
                    continue
                }
                if (prefs.apiKey.isBlank()) {
                    VoiceProfileManager.forceReleaseSharedRecorder()
                    val spoken = listenOnceViaSpeechRecognizer().trim()
                    val norm = spoken.lowercase().replace("'", "").replace("׳", "")
                    if (norm.contains("גרוויס") || norm.contains("גארוויס") || norm.contains("jarvis")) {
                        val ack = voiceManager.randomWakeAck(prefs.assistantName)
                        val done = CompletableDeferred<Unit>()
                        voiceManager.speak(ack, instantLocal = true) { done.complete(Unit) }
                        done.await()
                    }
                    delay(200)
                    continue
                }
                val wavB64 = Base64.encodeToString(voiceProfile.pcmToWavBytes(samples), Base64.NO_WRAP)
                // Dedicated fast audio listener model (separate quota from main chat model)
                val bgModel = if (prefs.modelName.contains("3.5")) "gemini-2.5-flash" else prefs.modelName.ifBlank { "gemini-2.5-flash" }
                val res = engine.runAudioTurn(
                    wavBase64 = wavB64,
                    apiKey = prefs.apiKey,
                    model = bgModel,
                    systemPrompt = "אתה סוכן הקשבה חיצונית של ג'ארוויס (גרוויס). אם המשתמש אומר 'היי גרוויס' / 'גרוויס' / 'ג'ארוויס' ענה בקצרה 'כן אדוני?'. אם הוא אומר פקודה (פתח אפליקציה/שלח הודעה/חפש/צלם מסך/מה השעה/תדליק שיר), בצע מיד וענה בקצרה בעברית. אם זה רעש רקע או דיבור לא קשור החזר [SILENT].",
                    requireConfirmationForSensitive = false,
                    maxSteps = 4,
                    onToolLog = { _, _, _, _ -> },
                    onConfirmSensitiveTool = { true }
                )
                res.onSuccess { reply ->
                    val clean = reply.trim()
                    if (clean.isNotBlank() && !clean.contains("[SILENT]")) {
                        val done = CompletableDeferred<Unit>()
                        voiceManager.speak(clean) { done.complete(Unit) }
                        done.await()
                    }
                }
                delay(200)
            }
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
                }
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        if (lastPartial.isNotBlank()) {
                            serviceScope.launch {
                                delay(120)
                                kotlinx.coroutines.withContext(Dispatchers.Main) { finish(lastPartial) }
                            }
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                        if (partial.isNotEmpty()) {
                            lastPartial = partial
                            silenceJob?.cancel()
                            silenceJob = serviceScope.launch {
                                delay(450)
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
                com.aiassistant.device.voice.VoiceManager.ensureMicReady(applicationContext)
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
