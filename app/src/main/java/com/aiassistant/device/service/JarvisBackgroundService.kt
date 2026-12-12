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
        if (android.provider.Settings.canDrawOverlays(this)) {
            try { startService(Intent(this, JarvisOverlayService::class.java)) } catch (_: Throwable) {}
        }
        startScreenOffLoop()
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
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("J.A.R.V.I.S.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .addAction(QuickCommandReceiver.buildQuickReplyAction(this))
            .addAction(QuickCommandReceiver.buildQuickMusicAction(this))
            .addAction(QuickCommandReceiver.buildQuickShazamAction(this))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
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
        const val CHANNEL_ID = "jarvis_bg_channel"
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
