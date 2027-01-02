package com.aiassistant.device.ui

import android.content.Context
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

class SimpleVoiceSpeaker(context: Context) {
    private var tts: TextToSpeech? = null
    private var ready = false

    init {
        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale("he", "IL")
                    ready = true
                }
            }
        } catch (_: Throwable) {}
    }

    fun speak(text: String, instantLocal: Boolean = false) {
        if (!ready || text.isBlank()) return
        try {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "maps_tts")
        } catch (_: Throwable) {}
    }
}

/**
 * Lightweight bridge replacing legacy AssistantViewModel so the full MapsTransitScreen
 * (Waze, 3D Walking with alleys/shortcuts, Bus line search + directions) runs cleanly
 * inside Clean v2.1 without any legacy SpeechRecognizer background loop.
 */
class AssistantViewModel(context: Context) {
    val requestedMapSubTab = MutableStateFlow<Int?>(null)
    val requestedMapQuery = MutableStateFlow<String?>(null)
    val navDestRequest = MutableStateFlow("")
    val voiceManager = SimpleVoiceSpeaker(context)

    fun scheduleDepartureReminder(dest: String, triggerAtMs: Long) {
        // Handled cleanly as no-op in Clean v2.1
    }
}
