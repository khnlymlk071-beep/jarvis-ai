package com.aiassistant.device.core

import android.content.Context
import com.aiassistant.device.data.AppConfig
import com.aiassistant.device.service.JarvisNotificationListener
import com.aiassistant.device.service.RepliableMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Smart auto-responder for incoming Google Chat / WhatsApp / Telegram notifications:
 * 1) Answers questions addressed to the user's bot (e.g. "הבוט של דביר מה השעה" / "ג׳רוויס ...")
 * 2) Answers personal/technical FAQ automatically ("איפה אתה", "מה המייל שלך", "איך קוראים לך", "כמה סוללה")
 * 3) Falls back to MultiProviderClient for open-ended questions directed at the bot.
 * Includes a cooldown per sender to prevent loops.
 */
object FriendAutoResponder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastReplyMs = ConcurrentHashMap<String, Long>()
    private const val COOLDOWN_MS = 12_000L

    fun maybeHandle(context: Context, msg: RepliableMessage) {
        val cfg = AppConfig(context)
        if (!cfg.autoReplyFriendsEnabled) return
        val raw = msg.text.trim()
        if (raw.isBlank()) return

        val senderKey = "${msg.pkg}::${msg.sender.lowercase()}"
        val now = System.currentTimeMillis()
        val prev = lastReplyMs[senderKey] ?: 0L
        if (now - prev < COOLDOWN_MS) return

        val low = raw.lowercase()
        val botCall = low.contains("הבוט של") ||
            low.contains("הבוט") ||
            low.contains("ג׳רוויס") ||
            low.contains("ג'רוויס") ||
            low.contains("גרוויס") ||
            low.contains("jarvis")

        val myName = cfg.ownerName.trim().ifBlank { "דביר" }
        val myEmail = cfg.ownerEmail.trim()

        // 1) Direct FAQ answers (even if bot keyword wasn't repeated)
        val quickAnswer: String? = when {
            low.contains("איך קוראים לך") || low.contains("מה השם שלך") || low.contains("מי אתה") ->
                "קוראים לי $myName."
            low.contains("מה המייל") || low.contains("מייל שלך") || low.contains("אימייל") ->
                if (myEmail.isNotBlank()) "המייל של $myName הוא: $myEmail" else null
            low.contains("איפה אתה") || low.contains("מיקום שלך") || low.contains("היכן אתה") -> {
                val loc = DiagnosticsHelper.getBestLastLocation(context)
                if (loc != null) {
                    val lat = String.format(Locale.US, "%.5f", loc.latitude)
                    val lon = String.format(Locale.US, "%.5f", loc.longitude)
                    "אני כרגע באזור המיקום: https://maps.google.com/?q=$lat,$lon (דיוק ±${loc.accuracy.toInt()} מ׳)"
                } else {
                    "אין לי כרגע נעילת GPS זמינה."
                }
            }
            (low.contains("מה השעה") || low.contains("שעה")) && botCall ->
                "השעה עכשיו ${SimpleDateFormat("HH:mm", Locale("he", "IL")).format(Date())}."
            (low.contains("סוללה") || low.contains("בטריה")) && (botCall || low.contains("כמה")) -> {
                val t = DiagnosticsHelper.snapshot(context)
                if (t.batteryPct >= 0) "ל$myName יש כרגע ${t.batteryPct}% סוללה${if (t.charging) " (בטעינה)" else ""}." else null
            }
            else -> null
        }

        if (quickAnswer != null) {
            lastReplyMs[senderKey] = now
            JarvisNotificationListener.sendReply(context, msg, quickAnswer)
            return
        }

        // 2) Open-ended question explicitly addressed to the bot -> answer via Gemini / Groq / OpenRouter!
        if (botCall) {
            lastReplyMs[senderKey] = now
            scope.launch {
                val prompt = "אתה הבוט האישי של $myName. חבר בשם ${msg.sender} כתב: \"$raw\". " +
                    "ענה ישירות, קצר וטבעי בעברית (משפט אחד או שניים). " +
                    if (myEmail.isNotBlank()) "מייל של $myName: $myEmail." else ""
                val ans = try {
                    MultiProviderClient.ask(cfg, prompt)
                } catch (_: Throwable) {
                    ""
                }.trim()
                if (ans.isNotBlank() && !ans.startsWith("חסר מפתח") && !ans.startsWith("הבקשה נכשלה")) {
                    JarvisNotificationListener.sendReply(context, msg, ans.take(400))
                }
            }
        }
    }
}
