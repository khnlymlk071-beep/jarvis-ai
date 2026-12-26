package com.aiassistant.device.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import java.util.Locale
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.core.content.ContextCompat
import com.aiassistant.device.data.AppConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class LiveState {
    IDLE,
    CONNECTING,
    LISTENING,
    SPEAKING,
    ERROR
}

/**
 * Isolated full-duplex Gemini Live WebSocket engine (16kHz PCM in -> 24kHz PCM out).
 * Zero Android SpeechRecognizer usage — eliminates speaker fighting and restart loops.
 */
object GeminiLiveService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val okClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(LiveState.IDLE)
    val state: StateFlow<LiveState> = _state

    private val _transcript = MutableStateFlow("")
    val transcript: StateFlow<String> = _transcript

    private val _errorMsg = MutableStateFlow("")
    val errorMsg: StateFlow<String> = _errorMsg

    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var running = false
    @Volatile private var setupReady = false
    private var micJob: Job? = null
    private var audioTrack: AudioTrack? = null
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private val outBuf = StringBuilder()
    private val inBuf = StringBuilder()
    private var lastHandledLine = ""
    private var actionTts: TextToSpeech? = null
    private var ttsReady = false

    fun toggle(context: Context) {
        if (running) stop() else start(context)
    }

    fun start(context: Context) {
        val appCtx = context.applicationContext
        val cfg = AppConfig(appCtx)
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _errorMsg.value = "חסרה הרשאת מיקרופון"
            _state.value = LiveState.ERROR
            return
        }
        if (cfg.geminiApiKey.isBlank()) {
            _errorMsg.value = "חסר Gemini API Key בהגדרות"
            _state.value = LiveState.ERROR
            return
        }
        stop()
        playChime(ToneGenerator.TONE_PROP_ACK, 65)
        running = true
        setupReady = false
        _errorMsg.value = ""
        _transcript.value = "מתחבר..."
        _state.value = LiveState.CONNECTING
        initAudioTrack(appCtx, cfg.preferSpeaker)

        val wsUrl = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=${cfg.geminiApiKey}"
        val req = Request.Builder().url(wsUrl).build()

        webSocket = okClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val modelPath = if (cfg.liveModel.startsWith("models/")) cfg.liveModel else "models/${cfg.liveModel}"
                val setup = JSONObject().put(
                    "setup",
                    JSONObject()
                        .put("model", modelPath)
                        .put(
                            "generationConfig",
                            JSONObject()
                                .put("responseModalities", JSONArray().put("AUDIO"))
                                .put(
                                    "speechConfig",
                                    JSONObject().put(
                                        "voiceConfig",
                                        JSONObject().put(
                                            "prebuiltVoiceConfig",
                                            JSONObject().put("voiceName", cfg.liveVoice)
                                        )
                                    )
                                )
                        )
                        .put(
                            "systemInstruction",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", cfg.systemPrompt))
                            )
                        )
                        .put("outputAudioTranscription", JSONObject())
                        .put("inputAudioTranscription", JSONObject())
                )
                webSocket.send(setup.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerMessage(appCtx, text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!running) return
                _errorMsg.value = "שגיאת חיבור Live: ${t.message?.take(60) ?: "unknown"}"
                _state.value = LiveState.ERROR
                stopInternal()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (running) {
                    stopInternal()
                    _state.value = LiveState.IDLE
                }
            }
        })
    }

    fun sendText(text: String) {
        val ws = webSocket ?: return
        if (!setupReady || text.isBlank()) return
        val msg = JSONObject().put(
            "clientContent",
            JSONObject()
                .put(
                    "turns",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", text)))
                    )
                )
                .put("turnComplete", true)
        )
        ws.send(msg.toString())
    }

    fun stop() {
        val wasRunning = running
        stopInternal()
        _state.value = LiveState.IDLE
        if (wasRunning) playChime(ToneGenerator.TONE_PROP_BEEP, 45)
    }

    private fun stopInternal() {
        running = false
        setupReady = false
        micJob?.cancel()
        micJob = null
        try { webSocket?.close(1000, "Stopped") } catch (_: Throwable) {}
        webSocket = null
        releaseAudio()
    }

    private fun handleServerMessage(context: Context, raw: String) {
        try {
            val root = JSONObject(raw)
            if (root.has("setupComplete")) {
                setupReady = true
                _state.value = LiveState.LISTENING
                _transcript.value = "מאזין..."
                startMicStreaming(context)
                return
            }
            val sc = root.optJSONObject("serverContent") ?: return
            if (sc.optBoolean("interrupted", false)) {
                try {
                    audioTrack?.pause()
                    audioTrack?.flush()
                    audioTrack?.play()
                } catch (_: Throwable) {}
                outBuf.setLength(0)
                _state.value = LiveState.LISTENING
                return
            }
            sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
                inBuf.append(it)
                _transcript.value = "אתה: ${inBuf.toString().trim()}"
            }
            sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
                outBuf.append(it)
                _transcript.value = outBuf.toString().trim()
            }
            val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val p = parts.optJSONObject(i) ?: continue
                    val inline = p.optJSONObject("inlineData") ?: continue
                    val b64 = inline.optString("data")
                    if (b64.isNotBlank()) {
                        val pcm = Base64.decode(b64, Base64.DEFAULT)
                        if (_state.value != LiveState.SPEAKING) {
                            _state.value = LiveState.SPEAKING
                        }
                        audioTrack?.write(pcm, 0, pcm.size)
                    }
                }
            }
            if (sc.optBoolean("turnComplete", false)) {
                val userLine = inBuf.toString().trim()
                inBuf.setLength(0)
                outBuf.setLength(0)
                if (userLine.isNotBlank() && userLine != lastHandledLine) {
                    lastHandledLine = userLine
                    scope.launch(Dispatchers.IO) {
                        val actionAns = ExternalActionBrain.tryHandle(context.applicationContext, userLine)
                        if (actionAns != null) {
                            _transcript.value = actionAns
                            speakActionReply(context.applicationContext, actionAns)
                        }
                    }
                }
                if (running) _state.value = LiveState.LISTENING
            }
        } catch (_: Throwable) {}
    }

    private fun initAudioTrack(context: Context, preferSpeaker: Boolean) {
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4800)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 3)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (preferSpeaker && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val spk = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (spk != null) {
                try { track.setPreferredDevice(spk) } catch (_: Throwable) {}
            }
        }
        track.play()
        audioTrack = track
    }

    @SuppressLint("MissingPermission")
    private fun startMicStreaming(context: Context) {
        micJob?.cancel()
        micJob = scope.launch {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)
            val rec = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            } catch (_: Throwable) {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                _errorMsg.value = "לא ניתן לפתוח את המיקרופון"
                _state.value = LiveState.ERROR
                return@launch
            }
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                }
                if (NoiseSuppressor.isAvailable()) {
                    ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                }
            } catch (_: Throwable) {}
            audioRecord = rec
            rec.startRecording()

            val chunk = ByteArray(1600) // ~50ms @ 16kHz 16-bit mono
            while (isActive && running && setupReady) {
                val read = rec.read(chunk, 0, chunk.size)
                if (read > 0) {
                    val b64 = Base64.encodeToString(chunk, 0, read, Base64.NO_WRAP)
                    val frame = JSONObject().put(
                        "realtimeInput",
                        JSONObject().put(
                            "mediaChunks",
                            JSONArray().put(
                                JSONObject()
                                    .put("mimeType", "audio/pcm;rate=16000")
                                    .put("data", b64)
                            )
                        )
                    )
                    webSocket?.send(frame.toString())
                }
            }
        }
    }

    private fun releaseAudio() {
        try { aec?.release() } catch (_: Throwable) {}
        aec = null
        try { ns?.release() } catch (_: Throwable) {}
        ns = null
        try { audioRecord?.stop() } catch (_: Throwable) {}
        try { audioRecord?.release() } catch (_: Throwable) {}
        audioRecord = null
        try { audioTrack?.stop() } catch (_: Throwable) {}
        try { audioTrack?.release() } catch (_: Throwable) {}
        audioTrack = null
    }

    private fun playChime(toneType: Int, durationMs: Int) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55)
            tg.startTone(toneType, durationMs)
            mainHandler.postDelayed({ try { tg.release() } catch (_: Throwable) {} }, durationMs + 120L)
        } catch (_: Throwable) {}
    }

    private fun speakActionReply(context: Context, text: String) {
        try {
            if (actionTts == null) {
                actionTts = TextToSpeech(context.applicationContext) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        actionTts?.language = Locale("he", "IL")
                        ttsReady = true
                        try { actionTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_act") } catch (_: Throwable) {}
                    }
                }
            } else if (ttsReady) {
                actionTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_act")
            }
        } catch (_: Throwable) {}
    }

}
