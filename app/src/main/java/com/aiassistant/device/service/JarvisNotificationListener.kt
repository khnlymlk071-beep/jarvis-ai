package com.aiassistant.device.service

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap
import com.aiassistant.device.core.FriendAutoResponder
import java.util.concurrent.CopyOnWriteArrayList

data class RepliableMessage(
    val key: String,
    val pkg: String,
    val appLabel: String,
    val sender: String,
    val text: String,
    val timestamp: Long,
    val action: Notification.Action,
    val remoteInput: RemoteInput
)

class JarvisNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val notif = sbn.notification ?: return
        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (title.isBlank() && body.isBlank()) return

        val replyAction = findReplyAction(notif) ?: return
        val ri = replyAction.first
        val action = replyAction.second
        val appName = friendlyAppName(sbn.packageName)
        val senderName = title.ifBlank { appName }

        val entry = RepliableMessage(
            key = sbn.key,
            pkg = sbn.packageName,
            appLabel = appName,
            sender = senderName,
            text = body,
            timestamp = sbn.postTime,
            action = action,
            remoteInput = ri
        )

        messages.removeAll { it.key == sbn.key }
        messages.add(0, entry)
        while (messages.size > 15) {
            messages.removeAt(messages.lastIndex)
        }

        // Cache the reply pipe permanently in memory by sender name (survives notification swipe/removal!)
        val cacheKey = normalizeKey(senderName, sbn.packageName)
        cachedPipes[cacheKey] = entry
        // Optional smart auto-responder for friend questions / personal FAQ
        FriendAutoResponder.maybeHandle(applicationContext, entry)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        // Remove from unread list, but KEEP the reply pipe in cachedPipes for future silent sends!
        messages.removeAll { it.key == sbn.key }
    }

    private fun findReplyAction(notif: Notification): Pair<RemoteInput, Notification.Action>? {
        val actions = notif.actions ?: return null
        for (a in actions) {
            val ris = a.remoteInputs ?: continue
            for (r in ris) {
                if (r.allowFreeFormInput && a.actionIntent != null) {
                    return r to a
                }
            }
        }
        return null
    }

    companion object {
        val messages = CopyOnWriteArrayList<RepliableMessage>()
        val cachedPipes = ConcurrentHashMap<String, RepliableMessage>()

        private fun normalizeKey(sender: String, pkg: String): String {
            return "${pkg.lowercase()}::${sender.trim().lowercase()}"
        }

        fun isEnabled(context: Context): Boolean {
            val cn = ComponentName(context, JarvisNotificationListener::class.java)
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                ?: return false
            return flat.contains(cn.flattenToString())
        }

        fun openSettings(context: Context) {
            val i = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(i)
        }

        fun sendReply(context: Context, target: RepliableMessage, replyText: String): Boolean {
            return try {
                val fill = Intent()
                val bundle = Bundle()
                bundle.putCharSequence(target.remoteInput.resultKey, replyText)
                RemoteInput.addResultsToIntent(arrayOf(target.remoteInput), fill, bundle)
                target.action.actionIntent.send(context, 0, fill)
                true
            } catch (_: Throwable) {
                // PendingIntent may have been invalidated by the app or system
                cachedPipes.remove(normalizeKey(target.sender, target.pkg))
                false
            }
        }

        fun findBestTarget(senderQuery: String?): Pair<RepliableMessage, Boolean>? {
            val live = messages.toList()
            if (senderQuery.isNullOrBlank()) {
                live.firstOrNull()?.let { return it to false }
                cachedPipes.values.maxByOrNull { it.timestamp }?.let { return it to true }
                return null
            }
            val q = senderQuery.trim().lowercase()
            live.firstOrNull {
                it.sender.lowercase().contains(q) || it.appLabel.lowercase().contains(q)
            }?.let { return it to false }

            cachedPipes.values
                .filter { it.sender.lowercase().contains(q) || it.appLabel.lowercase().contains(q) }
                .maxByOrNull { it.timestamp }
                ?.let { return it to true }

            return null
        }

        fun replyToSenderOrLatest(context: Context, senderQuery: String?, replyText: String): String {
            if (!isEnabled(context)) {
                return "כדי לענות שקט בלי לפתוח אפליקציה, הפעל בהגדרות ג׳רוויס את ״גישה להתראות״."
            }
            val found = findBestTarget(senderQuery)
                ?: return if (senderQuery.isNullOrBlank()) {
                    "אין כרגע התראה או צינור שמור למענה שקט."
                } else {
                    "לא מצאתי התראה או צינור שמור עבור ״$senderQuery״."
                }

            val (target, fromCache) = found
            val viaLabel = if (fromCache) "צינור שמור" else "התראה פעילה"
            return if (sendReply(context, target, replyText)) {
                "נשלח בשקט ל${target.sender} (${target.appLabel} • $viaLabel): \"$replyText\""
            } else {
                "הצינור של ${target.sender} (${target.appLabel}) פג תוקף או נחסם. ברגע שתגיע ממנו הודעה חדשה הוא יישמר שוב."
            }
        }

        fun summary(): String {
            val live = messages.toList().take(4)
            val sb = StringBuilder()
            if (live.isEmpty()) {
                sb.append("אין כרגע הודעות חדשות שלא נקראו.")
            } else {
                sb.append(live.joinToString("\n") { m -> "• ${m.sender} (${m.appLabel}): ${m.text.take(80)}" })
            }
            val savedNames = cachedPipes.values
                .sortedByDescending { it.timestamp }
                .map { "${it.sender} (${it.appLabel})" }
                .distinct()
                .take(8)
            if (savedNames.isNotEmpty()) {
                sb.append("\n\nצינורות שמורים בזיכרון (${cachedPipes.size}): ")
                sb.append(savedNames.joinToString(", "))
            }
            return sb.toString()
        }

        private fun friendlyAppName(pkg: String): String = when {
            pkg.contains("whatsapp") -> "וואטסאפ"
            pkg.contains("dynamite") || pkg.contains("chat") -> "Google Chat"
            pkg.contains("telegram") -> "טלגרם"
            pkg.contains("messaging") || pkg.contains("mms") || pkg.contains("sms") -> "SMS"
            pkg.contains("gm") -> "Gmail"
            else -> "הודעה"
        }
    }
}
