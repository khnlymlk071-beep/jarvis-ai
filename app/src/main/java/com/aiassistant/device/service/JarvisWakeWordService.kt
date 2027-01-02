package com.aiassistant.device.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.media.ToneGenerator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aiassistant.device.MainActivity
import com.aiassistant.device.core.GeminiLiveService
import com.aiassistant.device.core.LiveState
import com.aiassistant.device.core.NewSongWatcher
import com.aiassistant.device.data.AppConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import java.io.IOException

/**
 * Always-on offline Wake-Word Foreground Service powered by Vosk (NO Android SpeechRecognizer loop!).
 * - Listens strictly for "Jarvis" / "Hey Jarvis" locally on-device (0 cloud calls on standby).
 * - Routes cleanly to Bluetooth earbuds (S36) when connected.
 * - Releases the mic automatically while GeminiLiveService is active and resumes right after.
 */
class JarvisWakeWordService : Service(), RecognitionListener {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var model: Model? = null
    private var speechService: SpeechService? = null
    private var monitorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var btRoutingActive = false
    private var lastTriggerMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startAsForeground("טוען מודל האזנה מקומי...")

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:wakeword").apply {
            setReferenceCounted(false)
            try { acquire() } catch (_: Throwable) {}
        }

        initVoskModel()
        startStateMonitor()
        serviceScope.launch(Dispatchers.IO) {
            delay(30_000L)
            while (true) {
                try { NewSongWatcher.checkForNewSongs(applicationContext) } catch (_: Throwable) {}
                delay(3 * 60 * 60 * 1000L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        stopListening()
        releaseBluetoothMic()
        try { model?.close() } catch (_: Throwable) {}
        model = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) {}
        _status.value = "כבוי"
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun initVoskModel() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _status.value = "אין הרשאת מיקרופון"
            updateNotification("חסרה הרשאת מיקרופון להאזנה רציפה")
            return
        }
        _status.value = "טוען..."
        StorageService.unpack(
            this,
            "vosk-model",
            "model",
            { unpackedModel ->
                model = unpackedModel
                _status.value = "מאזין ל״ג׳רוויס״"
                updateNotification("מאזין ברקע — אמור ״ג׳רוויס״")
                if (GeminiLiveService.state.value == LiveState.IDLE) {
                    startListening()
                }
            },
            { e ->
                _status.value = "שגיאה: ${e.message ?: "מודל"}"
                updateNotification("שגיאה בטעינת מודל ההאזנה")
            }
        )
    }

    private fun startStateMonitor() {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            while (true) {
                val cfg = AppConfig(this@JarvisWakeWordService)
                val liveState = GeminiLiveService.state.value
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val mediaPlaying = am.isMusicActive

                if (!cfg.wakeWordEnabled) {
                    stopListening()
                    releaseBluetoothMic()
                    _status.value = "מושהה בהגדרות"
                } else if (liveState != LiveState.IDLE) {
                    // Hand off mic cleanly to Gemini Live!
                    stopListening()
                    _status.value = "בשיחה חיה"
                } else if (mediaPlaying && !hasBluetoothHeadset(am)) {
                    // Acoustic Focus Protection on speaker playback
                    stopListening()
                    _status.value = "מושהה בזמן מדיה"
                } else if (model != null && speechService == null) {
                    val cooldownPassed = System.currentTimeMillis() - lastTriggerMs > 1500L
                    if (cooldownPassed) {
                        startListening()
                    }
                }
                delay(700L)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startListening() {
        val m = model ?: return
        if (speechService != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return

        try {
            enableBluetoothMicIfConnected()
            val grammar = "[\"jarvis\", \"hey jarvis\", \"ok jarvis\", \"hi jarvis\", \"service\", \"travis\", \"jervis\", \"gervis\", \"jar vis\", \"javis\", \"hey service\", \"hey travis\", \"[unk]\"]"
            val rec = Recognizer(m, 16000.0f, grammar)
            val svc = SpeechService(rec, 16000.0f)
            svc.startListening(this)
            speechService = svc
            _status.value = "מאזין ל״ג׳רוויס״"
        } catch (_: IOException) {
            _status.value = "שגיאת מיקרופון"
        } catch (_: Throwable) {
            _status.value = "ממתין למיקרופון"
        }
    }

    private fun stopListening() {
        val svc = speechService ?: return
        speechService = null
        try { svc.stop() } catch (_: Throwable) {}
        try { svc.shutdown() } catch (_: Throwable) {}
    }

    override fun onPartialResult(hypothesis: String?) {
        handleHypothesis(hypothesis)
    }

    override fun onResult(hypothesis: String?) {
        handleHypothesis(hypothesis)
    }

    override fun onFinalResult(hypothesis: String?) {
        handleHypothesis(hypothesis)
    }

    override fun onError(exception: Exception?) {
        stopListening()
        _status.value = "מתאושש..."
    }

    override fun onTimeout() {
        stopListening()
    }

    private fun handleHypothesis(rawJson: String?) {
        if (rawJson.isNullOrBlank()) return
        val now = System.currentTimeMillis()
        if (now - lastTriggerMs < 2500L) return
        if (GeminiLiveService.state.value != LiveState.IDLE) return

        val text = try {
            val obj = JSONObject(rawJson)
            obj.optString("partial").ifBlank { obj.optString("text") }.lowercase().trim()
        } catch (_: Throwable) { "" }

        val wakeHits = listOf("jarvis", "jervis", "gervis", "jar vis", "javis", "hey service", "hey travis")
        val matched = wakeHits.any { text.contains(it) } || text == "service" || text == "travis"
        if (matched) {
            lastTriggerMs = now
            stopListening()
            triggerWakeFeedback()
            _status.value = "זוהה ״ג׳רוויס״! פותח שיחה..."
            GeminiLiveService.start(applicationContext)
        }
    }

    
    private fun triggerWakeFeedback() {
        try {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib?.vibrate(VibrationEffect.createOneShot(70L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib?.vibrate(70L)
            }
        } catch (_: Throwable) {}
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 60)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            serviceScope.launch {
                delay(200L)
                try { tg.release() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    private fun hasBluetoothHeadset(am: AudioManager): Boolean {
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
    }

    private fun enableBluetoothMicIfConnected() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val bt = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (bt != null) {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    am.setCommunicationDevice(bt)
                    btRoutingActive = true
                }
            } else {
                @Suppress("DEPRECATION")
                if (hasBluetoothHeadset(am)) {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    am.startBluetoothSco()
                    am.isBluetoothScoOn = true
                    btRoutingActive = true
                }
            }
        } catch (_: Throwable) {}
    }

    private fun releaseBluetoothMic() {
        if (!btRoutingActive) return
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                am.stopBluetoothSco()
                @Suppress("DEPRECATION")
                am.isBluetoothScoOn = false
            }
            am.mode = AudioManager.MODE_NORMAL
        } catch (_: Throwable) {}
        btRoutingActive = false
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "האזנה רציפה לג׳רוויס", NotificationManager.IMPORTANCE_LOW).apply {
                description = "מאפשר להפעיל את ג׳רוויס בקול בלי ללחוץ על כלום"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ג׳רוויס פעיל")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun startAsForeground(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        private const val CHANNEL_ID = "jarvis_wakeword_ch"
        private const val NOTIF_ID = 2001
        const val ACTION_STOP = "com.aiassistant.device.STOP_WAKEWORD"

        private val _status = MutableStateFlow("כבוי")
        val status: StateFlow<String> = _status

        fun start(context: Context) {
            val intent = Intent(context, JarvisWakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, JarvisWakeWordService::class.java).apply {
                action = ACTION_STOP
            }
            context.stopService(intent)
        }
    }
}
