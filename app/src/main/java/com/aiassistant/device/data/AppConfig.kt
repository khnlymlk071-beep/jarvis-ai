package com.aiassistant.device.data

import android.content.Context

class AppConfig(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("jarvis_clean_v1", Context.MODE_PRIVATE)

    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "").orEmpty().trim()
        set(v) = prefs.edit().putString("gemini_api_key", v.trim()).apply()

    var liveModel: String
        get() = prefs.getString("live_model", "gemini-2.5-flash-native-audio-preview-09-2025").orEmpty().ifBlank { "gemini-2.5-flash-native-audio-preview-09-2025" }
        set(v) = prefs.edit().putString("live_model", v.trim()).apply()

    var liveVoice: String
        get() = prefs.getString("live_voice", "Puck").orEmpty().ifBlank { "Puck" }
        set(v) = prefs.edit().putString("live_voice", v.trim()).apply()

    var textProvider: String
        get() = prefs.getString("text_provider", "GEMINI").orEmpty().ifBlank { "GEMINI" }
        set(v) = prefs.edit().putString("text_provider", v.trim().uppercase()).apply()

    var textModel: String
        get() {
            val v = prefs.getString("text_model", "gemini-3.5-flash-lite").orEmpty().trim()
            return if (v.isBlank() || v == "gemini-2.5-flash" || v == "gemini-2.5-flash-lite" || v == "gemini-2.0-flash") "gemini-3.5-flash-lite" else v
        }
        set(v) = prefs.edit().putString("text_model", v.trim()).apply()

    var groqApiKey: String
        get() = prefs.getString("groq_api_key", "").orEmpty().trim()
        set(v) = prefs.edit().putString("groq_api_key", v.trim()).apply()

    var openaiApiKey: String
        get() = prefs.getString("openai_api_key", "").orEmpty().trim()
        set(v) = prefs.edit().putString("openai_api_key", v.trim()).apply()

    var openrouterApiKey: String
        get() = prefs.getString("openrouter_api_key", "").orEmpty().trim()
        set(v) = prefs.edit().putString("openrouter_api_key", v.trim()).apply()

    var systemPrompt: String
        get() = prefs.getString(
            "system_prompt",
            "אתה J.A.R.V.I.S., עוזר קולי מהיר ומדויק בעברית. ענה במשפט אחד או שניים קצרים וטבעיים, בלי פתיחות מנומסות ובלי הארכות מיותרות."
        ).orEmpty()
        set(v) = prefs.edit().putString("system_prompt", v.trim()).apply()

    var airGesturesEnabled: Boolean
        get() = prefs.getBoolean("air_gestures", false)
        set(v) = prefs.edit().putBoolean("air_gestures", v).apply()

    var wakeWordEnabled: Boolean
        get() = prefs.getBoolean("wake_word_enabled", true)
        set(v) = prefs.edit().putBoolean("wake_word_enabled", v).apply()

    var autoReplyFriendsEnabled: Boolean
        get() = prefs.getBoolean("auto_reply_friends", false)
        set(v) = prefs.edit().putBoolean("auto_reply_friends", v).apply()

    var ownerName: String
        get() = prefs.getString("owner_name", "דביר").orEmpty().trim()
        set(v) = prefs.edit().putString("owner_name", v.trim()).apply()

    var ownerEmail: String
        get() = prefs.getString("owner_email", "").orEmpty().trim()
        set(v) = prefs.edit().putString("owner_email", v.trim()).apply()

    var preferSpeaker: Boolean
        get() = prefs.getBoolean("prefer_speaker", false)
        set(v) = prefs.edit().putBoolean("prefer_speaker", v).apply()

    var savedHomeLat: Double
        get() = prefs.getString("saved_home_lat", "0.0")?.toDoubleOrNull() ?: 0.0
        set(v) = prefs.edit().putString("saved_home_lat", v.toString()).apply()

    var savedHomeLon: Double
        get() = prefs.getString("saved_home_lon", "0.0")?.toDoubleOrNull() ?: 0.0
        set(v) = prefs.edit().putString("saved_home_lon", v.toString()).apply()

    var savedHomeAddress: String
        get() = prefs.getString("saved_home_address", "") ?: ""
        set(v) = prefs.edit().putString("saved_home_address", v.trim()).apply()
}
