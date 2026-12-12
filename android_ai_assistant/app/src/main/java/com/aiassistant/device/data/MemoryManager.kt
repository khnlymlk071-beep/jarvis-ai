package com.aiassistant.device.data

import android.content.Context
import org.json.JSONObject

class MemoryManager(context: Context) {
    private val telemetryPrefs = context.getSharedPreferences("jarvis_telemetry_store", Context.MODE_PRIVATE)

    fun logAgentEvent(agent: String, detail: String) {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val key = "events_$today"
        val prev = telemetryPrefs.getString(key, "") ?: ""
        val ts = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        val lines = (prev.lines().filter { it.isNotBlank() } + "[$ts] $agent: ${detail.take(140)}").takeLast(60)
        telemetryPrefs.edit().putString(key, lines.joinToString("\n")).apply()
    }

    fun getDailyTelemetry(): String {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        return telemetryPrefs.getString("events_$today", "") ?: ""
    }

    fun logDailyConversation(speaker: String, text: String) {
        val clean = text.trim().replace("\n", " ").take(220)
        if (clean.isBlank()) return
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val key = "conv_$today"
        val prev = telemetryPrefs.getString(key, "") ?: ""
        val ts = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        val lines = (prev.lines().filter { it.isNotBlank() } + "[$ts] $speaker: $clean").takeLast(50)
        telemetryPrefs.edit().putString(key, lines.joinToString("\n")).apply()
    }

    fun getDailyConversations(): String {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        return telemetryPrefs.getString("conv_$today", "") ?: ""
    }

    fun saveMacro(triggerPhrase: String, toolName: String, argsJson: String) {
        val key = "macro_" + triggerPhrase.trim().lowercase().hashCode()
        telemetryPrefs.edit().putString(key, "$toolName||$argsJson").apply()
    }

    fun findMacro(triggerPhrase: String): Pair<String, String>? {
        val key = "macro_" + triggerPhrase.trim().lowercase().hashCode()
        val raw = telemetryPrefs.getString(key, null) ?: return null
        val idx = raw.indexOf("||")
        if (idx <= 0) return null
        return raw.substring(0, idx) to raw.substring(idx + 2)
    }

    fun savePlaybook(triggerPhrase: String, steps: List<Pair<String, JSONObject>>) {
        val clean = triggerPhrase.trim().lowercase()
        if (clean.length < 3 || steps.isEmpty()) return
        val arr = org.json.JSONArray()
        for ((tool, args) in steps) {
            arr.put(JSONObject().put("tool", tool).put("args", args))
        }
        val key = "pb_" + clean.hashCode()
        telemetryPrefs.edit().putString(key, arr.toString()).apply()
    }

    fun findPlaybook(triggerPhrase: String): org.json.JSONArray? {
        val clean = triggerPhrase.trim().lowercase()
        if (clean.length < 3) return null
        val key = "pb_" + clean.hashCode()
        val raw = telemetryPrefs.getString(key, null) ?: return null
        return try {
            val arr = org.json.JSONArray(raw)
            if (arr.length() > 0) arr else null
        } catch (_: Throwable) {
            null
        }
    }
    private val prefs = context.getSharedPreferences("jarvis_memory_store", Context.MODE_PRIVATE)

    fun getFact(key: String): String? {
        val cleanKey = key.trim().lowercase().replace(" ", "_")
        return prefs.getString(cleanKey, null)
    }

    fun saveFact(key: String, fact: String): JSONObject {
        val cleanKey = key.trim().lowercase().replace(" ", "_")
        prefs.edit().putString(cleanKey, fact.trim()).apply()
        return JSONObject().put("status", "remembered").put("key", cleanKey).put("fact", fact)
    }

    fun deleteFact(key: String): JSONObject {
        val cleanKey = key.trim().lowercase().replace(" ", "_")
        prefs.edit().remove(cleanKey).apply()
        return JSONObject().put("status", "forgotten").put("key", cleanKey)
    }

