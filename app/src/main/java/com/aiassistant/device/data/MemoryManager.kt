package com.aiassistant.device.data

import android.content.Context
import org.json.JSONObject

class MemoryManager(context: Context) {
    private val telemetryPrefs = context.getSharedPreferences("jarvis_telemetry_store", Context.MODE_PRIVATE)

    fun logAgentEvent(agent: String, detail: String) {
        val prev = telemetryPrefs.getString("events", "") ?: ""
        val ts = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        val lines = (prev.lines().filter { it.isNotBlank() } + "[$ts] $agent: ${detail.take(140)}").takeLast(30)
        telemetryPrefs.edit().putString("events", lines.joinToString("\n")).apply()
    }

    fun getDailyTelemetry(): String = telemetryPrefs.getString("events", "") ?: ""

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
    private val prefs = context.getSharedPreferences("jarvis_memory_store", Context.MODE_PRIVATE)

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
}
