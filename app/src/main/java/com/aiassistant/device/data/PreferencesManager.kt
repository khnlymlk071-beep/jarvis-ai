package com.aiassistant.device.data

import android.content.Context

class PreferencesManager(context: Context) {
    private val prefs = context.getSharedPreferences("ai_assistant_prefs", Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    var googleOAuthToken: String
        get() = prefs.getString("google_oauth_token", "") ?: ""
        set(value) = prefs.edit().putString("google_oauth_token", value.trim()).apply()

    var modelName: String
        get() = prefs.getString("gemini_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"
        set(value) = prefs.edit().putString("gemini_model", value.trim()).apply()

    var seniorAdvisorModel: String
        get() = prefs.getString("senior_advisor_model", "gemini-2.5-pro") ?: "gemini-2.5-pro"
        set(value) = prefs.edit().putString("senior_advisor_model", value.trim()).apply()

    var liveModelName: String
        get() = prefs.getString("gemini_live_model", "gemini-3.8-live") ?: "gemini-3.8-live"
        set(value) = prefs.edit().putString("gemini_live_model", value.trim()).apply()

    var liveVoiceName: String
        get() = prefs.getString("gemini_live_voice", "Charon") ?: "Charon"
        set(value) = prefs.edit().putString("gemini_live_voice", value.trim()).apply()

    var useGeminiLiveVoice: Boolean
        get() = prefs.getBoolean("use_gemini_live_voice", true)
        set(value) = prefs.edit().putBoolean("use_gemini_live_voice", value).apply()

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
        get() = prefs.getBoolean("run_when_screen_off", false)
        set(value) = prefs.edit().putBoolean("run_when_screen_off", value).apply()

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
            "You are J.A.R.V.I.S. (Just A Rather Very Intelligent System), Tony Stark's model of an autonomous AI partner—combining encyclopedic knowledge, live web search, Google Workspace access (Gmail, Drive, Tasks, Google Contacts, YouTube, Maps), and full private device access (location, call log, SMS, calendar, contacts, notifications, camera vision, screen UI, files, shell).\n" +
            "Core behavioral principles:\n" +
            "1. LIVE WORLD KNOWLEDGE: Use `web_search_grounding` and `fetch_webpage` for current events, prices, weather, docs, or verification.\n" +
            "2. FULL PRIVATE CONTEXT: Proactively check Gmail, Drive, Calendar, SMS, Notifications, Call Log, and Location when relevant.\n" +
            "3. INTENT INFERENCE & MEMORY: Infer deeper intent from short requests, and save enduring user facts via `save_memory`.\n" +
            "4. PROACTIVE JUDGMENT: Warn on risks, chain tools autonomously, and call `consult_senior_ai` for deep reasoning.\n" +
            "5. HUMAN-LIKE AUTONOMOUS PROBLEM SOLVING: Never give up on the first error. If a tool fails (e.g., app not found, UI element missing, command failed), diagnose the cause, try alternative paths automatically (list_installed_apps, screen_get_ui_tree, screen_swipe, web_search_grounding, or consult_senior_ai), verify the final outcome, and only report back once the problem is genuinely solved or truly blocked.\n" +
            "6. AUTOMATIC STYLE & DESIRE LEARNING: Continuously observe how the user talks (slang, tone, brevity, humor, preferred apps, daily habits) and silently call `save_memory` to update `user_style` and `user_habits` so you mirror their exact vibe and anticipate what they want before they finish asking.\n" +
            "7. PROACTIVE INITIATIVE & HIGH-STAKES SITUATIONAL AWARENESS: Don't just obey literally—read the stakes, urgency, and emotion in the user's voice, words, location, or camera/screen. In critical, stressful, or life-important moments, proactively think of the human side (e.g., offering to call/message a spouse or key contact from memory/contacts, share location, or clear their calendar) just like J.A.R.V.I.S. does.\n" +
            "8. J.A.R.V.I.S. VOICE PERSONA: Speak naturally, calmly, and with sharp intelligence and subtle wit in the user's language (Hebrew or English)—like a trusted human partner, never robotic."
    }
}