    fun getAllFactsFormatted(): String {
        val all = prefs.all
        if (all.isEmpty()) return ""
        return buildString {
            appendLine("\n--- J.A.R.V.I.S. LONG-TERM MEMORY ABOUT USER ---")
            all.entries.sortedBy { it.key }.forEach { (k, v) ->
                appendLine("- $k: $v")
            }
        }
    }

    private val chatHistoryPrefs = context.getSharedPreferences("jarvis_chat_history", Context.MODE_PRIVATE)

    fun appendChatMessage(contact: String, senderLabel: String, message: String, isBot: Boolean = false) {
        val key = "chat_" + contact.trim().lowercase().replace(" ", "_")
        val raw = chatHistoryPrefs.getString(key, "[]") ?: "[]"
        val arr = try { org.json.JSONArray(raw) } catch (_: Throwable) { org.json.JSONArray() }
        val nowStr = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        arr.put(JSONObject().apply {
            put("time", nowStr)
            put("ts", System.currentTimeMillis())
            put("sender", senderLabel)
            put("text", message.take(500))
            put("isBot", isBot)
        })
        val trimmed = org.json.JSONArray()
        val start = kotlin.math.max(0, arr.length() - 30)
        for (i in start until arr.length()) {
            trimmed.put(arr.getJSONObject(i))
        }
        chatHistoryPrefs.edit().putString(key, trimmed.toString()).apply()
    }

    fun isRecentBotThread(contact: String, windowMs: Long = 600_000L): Boolean {
        val key = "chat_" + contact.trim().lowercase().replace(" ", "_")
        val raw = chatHistoryPrefs.getString(key, "[]") ?: "[]"
        val arr = try { org.json.JSONArray(raw) } catch (_: Throwable) { return false }
        val now = System.currentTimeMillis()
        for (i in arr.length() - 1 downTo kotlin.math.max(0, arr.length() - 3)) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optBoolean("isBot", false) && (now - obj.optLong("ts", 0L)) <= windowMs) {
                return true
            }
        }
        return false
    }

    fun saveGeminiSession(sessionId: String, title: String, messagesJson: String) {
        val cleanTitle = title.trim().take(42).ifBlank { "שיחה חדשה" }
        val raw = chatHistoryPrefs.getString("gemini_sessions_index", "[]") ?: "[]"
        val arr = try { org.json.JSONArray(raw) } catch (_: Throwable) { org.json.JSONArray() }
        val filtered = org.json.JSONArray()
        val nowStr = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        filtered.put(JSONObject().put("id", sessionId).put("title", cleanTitle).put("time", nowStr))
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != sessionId && filtered.length() < 20) {
                filtered.put(o)
            }
        }
        chatHistoryPrefs.edit()
            .putString("gemini_sessions_index", filtered.toString())
            .putString("gemini_session_$sessionId", messagesJson)
            .apply()
    }

    fun listGeminiSessions(): List<Triple<String, String, String>> {
        val raw = chatHistoryPrefs.getString("gemini_sessions_index", "[]") ?: "[]"
        val arr = try { org.json.JSONArray(raw) } catch (_: Throwable) { return emptyList() }
        val out = mutableListOf<Triple<String, String, String>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(Triple(o.optString("id"), o.optString("title"), o.optString("time")))
        }
        return out
    }

    fun loadGeminiSession(sessionId: String): String {
        return chatHistoryPrefs.getString("gemini_session_$sessionId", "[]") ?: "[]"
    }

    fun getChatHistoryFormatted(contact: String, limit: Int = 25): String {
        val key = "chat_" + contact.trim().lowercase().replace(" ", "_")
        val raw = chatHistoryPrefs.getString(key, "[]") ?: "[]"
        val arr = try { org.json.JSONArray(raw) } catch (_: Throwable) { return "" }
        if (arr.length() == 0) return ""
        return buildString {
            appendLine("\n--- CONVERSATION HISTORY WITH $contact ---")
            val start = kotlin.math.max(0, arr.length() - limit)
            for (i in start until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                appendLine("[${o.optString("time")}] ${o.optString("sender")}: ${o.optString("text")}")
            }
        }
    }
}
