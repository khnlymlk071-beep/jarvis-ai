package com.aiassistant.device.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.aiassistant.device.service.JarvisNotificationListener

/**
 * Smart Siri-style silent background action engine (0 apps opened):
 * - Understands natural Hebrew commands WITH or WITHOUT colons:
 *   "תשאל את רז איפה אתה", "תגיד לרז שאני בדרך", "שלח הודעה לרז לילה טוב", "ענה לו תודה".
 * - Rewrites the message body naturally ("תשאל את רז מתי אתה מגיע" -> "מתי אתה מגיע?").
 * - Checks active notifications & cached Google Chat / WhatsApp / Telegram RemoteInput pipes FIRST.
 * - Falls back silently to SmsManager + Contacts lookup if no chat pipe exists.
 */
object SilentActionEngine {

    private val VERB_PREFIXES = listOf(
        "שלח הודעה ל", "תשלח הודעה ל",
        "שלח הודעת טקסט ל", "תשלח הודעת טקסט ל",
        "שלח סמס ל", "תשלח סמס ל",
        "שלח sms ל", "תשלח sms ל",
        "שלח ל", "תשלח ל",
        "תגיד ל", "תאמר ל", "אמור ל", "הגד ל",
        "תודיע ל", "תעדכן את ", "עדכן את ",
        "תשאל את ", "שאל את ",
        "תברר אצל ", "ברר אצל ",
        "תענה ל", "ענה ל", "תשיב ל", "השב ל"
    )

    fun tryHandle(context: Context, raw: String): String? {
        val text = raw.trim()
        val low = text.lowercase()

        // 1) Read unread + cached pipe summary
        if (low.contains("מה שלחו") || low.contains("הודעות חדשות") || low.contains("הקרא הודעות") || low == "הודעות" || low == "צינורות") {
            return if (!JarvisNotificationListener.isEnabled(context)) {
                "כדי לקרוא ולהשיב להודעות ב-Google Chat / וואטסאפ בשקט, הפעל את ״גישה להתראות״ בהגדרות ג׳רוויס."
            } else {
                JarvisNotificationListener.summary()
            }
        }

        // 2) Direct reply to latest ("ענה לו: תודה" or "ענה לו תודה")
        val latestReply = Regex("^(?:ענה|תענה|תשיב|השב)\\s+(?:לו|לה|להודעה)\\s*[:\\-,]?\\s*(.+)$").find(text)
        if (latestReply != null) {
            val cleanBody = polishOutgoingText(latestReply.groupValues[1], isQuestion = false)
            if (cleanBody.isNotBlank()) {
                return JarvisNotificationListener.replyToSenderOrLatest(context, null, cleanBody)
            }
        }

        // 3) Explicit colon/dash pattern: "שלח לרז: לילה טוב" / "תשאל את רז: מה נשמע"
        val colonMatch = Regex("^(?:שלח|תשלח|תגיד|תאמר|תודיע|תשאל|שאל|ענה|תענה|תשיב|השב)(?:\\s+(?:סמס|sms|הודעה|הודעת\\s+טקסט))?\\s+(?:את\\s+|ל-|ל)?\\s*([^:\\-]+)\\s*[:\\-]\\s*(.+)$", RegexOption.IGNORE_CASE).find(text)
        if (colonMatch != null) {
            val verbPart = text.substringBefore(colonMatch.groupValues[1]).lowercase()
            val isQ = verbPart.contains("שאל") || verbPart.contains("ברר")
            val isSmsForced = verbPart.contains("סמס") || verbPart.contains("sms")
            val target = colonMatch.groupValues[1].trim().removePrefix("-").trim()
            val body = polishOutgoingText(colonMatch.groupValues[2], isQuestion = isQ)
            if (target.isNotBlank() && body.isNotBlank()) {
                return dispatchMessage(context, target, body, isSmsForced)
            }
        }

        // 4) Natural Hebrew speech WITHOUT colon: "תשאל את רז מתי אתה מגיע" / "תגיד לרז שאני בדרך" / "שלח לרז לילה טוב"
        for (prefix in VERB_PREFIXES) {
            if (low.startsWith(prefix)) {
                val rest = text.substring(prefix.length).trim().removePrefix("-").trim()
                if (rest.isBlank()) return null
                val isQ = prefix.contains("שאל") || prefix.contains("ברר")
                val isSmsForced = prefix.contains("סמס") || prefix.contains("sms")

                val (target, rawBody) = splitTargetAndBody(context, rest) ?: return null
                val body = polishOutgoingText(rawBody, isQuestion = isQ)
                if (target.isNotBlank() && body.isNotBlank()) {
                    return dispatchMessage(context, target, body, isSmsForced)
                }
            }
        }

        return null
    }

