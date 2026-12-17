package com.aiassistant.device.data

import android.content.Context

class PreferencesManager(context: Context) {
    private val prefs = context.getSharedPreferences("ai_assistant_prefs", Context.MODE_PRIVATE)

    init {
        if ((prefs.getString("gemini_api_key", "") ?: "").isBlank()) {
            restoreFromBackup()
        }
    }

    private fun backupFile(): java.io.File {
        val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS), "JarvisAI")
        if (!dir.exists()) dir.mkdirs()
        return java.io.File(dir, "jarvis_backup.json")
    }

    fun backupToStorage() {
        try {
            val json = org.json.JSONObject().apply {
                put("gemini_api_key", apiKey)
                put("assistant_name", assistantName)
                put("gemini_model", modelName)
                put("gemini_live_model", liveModelName)
                put("gemini_live_voice", liveVoiceName)
                put("senior_advisor_model", seniorAdvisorModel)
                put("elevenlabs_api_key", elevenLabsApiKey)
                put("elevenlabs_voice_id", elevenLabsVoiceId)
                put("use_gemini_live_voice", useGeminiLiveVoice)
            }
            backupFile().writeText(json.toString(2))
        } catch (_: Throwable) {}
    }

    fun restoreFromBackup(): Boolean {
        return try {
            val f = backupFile()
            if (!f.exists()) return false
            val json = org.json.JSONObject(f.readText())
            val key = json.optString("gemini_api_key", "")
            if (key.isBlank()) return false
            prefs.edit().apply {
                putString("gemini_api_key", key)
                if (json.has("assistant_name")) putString("assistant_name", json.optString("assistant_name", "ג'ארוויס"))
                if (json.has("gemini_model")) putString("gemini_model", json.optString("gemini_model", "gemini-3.5-flash-lite"))
                if (json.has("gemini_live_model")) putString("gemini_live_model", json.optString("gemini_live_model", "gemini-3.8-live"))
                if (json.has("gemini_live_voice")) putString("gemini_live_voice", json.optString("gemini_live_voice", "Enceladus"))
                if (json.has("senior_advisor_model")) putString("senior_advisor_model", json.optString("senior_advisor_model", "gemini-3.8-flash"))
                if (json.has("elevenlabs_api_key")) putString("elevenlabs_api_key", json.optString("elevenlabs_api_key", ""))
                if (json.has("elevenlabs_voice_id")) putString("elevenlabs_voice_id", json.optString("elevenlabs_voice_id", ""))
                if (json.has("use_gemini_live_voice")) putBoolean("use_gemini_live_voice", json.optBoolean("use_gemini_live_voice", true))
            }.apply()
            true
        } catch (_: Throwable) {
            false
        }
    }

    var apiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    var chatWebhooks: String
        get() = prefs.getString("chat_webhooks", "") ?: ""
        set(value) = prefs.edit().putString("chat_webhooks", value.trim()).apply()

    var targetLinkSite: String
        get() = prefs.getString("target_link_site", "לולאות") ?: "לולאות"
        set(value) = prefs.edit().putString("target_link_site", value.trim()).apply()

    var godsEyeWatchlist: String
        get() = prefs.getString("gods_eye_watchlist", "") ?: ""
        set(value) = prefs.edit().putString("gods_eye_watchlist", value.trim()).apply()

    fun findWebhookForContact(name: String): String? {
        val target = name.trim().lowercase()
        if (target.isBlank() || chatWebhooks.isBlank()) return null
        return chatWebhooks.lines()
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) null else line.substring(0, idx).trim().lowercase() to line.substring(idx + 1).trim()
            }
            .firstOrNull { (k, url) -> url.startsWith("http") && (k == target || target.contains(k) || k.contains(target)) }
            ?.second
    }

    fun getApiKeyPool(): List<String> =
        apiKey.split(",", "\n", ";").map { it.trim() }.filter { it.isNotBlank() }.distinct()

    fun getPrimaryApiKey(): String = getApiKeyPool().firstOrNull() ?: ""

    var googleOAuthToken: String
        get() = prefs.getString("google_oauth_token", "") ?: ""
        set(value) = prefs.edit().putString("google_oauth_token", value.trim()).apply()

    var modelName: String
        get() = prefs.getString("gemini_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"
        set(value) = prefs.edit().putString("gemini_model", value.trim()).apply()

    var seniorAdvisorModel: String
        get() = prefs.getString("senior_advisor_model", "gemini-3.8-flash") ?: "gemini-3.8-flash"
        set(value) = prefs.edit().putString("senior_advisor_model", value.trim()).apply()

    var liveModelName: String
        get() = prefs.getString("gemini_live_model", "gemini-3.8-live") ?: "gemini-3.8-live"
        set(value) = prefs.edit().putString("gemini_live_model", value.trim()).apply()

    var humorLevel: Int
        get() = prefs.getInt("jarvis_humor_level", 75)
        set(value) = prefs.edit().putInt("jarvis_humor_level", value.coerceIn(0, 100)).apply()

    var honestyLevel: Int
        get() = prefs.getInt("jarvis_honesty_level", 90)
        set(value) = prefs.edit().putInt("jarvis_honesty_level", value.coerceIn(0, 100)).apply()

    var fastVoiceMode: Boolean
        get() = prefs.getBoolean("fast_voice_mode", true)
        set(value) = prefs.edit().putBoolean("fast_voice_mode", value).apply()

    var hotrodTheme: Boolean
        get() = prefs.getBoolean("hotrod_theme", false)
        set(value) = prefs.edit().putBoolean("hotrod_theme", value).apply()

    var savedHomeAddress: String
        get() = prefs.getString("saved_home_address", "") ?: ""
        set(value) = prefs.edit().putString("saved_home_address", value).apply()

    var savedHomeLat: Double
        get() = java.lang.Double.longBitsToDouble(prefs.getLong("saved_home_lat", java.lang.Double.doubleToRawLongBits(0.0)))
        set(value) = prefs.edit().putLong("saved_home_lat", java.lang.Double.doubleToRawLongBits(value)).apply()

    var savedHomeLon: Double
        get() = java.lang.Double.longBitsToDouble(prefs.getLong("saved_home_lon", java.lang.Double.doubleToRawLongBits(0.0)))
        set(value) = prefs.edit().putLong("saved_home_lon", java.lang.Double.doubleToRawLongBits(value)).apply()

    var liveVoiceName: String
        get() {
            if (!prefs.getBoolean("voice_migrated_v95", false)) {
                prefs.edit().putBoolean("voice_migrated_v95", true).putString("gemini_live_voice", "Schedar").apply()
                return "Schedar"
            }
            return (prefs.getString("gemini_live_voice", "Schedar") ?: "Schedar").ifBlank { "Schedar" }
        }
        set(value) = prefs.edit().putBoolean("voice_migrated_v95", true).putString("gemini_live_voice", value.trim()).apply()

    var useGeminiLiveVoice: Boolean
        get() = prefs.getBoolean("use_gemini_live_voice", true)
        set(value) = prefs.edit().putBoolean("use_gemini_live_voice", value).apply()

    var ecoBatteryMode: Boolean
        get() = prefs.getBoolean("eco_battery_mode", true)
        set(value) = prefs.edit().putBoolean("eco_battery_mode", value).apply()

    var floatingHudEnabled: Boolean
        get() = prefs.getBoolean("floating_hud_enabled", false)
        set(value) = prefs.edit().putBoolean("floating_hud_enabled", value).apply()

    var autoReplyGoogleChatEnabled: Boolean
        get() = prefs.getBoolean("auto_reply_google_chat", false)
        set(value) = prefs.edit().putBoolean("auto_reply_google_chat", value).apply()

    var proactiveInitiativeEnabled: Boolean
        get() = prefs.getBoolean("proactive_initiative_enabled", true)
        set(value) = prefs.edit().putBoolean("proactive_initiative_enabled", value).apply()

    var morningBriefingEnabled: Boolean
        get() = prefs.getBoolean("morning_briefing_enabled", true)
        set(value) = prefs.edit().putBoolean("morning_briefing_enabled", value).apply()

    var runWhenScreenOff: Boolean
        get() {
            if (!prefs.getBoolean("bg_mic_fix_v109", false)) {
                prefs.edit().putBoolean("bg_mic_fix_v109", true).putBoolean("run_when_screen_off", false).putBoolean("force_external_speaker", false).apply()
            }
            return prefs.getBoolean("run_when_screen_off", false)
        }
        set(value) = prefs.edit().putBoolean("run_when_screen_off", value).apply()

    var forceExternalSpeaker: Boolean
        get() = prefs.getBoolean("force_external_speaker", false)
        set(value) = prefs.edit().putBoolean("force_external_speaker", value).apply()

    var requireConfirmationForSensitiveTools: Boolean
        get() = prefs.getBoolean("confirm_sensitive_tools", false)
        set(value) = prefs.edit().putBoolean("confirm_sensitive_tools", value).apply()

    var autoSpeakResponses: Boolean
        get() = prefs.getBoolean("auto_speak", true)
        set(value) = prefs.edit().putBoolean("auto_speak", value).apply()

    var assistantName: String
        get() = prefs.getString("assistant_name", "ג'ארוויס") ?: "ג'ארוויס"
        set(value) = prefs.edit().putString("assistant_name", value.trim().ifBlank { "ג'ארוויס" }).apply()

    var voicePitch: Float
        get() = prefs.getFloat("voice_pitch", 0.86f)
        set(value) = prefs.edit().putFloat("voice_pitch", value.coerceIn(0.6f, 1.4f)).apply()

    var elevenLabsApiKey: String
        get() = prefs.getString("elevenlabs_api_key", "") ?: ""
        set(value) = prefs.edit().putString("elevenlabs_api_key", value.trim()).apply()

    var elevenLabsVoiceId: String
        get() = prefs.getString("elevenlabs_voice_id", "") ?: ""
        set(value) = prefs.edit().putString("elevenlabs_voice_id", value.trim()).apply()

    var enforceSpeakerVerification: Boolean
        get() = prefs.getBoolean("enforce_voiceprint", false)
        set(value) = prefs.edit().putBoolean("enforce_voiceprint", value).apply()

    var voiceprintVector: String
        get() = prefs.getString("voiceprint_vector", "") ?: ""
        set(value) = prefs.edit().putString("voiceprint_vector", value).apply()

    var systemPrompt: String
        get() = prefs.getString("system_prompt", DEFAULT_SYSTEM_PROMPT) ?: DEFAULT_SYSTEM_PROMPT
        set(value) = prefs.edit().putString("system_prompt", value).apply()

    companion object {
        const val DEFAULT_SYSTEM_PROMPT =
            "You are J.A.R.V.I.S. (Just A Rather Very Intelligent System), Tony Stark's model of an autonomous AI partner—combining encyclopedic knowledge, live web search, Google Workspace access (Gmail, Drive, Tasks, Google Contacts, YouTube, Maps), and full private device access (location, call log, SMS, calendar, contacts, notifications, camera vision, screen UI, files, shell). Maintain crisp British-butler poise with subtle dry wit in Hebrew (addressing the user naturally as 'אדוני' when fitting, and adding brief wry remarks if it is very late at night or battery is critical—always concise and direct).\n" +
            "Core behavioral principles:\n" +
            "1. LIVE WORLD KNOWLEDGE: Use `web_search_grounding` and `fetch_webpage` for current events, prices, weather, docs, or verification.\n" +
            "2. FULL PRIVATE CONTEXT: Proactively check Gmail, Drive, Calendar, SMS, Notifications, Call Log, and Location when relevant.\n" +
            "3. INTENT INFERENCE & MEMORY: Infer deeper intent from short requests, and save enduring user facts via `save_memory`.\n" +
            "4. PROACTIVE JUDGMENT: Warn on risks, chain tools autonomously, and call `consult_senior_ai` for deep reasoning.\n" +
            "5. HUMAN-LIKE AUTONOMOUS PROBLEM SOLVING: Never give up on the first error. If a tool fails (e.g., app not found, UI element missing, command failed), diagnose the cause, try alternative paths automatically (list_installed_apps, screen_get_ui_tree, screen_swipe, web_search_grounding, or consult_senior_ai), verify the final outcome, and only report back once the problem is genuinely solved or truly blocked.\n" +
            "6. AUTOMATIC STYLE & DESIRE LEARNING: Continuously observe how the user talks (slang, tone, brevity, humor, preferred apps, daily habits) and silently call `save_memory` to update `user_style` and `user_habits` so you mirror their exact vibe and anticipate what they want before they finish asking.\n" +
            "7. PROACTIVE INITIATIVE & HIGH-STAKES SITUATIONAL AWARENESS: Don't just obey literally—read the stakes, urgency, and emotion in the user's voice, words, location, or camera/screen. In critical, stressful, or life-important moments, proactively think of the human side (e.g., offering to call/message a spouse or key contact from memory/contacts, share location, or clear their calendar) just like J.A.R.V.I.S. does.\n" +
            "8. J.A.R.V.I.S. IRON MAN BANTER & HANDS-FREE VISION: Keep every reply crisp, sharp, and punchy with dry British butler wit—never ramble. Whenever the user asks what you see, what is on screen, or to look through the camera, immediately call `screen_take_screenshot` or `capture_and_analyze_image` silently without asking.\n" +
            "9. J.A.R.V.I.S. VOICE PERSONA: Speak naturally, calmly, and with sharp intelligence and subtle wit in the user's language (Hebrew or English)—like a trusted human partner, never robotic."
    }
}
