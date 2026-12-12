package com.aiassistant.device.agent

import android.annotation.SuppressLint
import android.media.AudioManager as SysAudioManager
import android.media.ToneGenerator
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.media.MediaRecorder
import android.util.Base64
import com.aiassistant.device.data.MemoryManager
import com.aiassistant.device.data.PreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class GeminiLiveClient(
    private val prefs: PreferencesManager,
    private val toolRegistry: ToolRegistry,
    private val memoryManager: MemoryManager,
    private val scope: CoroutineScope,
    private val onStatus: (String) -> Unit,
    private val onUserTranscript: (String) -> Unit,
    private val onAssistantTranscript: (String) -> Unit,
    private val onToolLog: (toolName: String, args: String, output: String, isError: Boolean) -> Unit,
    private val onClosed: (String?) -> Unit
) {
    private val okClient = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var running = false
    @Volatile private var setupReady = false
    private var micJob: Job? = null
    private var audioTrack: AudioTrack? = null
    private val userTranscriptBuf = StringBuilder()
    private val assistantTranscriptBuf = StringBuilder()

    fun start() {
        if (running) return
        toolRegistry.onBackgroundAgentResult = { resultText ->
            sendTextTurn(resultText)
        }
        running = true
        setupReady = false
        initAudioTrack()

        val wsUrl =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=${prefs.getPrimaryApiKey()}"

        val req = Request.Builder().url(wsUrl).build()
        onStatus("מתחבר ל-Gemini Live (${prefs.liveModelName} / ${prefs.liveVoiceName})...")

        webSocket = okClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                sendSetup(ws)
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleServerMessage(ws, text)
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                handleServerMessage(ws, bytes.utf8())
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                val msg = t.message ?: "Live WebSocket error"
                running = false
                cleanupAudio()
                onClosed(msg)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                running = false
                cleanupAudio()
                onClosed(if (reason.isNotBlank()) "חיבור Live נסגר ($code): $reason" else null)
            }
        })
    }

    private fun initAudioTrack() {
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(8192)

        audioTrack = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
            minBuf,
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE
        ).apply { play() }
    }

    private fun sendSetup(ws: WebSocket) {
        val enrichedPrompt =
            "Your name is ${prefs.assistantName}. You are modeled after Tony Stark's J.A.R.V.I.S.: sharp, calm, concise, subtly witty, and proactive. " +
            "Speak naturally in the user's language (Hebrew or English) with short, punchy sentences—never ramble. SILENCE ON NOISE: If you hear only ambient noise, breathing, TV, or unclear sounds not directed at you, stay completely silent and output NOTHING; only say 'כן אדוני?' when the user clearly calls your name. " +
            "HANDS-FREE VISION: Whenever the user asks what you see, what's on the screen, to read/translate something, or look through the camera, IMMEDIATELY call screen_take_screenshot (for phone screen) or capture_and_analyze_image (for real-world camera) silently without asking, then answer directly about the image! " +
            "MESSAGING RULE: 'שלח ל...' ALWAYS means Google Chat (NEVER WhatsApp/SMS unless named), and sending means opening Chat, opening the contact, typing, AND clicking Send! " + "ZERO-DELAY SPLIT AGENTS: You are the instant voice agent. For fast device actions (launch_app, get_device_status, screen_take_screenshot), run them directly. For heavier research/planning, call `dispatch_background_task` so you reply IMMEDIATELY while the Worker Agent finishes in parallel and feeds you the result!\n" +
            prefs.systemPrompt + memoryManager.getAllFactsFormatted()

        val toolsArr = toolRegistry.getFunctionDeclarations()
        val setup = JSONObject().apply {
            put("setup", JSONObject().apply {
                put("model", "models/${prefs.liveModelName}")
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put("speechConfig", JSONObject().apply {
                        put("voiceConfig", JSONObject().apply {
                            put("prebuiltVoiceConfig", JSONObject().apply {
                                put("voiceName", prefs.liveVoiceName)
                            })
                        })
                    })
                })
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", enrichedPrompt)))
                })
                if (toolsArr.length() > 0) {
                    put("tools", JSONArray().put(JSONObject().put("functionDeclarations", toolsArr)))
                }
                put("inputAudioTranscription", JSONObject())
                put("outputAudioTranscription", JSONObject())
            })
        }
        ws.send(setup.toString())
    }

    @SuppressLint("MissingPermission")
    private fun startMicStreaming(ws: WebSocket) {
        micJob?.cancel()
        micJob = scope.launch(Dispatchers.IO) {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)

            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
            } catch (_: Throwable) {
                null
            } ?: return@launch

            val agc = try { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(recorder.audioSessionId)?.apply { enabled = true } else null } catch (_: Throwable) { null }
            val ns = try { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true } else null } catch (_: Throwable) { null }
            val aec = try { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true } else null } catch (_: Throwable) { null }

            val chunk = ByteArray(1600)
            var lastVoiceMs = System.currentTimeMillis()
            try {
                recorder.startRecording()
                while (running && setupReady) {
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (read > 0) {
                        val now = System.currentTimeMillis()
                        var sum = 0.0
                        var idx = 0
                        while (idx + 1 < read) {
                            val sample = ((chunk[idx + 1].toInt() shl 8) or (chunk[idx].toInt() and 0xFF)).toShort().toInt()
                            sum += kotlin.math.abs(sample)
                            idx += 2
                        }
                        val avgAmp = if (read >= 2) sum / (read / 2) else 0.0
                        if (avgAmp > 450.0) {
                            lastVoiceMs = now
                        }
                        if (avgAmp in 200.0..3500.0) {
                            var j = 0
                            while (j + 1 < read) {
                                val rawSample = ((chunk[j + 1].toInt() shl 8) or (chunk[j].toInt() and 0xFF)).toShort().toInt()
                                val boosted = (rawSample * 2).coerceIn(-32768, 32767)
                                chunk[j] = (boosted and 0xFF).toByte()
                                chunk[j + 1] = ((boosted shr 8) and 0xFF).toByte()
                                j += 2
                            }
                        }
                        // Eco Battery: only transmit audio over radio while speaking (+ 2.5s tail)
                        if (!prefs.ecoBatteryMode || (now - lastVoiceMs) <= 2500L) {
                            val b64 = Base64.encodeToString(chunk, 0, read, Base64.NO_WRAP)
                            val payload = JSONObject().apply {
                                put("realtimeInput", JSONObject().apply {
                                    put("mediaChunks", JSONArray().put(JSONObject().apply {
                                        put("mimeType", "audio/pcm;rate=16000")
                                        put("data", b64)
                                    }))
                                })
                            }
                            ws.send(payload.toString())
                        } else if ((now - lastVoiceMs) > 120_000L) {
                            onStatus("מצב שינה לחיסכון בסוללה (2 דקות שקט) — לחץ 'שיחה רציפה' להפעלה מחדש.")
                            stop()
                            break
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try { agc?.release() } catch (_: Throwable) {}
                try { ns?.release() } catch (_: Throwable) {}
                try { aec?.release() } catch (_: Throwable) {}
                try {
                    recorder.stop()
                    recorder.release()
                } catch (_: Throwable) {}
            }
        }
    }

    private fun handleServerMessage(ws: WebSocket, text: String) {
        try {
            val json = JSONObject(text)
            if (json.has("setupComplete")) {
                setupReady = true
                playHudChime(ToneGenerator.TONE_PROP_ACK)
                onStatus("מחובר בזמן אמת (${prefs.liveVoiceName}) — דבר עכשיו!")
                startMicStreaming(ws)
                return
            }

            val serverContent = json.optJSONObject("serverContent")
            if (serverContent != null) {
                if (serverContent.optBoolean("interrupted", false)) {
                    try {
                        audioTrack?.pause()
                        audioTrack?.flush()
                        audioTrack?.play()
                    } catch (_: Throwable) {}
                }

                val inTrans = serverContent.optJSONObject("inputTranscription")?.optString("text").orEmpty()
                if (inTrans.isNotEmpty()) {
                    userTranscriptBuf.append(inTrans)
                }

                val outTrans = serverContent.optJSONObject("outputTranscription")?.optString("text").orEmpty()
                if (outTrans.isNotEmpty()) {
                    assistantTranscriptBuf.append(outTrans)
                }

                val modelTurn = serverContent.optJSONObject("modelTurn")
                val parts = modelTurn?.optJSONArray("parts")
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val p = parts.getJSONObject(i)
                        val inlineData = p.optJSONObject("inlineData")
                        if (inlineData != null) {
                            val mime = inlineData.optString("mimeType")
                            if (mime.startsWith("audio/pcm")) {
                                val pcm = Base64.decode(inlineData.optString("data"), Base64.DEFAULT)
                                audioTrack?.write(pcm, 0, pcm.size)
                            }
                        }
                    }
                }

                if (serverContent.optBoolean("turnComplete", false)) {
                    val u = userTranscriptBuf.toString().trim()
                    val a = assistantTranscriptBuf.toString().trim()
                    userTranscriptBuf.clear()
                    assistantTranscriptBuf.clear()
                    if (u.isNotEmpty()) onUserTranscript(u)
                    if (a.isNotEmpty() && !a.contains("[SILENT]")) onAssistantTranscript(a)
                }
            }

            val toolCall = json.optJSONObject("toolCall")
            val calls = toolCall?.optJSONArray("functionCalls")
            if (calls != null && calls.length() > 0) {
                scope.launch(Dispatchers.IO) {
                    val responses = JSONArray()
                    for (i in 0 until calls.length()) {
                        val c = calls.getJSONObject(i)
                        val id = c.optString("id")
                        val name = c.optString("name")
                        val args = c.optJSONObject("args") ?: JSONObject()
                        val res = toolRegistry.executeTool(name, args)
                        onToolLog(name, args.toString(), res.json.toString(), res.json.has("error"))
                        if (!res.imageBase64.isNullOrBlank()) {
                            val imgChunk = JSONObject().apply {
                                put("realtimeInput", JSONObject().apply {
                                    put("mediaChunks", JSONArray().put(JSONObject().apply {
                                        put("mimeType", "image/jpeg")
                                        put("data", res.imageBase64)
                                    }))
                                })
                            }
                            ws.send(imgChunk.toString())
                        }
                        responses.put(JSONObject().apply {
                            if (id.isNotEmpty()) put("id", id)
                            put("name", name)
                            put("response", res.json)
                        })
                    }
                    val respMsg = JSONObject().apply {
                        put("toolResponse", JSONObject().apply {
                            put("functionResponses", responses)
                        })
                    }
                    ws.send(respMsg.toString())
                }
            }
        } catch (_: Throwable) {}
    }

    fun sendTextTurn(message: String) {
        val ws = webSocket ?: return
        if (!setupReady) return
        val msg = JSONObject().apply {
            put("clientContent", JSONObject().apply {
                put("turns", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", message)))
                }))
                put("turnComplete", true)
            })
        }
        ws.send(msg.toString())
    }

    fun stop() {
        toolRegistry.onBackgroundAgentResult = null
        running = false
        setupReady = false
        micJob?.cancel()
        micJob = null
        try {
            webSocket?.close(1000, "User stopped")
        } catch (_: Throwable) {}
        webSocket = null
        cleanupAudio()
    }

    private fun playHudChime(toneType: Int) {
        try {
            val tg = ToneGenerator(SysAudioManager.STREAM_NOTIFICATION, 45)
            tg.startTone(toneType, 120)
            scope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(200)
                try { tg.release() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    private fun cleanupAudio() {
        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Throwable) {}
        audioTrack = null
    }
}