    /**
     * Tries to split "<recipient> <message>" smartly by checking:
     * 1) Cached / active notification sender names (Google Chat, WhatsApp, Telegram, SMS).
     * 2) Contacts names if permission granted.
     * 3) Fallback: first word is the recipient (e.g. "רז מתי אתה מגיע").
     */
    private fun splitTargetAndBody(context: Context, rest: String): Pair<String, String>? {
        val restLow = rest.lowercase()

        // Match known live/cached notification senders first (longest match wins)
        val knownSenders = (JarvisNotificationListener.messages.map { it.sender } +
            JarvisNotificationListener.cachedPipes.values.map { it.sender })
            .distinct()
            .sortedByDescending { it.length }

        for (s in knownSenders) {
            val sLow = s.trim().lowercase()
            if (sLow.isNotBlank() && restLow.startsWith(sLow) && rest.length > s.length) {
                return s to rest.substring(s.length).trim()
            }
            val firstWord = sLow.substringBefore(" ")
            if (firstWord.length >= 2 && restLow.startsWith("$firstWord ") && rest.length > firstWord.length + 1) {
                return firstWord to rest.substring(firstWord.length).trim()
            }
        }

        // Match phone number prefix
        val phoneLead = Regex("^(\\+?[0-9][0-9\\-]{6,14})\\s+(.+)$").find(rest)
        if (phoneLead != null) {
            return phoneLead.groupValues[1].trim() to phoneLead.groupValues[2].trim()
        }

        // Fallback: split on first space (e.g., "רז לילה טוב" -> target="רז", body="לילה טוב")
        val spaceIdx = rest.indexOf(' ')
        if (spaceIdx <= 0) return null
        val target = rest.substring(0, spaceIdx).trim()
        val body = rest.substring(spaceIdx + 1).trim()
        if (target.isBlank() || body.isBlank()) return null
        return target to body
    }

    /**
     * Converts indirect Hebrew phrasing into a natural direct message:
     * - "תגיד לרז שאני בדרך" -> "אני בדרך"
     * - "תשאל את רז אם הוא מגיע" -> "אתה מגיע?"
     * - "תשאל את רז מתי הוא בא" -> "מתי אתה בא?"
     * - "תשאל את רז מה נשמע" -> "מה נשמע?"
     */
    private fun polishOutgoingText(rawBody: String, isQuestion: Boolean): String {
        var b = rawBody.trim().trim { ch -> ch == '\u0022' || ch == '\u05F4' || ch == '\u0027' }
        // Strip leading Hebrew "ש" ("שאני בדרך" -> "אני בדרך")
        if (b.startsWith("שאני ")) b = "אני " + b.removePrefix("שאני ")
        else if (b.startsWith("שאנחנו ")) b = "אנחנו " + b.removePrefix("שאנחנו ")
        else if (b.startsWith("שאפשר ")) b = "אפשר " + b.removePrefix("שאפשר ")
        else if (b.startsWith("שצריך ")) b = "צריך " + b.removePrefix("שצריך ")
        else if (b.startsWith("שכדאי ")) b = "כדאי " + b.removePrefix("שכדאי ")
        else if (b.startsWith("שה")) b = "ה" + b.removePrefix("שה")

        if (isQuestion) {
            if (b.startsWith("אם ")) b = b.removePrefix("אם ").trim()
            if (b.startsWith("האם ")) b = b.removePrefix("האם ").trim()
            // Light 3rd-person -> 2nd-person rewrite for natural Hebrew questions
            b = b.replace(Regex("\\bהוא\\b"), "אתה")
                .replace(Regex("\\bהיא\\b"), "את")
                .replace(Regex("\\bשלו\\b"), "שלך")
                .replace(Regex("\\bשלה\\b"), "שלך")
            if (!b.endsWith("?") && !b.endsWith("!")) {
                b = "$b?"
            }
        }
        return b.trim()
    }

    private fun dispatchMessage(context: Context, targetRaw: String, body: String, forceSms: Boolean): String {
        // 1) Try active or cached RemoteInput pipe first (Google Chat / WhatsApp / Telegram / SMS) — 0 apps opened!
        if (!forceSms && !looksLikePhone(targetRaw)) {
            if (JarvisNotificationListener.isEnabled(context)) {
                val found = JarvisNotificationListener.findBestTarget(targetRaw)
                if (found != null) {
                    val (existing, fromCache) = found
                    val ok = JarvisNotificationListener.sendReply(context, existing, body)
                    val via = if (fromCache) "צינור שמור" else "התראה פעילה"
                    return if (ok) {
                        "נשלח בשקט ל${existing.sender} (${existing.appLabel} • $via): \"$body\""
                    } else {
                        "הצינור של ${existing.sender} (${existing.appLabel}) פג תוקף — נסה שוב כשתגיע ממנו הודעה חדשה."
                    }
                }
            }
        }

        // 2) Fallback: Silent background SMS via SmsManager
        return sendSilentSms(context, targetRaw, body)
    }

    private fun looksLikePhone(s: String): Boolean {
        val digits = s.filter { it.isDigit() }
        return digits.length >= 7 && s.all { it.isDigit() || it == '+' || it == '-' || it == ' ' }
    }

    private fun resolvePhone(context: Context, nameOrNumber: String): Pair<String, String>? {
        val clean = nameOrNumber.trim()
        if (looksLikePhone(clean)) {
            return clean to clean.filter { it.isDigit() || it == '+' }
        }
        val hasContacts = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (!hasContacts) return null
        val cursor = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$clean%"),
            null
        ) ?: return null
        cursor.use {
            if (it.moveToFirst()) {
                val n = it.getString(0) ?: clean
                val num = it.getString(1) ?: return null
                return n to num
            }
        }
        return null
    }

    private fun sendSilentSms(context: Context, target: String, body: String): String {
        val hasSms = ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        if (!hasSms) {
            return "לא נמצא צינור שמור מ-Google Chat/וואטסאפ ל״$target״, וחסרה הרשאת SMS לשליחת גיבוי."
        }
        val resolved = resolvePhone(context, target)
            ?: return "לא נמצא צינור שמור מ-Google Chat/וואטסאפ או מספר טלפון עבור ״$target״."
        val (displayName, phone) = resolved
        return try {
            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(body)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(phone, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(phone, null, body, null, null)
            }
            "נשלח SMS שקט ל$displayName ($phone): \"$body\""
        } catch (t: Throwable) {
            "שליחת SMS נכשלה: ${t.message ?: "שגיאה"}"
        }
    }
}
