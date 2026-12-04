package com.aiassistant.device.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.aiassistant.device.agent.GeminiApiClient
import com.aiassistant.device.data.MemoryManager
import com.aiassistant.device.data.PreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque

class AssistantNotificationListenerService : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val apiClient = GeminiApiClient()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.isOngoing) return
        if (sbn.packageName == packageName) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val replyAction = sbn.notification.actions?.firstOrNull { action ->
            action.remoteInputs != null && action.remoteInputs.isNotEmpty()
        }

        val item = NotificationItem(
            packageName = sbn.packageName,
            title = title,
            text = text,
            timestamp = sbn.postTime,
            replyAction = replyAction
        )
        recentList.addFirst(item)
        while (recentList.size > 50) {
            recentList.removeLast()
        }

        val prefs = PreferencesManager(this)
        val isGoogleChat = sbn.packageName == "com.google.android.apps.dynamite"
        val dedupKey = "${sbn.key}:$title:$text"

        if (prefs.autoReplyGoogleChatEnabled && isGoogleChat && replyAction != null && prefs.apiKey.isNotBlank()) {
            if (repliedKeys.putIfAbsent(dedupKey, true) == null) {
                scope.launch {
                    handleAutoReply(this@AssistantNotificationListenerService, prefs, item)
                }
            }
        }
    }

    private suspend fun handleAutoReply(
        context: Context,
        prefs: PreferencesManager,
        item: NotificationItem
    ) {
        val memory = MemoryManager(context).getAllFactsFormatted()
        val prompt =
            "You are ${prefs.assistantName}, replying on Google Chat while the user is unavailable.
" +
            "Sender: ${item.title}
Message: ${item.text}
$memory
" +
            "If this message is a question you can helpfully and safely answer (or politely say the user is unavailable and offer to pass a message), " +
            "write ONLY the exact short reply text to send in the chat (mentioning briefly you are their AI assistant). " +
            "If no reply is needed (e.g. a reaction, spam, or system notice), reply with exactly: SKIP"

        val contents = JSONArray().put(
            JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }
        )
        val res = apiClient.generateContent(
            apiKey = prefs.apiKey,
            model = prefs.modelName,
            systemInstruction = "Keep chat replies concise, friendly, and in the language of the incoming message.",
            contents = contents,
            tools = JSONArray()
        )
        val replyText = res.getOrNull()?.text?.trim().orEmpty()
        if (replyText.isNotBlank() && !replyText.equals("SKIP", ignoreCase = true)) {
            item.replyAction?.let { action ->
                sendRemoteInputReply(context, action, replyText)
            }
        }
    }

    data class NotificationItem(
        val packageName: String,
        val title: String,
        val text: String,
        val timestamp: Long,
        val replyAction: Notification.Action? = null
    )

    companion object {
        private val recentList = ConcurrentLinkedDeque<NotificationItem>()
        private val repliedKeys = ConcurrentHashMap<String, Boolean>()

        fun getRecentNotifications(limit: Int): JSONObject {
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            val arr = JSONArray()
            recentList.take(limit.coerceIn(1, 50)).forEach { item ->
                arr.put(JSONObject().apply {
                    put("app", item.packageName)
                    put("title", item.title)
                    put("text", item.text)
                    put("time", fmt.format(Date(item.timestamp)))
                    put("canReply", item.replyAction != null)
                })
            }
            return JSONObject().put("count", arr.length()).put("notifications", arr)
        }

        fun replyToNotification(context: Context, senderOrApp: String, message: String): JSONObject {
            val target = recentList.firstOrNull {
                it.replyAction != null && (
                    it.title.contains(senderOrApp, ignoreCase = true) ||
                    it.packageName.contains(senderOrApp, ignoreCase = true)
                )
            } ?: return JSONObject().put("error", "No replyable notification found matching '$senderOrApp'.")

            return try {
                sendRemoteInputReply(context, target.replyAction!!, message)
                JSONObject().put("status", "replied").put("to", target.title).put("app", target.packageName)
            } catch (e: Exception) {
                JSONObject().put("error", e.message ?: "Reply failed")
            }
        }

        private fun sendRemoteInputReply(
            context: Context,
            action: Notification.Action,
            replyText: String
        ) {
            val remoteInputs = action.remoteInputs ?: return
            val intent = Intent()
            val bundle = Bundle()
            for (ri in remoteInputs) {
                bundle.putCharSequence(ri.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
            action.actionIntent.send(context, 0, intent)
        }
    }
}
