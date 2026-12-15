package com.aiassistant.device.voice

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.aiassistant.device.data.PreferencesManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

class VoiceManager(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = PreferencesManager(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingTtsSpeech: Pair<String, (() -> Unit)?>? = null
    private var mediaPlayer: MediaPlayer? = null
    private var onSpeakDoneCallback: (() -> Unit)? = null
    private var activeFocusRequest: android.media.AudioFocusRequest? = null

    init {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val hebrew = Locale("he", "IL")
                val res = tts?.setLanguage(hebrew)
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.UK
                }
                selectBestMaleVoice()
                tts?.setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                tts?.setPitch(prefs.voicePitch)
                tts?.setSpeechRate(1.14f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        mainHandler.post { onSpeakDoneCallback?.invoke() }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post { onSpeakDoneCallback?.invoke() }
                    }
                })
                ttsReady = true
                pendingTtsSpeech?.let { (pTxt, pDone) ->
                    pendingTtsSpeech = null
                    speakWithAndroidTts(pTxt, pDone)
                }
            }
        }
    }

    private fun selectBestMaleVoice() {
        val voices = tts?.voices ?: return
        val hebrewMale = voices.firstOrNull {
            it.locale.language == "he" &&
                it.quality >= Voice.QUALITY_NORMAL &&
                (it.name.contains("male", ignoreCase = true) || it.name.contains("-b-", ignoreCase = true) || it.name.contains("-d-", ignoreCase = true))
        }
        val bestHebrew = hebrewMale ?: voices.firstOrNull {
            it.locale.language == "he" && it.quality >= Voice.QUALITY_HIGH
        }
        if (bestHebrew != null) {
            tts?.voice = bestHebrew
        }
    }

    fun preWarmCommonPhrases() {
        val key = prefs.getPrimaryApiKey()
        if (key.isBlank()) return
        val vName = prefs.liveVoiceName.ifBlank { "Schedar" }
        val phrases = listOf(
            "בוצע, אדוני.",
            "כן אדוני?",
            "פותח, אדוני.",
            "שולח, אדוני.",
            "פתחתי את יוטיוב, אדוני.",
            "פתחתי את וואטסאפ, אדוני.",
            "פתחתי את וויז, אדוני.",
            "מפעיל מוזיקה, אדוני.",
            "כיביתי את המוזיקה, אדוני."
        )
        phrases.forEach { phrase ->
            fetchGeminiTtsAudio(phrase, key, vName)
        }
    }

    fun randomWakeAck(assistantName: String): String {
        val replies = listOf(
            "כן אדוני?",
            "לשירותך, בוס.",
            "אני כאן, מה בתוכנית?",
            "מקשיב, אדוני.",
            "כן בוס, במה אפשר לעזור?",
            "מערכות $assistantName מוכנות. דבר אליי."
        )
        return replies.random()
    }

    companion object {
        @Volatile
        var isSpeaking: Boolean = false

        fun isBluetoothHeadsetConnected(context: Context): Boolean {
            return try {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS).any {
                    it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                            it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)
                }
            } catch (_: Throwable) { false }
        }

        fun ensureMicReady(context: Context) {
            try {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                if (am.mode != android.media.AudioManager.MODE_NORMAL || am.isBluetoothScoOn) {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                        try { am.clearCommunicationDevice() } catch (_: Throwable) {}
                    } else {
                        @Suppress("DEPRECATION")
                        am.isBluetoothScoOn = false
                        @Suppress("DEPRECATION")
                        try { am.stopBluetoothSco() } catch (_: Throwable) {}
                    }
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = false
                    am.mode = android.media.AudioManager.MODE_NORMAL
                }
            } catch (_: Throwable) {}
        }
    }

    fun speak(text: String, instantLocal: Boolean = false, onDone: (() -> Unit)? = null) {
        isSpeaking = true
        val wrappedDone: () -> Unit = {
            isSpeaking = false
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                try {
                    activeFocusRequest?.let { req ->
                        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                        am.abandonAudioFocusRequest(req)
                    }
                    activeFocusRequest = null
                } catch (_: Throwable) {}
            }
            ensureMicReady(appContext)
            onDone?.invoke()
        }
        onSpeakDoneCallback = wrappedDone
        if (text.isBlank()) {
            wrappedDone()
            return
        }
        routeToExternalSpeaker()

        val elevenKey = prefs.elevenLabsApiKey
        val voiceId = prefs.elevenLabsVoiceId
        if (elevenKey.isNotBlank() && voiceId.isNotBlank()) {
            CoroutineScope(Dispatchers.IO).launch {
                val mp3 = fetchElevenLabsAudio(text, elevenKey, voiceId)
                if (mp3 != null) {
                    withContext(Dispatchers.Main) {
                        playMp3File(mp3) { wrappedDone() }
                    }
                } else {
                    withContext(Dispatchers.Main) { speakWithAndroidTts(text, wrappedDone) }
                }
            }
        } else if (prefs.apiKey.isNotBlank()) {
            CoroutineScope(Dispatchers.IO).launch {
                val key = prefs.getPrimaryApiKey()
                val vName = prefs.liveVoiceName
                val sentences = text.split(Regex("(?<=[.!?\\n])\\s+")).map { it.trim() }.filter { it.isNotBlank() }
                if (sentences.size <= 1) {
                    val wav = fetchGeminiTtsAudio(text, key, vName)
                    if (wav != null) {
                        withContext(Dispatchers.Main) { playMp3File(wav) { wrappedDone() } }
                    } else {
                        withContext(Dispatchers.Main) { speakWithAndroidTts(text, wrappedDone) }
                    }
                } else {
                    val first = fetchGeminiTtsAudio(sentences.first(), key, vName)
                    val restText = sentences.drop(1).joinToString(" ")
                    val restDeferred = async { fetchGeminiTtsAudio(restText, key, vName) }
                    if (first != null) {
                        val firstDone = CompletableDeferred<Unit>()
                        withContext(Dispatchers.Main) { playMp3File(first) { firstDone.complete(Unit) } }
                        firstDone.await()
                        val second = restDeferred.await()
                        if (second != null) {
                            withContext(Dispatchers.Main) { playMp3File(second) { wrappedDone() } }
                        } else {
                            withContext(Dispatchers.Main) { speakWithAndroidTts(restText, wrappedDone) }
                        }
                    } else {
                        withContext(Dispatchers.Main) { speakWithAndroidTts(text, wrappedDone) }
                    }
                }
            }
        } else {
            speakWithAndroidTts(text, wrappedDone)
        }
    }

    private fun extractAudioBase64(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                if (node.optString("type") == "audio" && node.optString("data").isNotBlank()) {
                    return node.optString("data")
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val found = extractAudioBase64(node.opt(keys.next()))
                    if (found != null) return found
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = extractAudioBase64(node.opt(i))
                    if (found != null) return found
                }
            }
        }
        return null
    }

    private fun fetchGeminiTtsAudio(text: String, apiKey: String, voiceName: String): File? {
        val vName = voiceName.ifBlank { prefs.liveVoiceName.ifBlank { "Schedar" } }
        val activeKey = apiKey.split(",", "\n", ";").map { it.trim() }.firstOrNull { it.isNotBlank() } ?: apiKey.trim()
        val cacheDir = File(appContext.cacheDir, "tts_cache").apply { if (!exists()) mkdirs() }
        val cachedFile = File(cacheDir, "tts_${vName}_${text.trim().hashCode()}.wav")
        if (cachedFile.exists() && cachedFile.length() > 256) {
            return cachedFile
        }
        val models = listOf("gemini-2.5-flash-preview-tts", "gemini-3.1-flash-tts-preview")
        for (ttsModel in models) {
            try {
                val bodyJson = JSONObject().apply {
                    put("model", ttsModel)
                    put("input", JSONArray().put(JSONObject().apply {
                        put("type", "user_input")
                        put("content", JSONArray().put(JSONObject().apply {
                            put("type", "text")
                            put("text", text.take(1500))
                            put("annotations", JSONArray().put(JSONObject().apply {
                                put("type", "speech_metadata")
                                put("style", "refined British AI butler, calm, poised, crisp and authoritative")
                            }))
                        }))
                    }))
                    put("response_format", JSONObject().put("type", "audio"))
                    put("generation_config", JSONObject().apply {
                        put("speech_config", JSONArray().put(JSONObject().put("voice", vName)))
                    })
                }
                val req = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/interactions")
                    .header("x-goog-api-key", activeKey)
                    .header("Content-Type", "application/json")
                    .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val raw = resp.body?.string().orEmpty()
                    if (raw.isBlank()) return@use
                    val b64 = extractAudioBase64(JSONObject(raw)) ?: return@use
                    val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    cachedFile.writeBytes(bytes)
                    return cachedFile
                }
            } catch (_: Throwable) {
            }
        }
        // Fallback: standard generateContent with AUDIO modality
        for (gcModel in listOf("gemini-2.5-flash-preview-tts", "gemini-3.1-flash-tts-preview")) {
            try {
                val gcBody = JSONObject().apply {
                    put("contents", JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", "Say in a calm, refined British AI butler tone: ${text.take(1200)}")))
                    }))
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("speechConfig", JSONObject().apply {
                            put("voiceConfig", JSONObject().apply {
                                put("prebuiltVoiceConfig", JSONObject().apply {
                                    put("voiceName", vName)
                                })
                            })
                        })
                    })
                }
                val req = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/models/$gcModel:generateContent?key=$activeKey")
                    .post(gcBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val raw = resp.body?.string().orEmpty()
                    val inline = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optJSONObject("inlineData") ?: return@use
                    val b64 = inline.optString("data")
                    val mime = inline.optString("mimeType")
                    if (b64.isBlank()) return@use
                    var bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    if (!mime.contains("wav", ignoreCase = true) && !(bytes.size >= 4 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte())) {
                        bytes = wrapPcmAsWav(bytes, 24000, 1, 16)
                    }
                    cachedFile.writeBytes(bytes)
                    return cachedFile
                }
            } catch (_: Throwable) {}
        }
        return null
    }

    private fun wrapPcmAsWav(pcm: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val dataSize = pcm.size
        val totalSize = 36 + dataSize
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4] = (totalSize and 0xff).toByte(); header[5] = ((totalSize shr 8) and 0xff).toByte()
        header[6] = ((totalSize shr 16) and 0xff).toByte(); header[7] = ((totalSize shr 24) and 0xff).toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[20] = 1; header[22] = channels.toByte()
        header[24] = (sampleRate and 0xff).toByte(); header[25] = ((sampleRate shr 8) and 0xff).toByte()
        header[26] = ((sampleRate shr 16) and 0xff).toByte(); header[27] = ((sampleRate shr 24) and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte(); header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte(); header[31] = ((byteRate shr 24) and 0xff).toByte()
        header[32] = (channels * bitsPerSample / 8).toByte(); header[34] = bitsPerSample.toByte()
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        header[40] = (dataSize and 0xff).toByte(); header[41] = ((dataSize shr 8) and 0xff).toByte()
        header[42] = ((dataSize shr 16) and 0xff).toByte(); header[43] = ((dataSize shr 24) and 0xff).toByte()
        return header + pcm
    }

    private fun cleanForSpeech(raw: String): String {
        return raw
            .replace(Regex("https?://\\S+"), "")
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .replace("###", "")
            .replace("##", "")
            .replace("#", "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun speakWithAndroidTts(rawText: String, onDone: (() -> Unit)?) {
        val text = cleanForSpeech(rawText)
        if (text.isBlank()) {
            onDone?.invoke()
            return
        }
        routeToExternalSpeaker()
        tts?.setPitch(prefs.voicePitch)
        if (ttsReady) {
            val params = android.os.Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC)
            }
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, "jarvis_utterance")
        } else {
            pendingTtsSpeech = text to onDone
        }
    }

    private fun fetchElevenLabsAudio(text: String, apiKey: String, voiceId: String): File? {
        return try {
            val url = "https://api.elevenlabs.io/v1/text-to-speech/$voiceId"
            val bodyJson = JSONObject().apply {
                put("text", text)
                put("model_id", "eleven_multilingual_v2")
            }
            val req = Request.Builder()
                .url(url)
                .header("xi-api-key", apiKey)
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                val outFile = File(appContext.cacheDir, "jarvis_speech.mp3")
                outFile.writeBytes(bytes)
                outFile
            }
        } catch (e: Exception) {
            null
        }
    }

    fun routeToExternalSpeaker(forceSpeaker: Boolean = false) {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                try { am.clearCommunicationDevice() } catch (_: Throwable) {}
            }
            @Suppress("DEPRECATION")
            am.isBluetoothScoOn = false
            @Suppress("DEPRECATION")
            try { am.stopBluetoothSco() } catch (_: Throwable) {}
            if (am.mode != android.media.AudioManager.MODE_NORMAL) {
                am.mode = android.media.AudioManager.MODE_NORMAL
            }
            val wantSpeaker = forceSpeaker || prefs.forceExternalSpeaker
            if (wantSpeaker) {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            }
            val curVol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            val maxVol = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            if (curVol <= 1 && maxVol > 2) {
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, (maxVol * 0.75).toInt(), 0)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .build()
                activeFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (_: Throwable) {}
    }

    private fun playMp3File(file: File, onDone: () -> Unit) {
        try {
            routeToExternalSpeaker()
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnCompletionListener { onDone() }
                setOnErrorListener { _, _, _ -> onDone(); true }
                prepare()
                start()
            }
        } catch (_: Throwable) {
            onDone()
        }
    }

    fun stopSpeaking() {
        tts?.stop()
        mediaPlayer?.stop()
    }

    fun release() {
        tts?.shutdown()
        mediaPlayer?.release()
    }
}
