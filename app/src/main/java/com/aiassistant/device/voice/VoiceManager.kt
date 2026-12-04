package com.aiassistant.device.voice

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.aiassistant.device.data.PreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
    private var mediaPlayer: MediaPlayer? = null
    private var onSpeakDoneCallback: (() -> Unit)? = null

    init {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val hebrew = Locale("he", "IL")
                val res = tts?.setLanguage(hebrew)
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.UK
                }
                selectBestMaleVoice()
                tts?.setPitch(prefs.voicePitch)
                tts?.setSpeechRate(1.02f)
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

    fun speak(text: String, onDone: (() -> Unit)? = null) {
        onSpeakDoneCallback = onDone
        if (text.isBlank()) {
            onDone?.invoke()
            return
        }

        val elevenKey = prefs.elevenLabsApiKey
        val voiceId = prefs.elevenLabsVoiceId
        if (elevenKey.isNotBlank() && voiceId.isNotBlank()) {
            CoroutineScope(Dispatchers.IO).launch {
                val mp3 = fetchElevenLabsAudio(text, elevenKey, voiceId)
                if (mp3 != null) {
                    withContext(Dispatchers.Main) {
                        playMp3File(mp3) { onDone?.invoke() }
                    }
                } else {
                    withContext(Dispatchers.Main) { speakWithAndroidTts(text, onDone) }
                }
            }
        } else {
            speakWithAndroidTts(text, onDone)
        }
    }

    private fun speakWithAndroidTts(text: String, onDone: (() -> Unit)?) {
        tts?.setPitch(prefs.voicePitch)
        if (ttsReady) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_utterance")
        } else {
            onDone?.invoke()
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

    private fun playMp3File(file: File, onDone: () -> Unit) {
        mediaPlayer?.release()
        mediaPlayer = MediaPlayer().apply {
            setDataSource(file.absolutePath)
            setOnCompletionListener {
                onDone()
            }
            setOnErrorListener { _, _, _ ->
                onDone()
                true
            }
            prepare()
            start()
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
