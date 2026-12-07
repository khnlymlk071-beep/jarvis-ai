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
            action.remoteInputs?.isNotEmpty() == true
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
        val isTikTok = sbn.packageName == "com.zhiliaoapp.musically" || sbn.packageName == "com.ss.android.ugc.trill"
        val isRazHadad = title.contains("רז חדד", ignoreCase = true) || text.contains("רז חדד", ignoreCase = true)
        val isTargetAutoReplyChat = isGoogleChat || (isTikTok && isRazHadad)
        val dedupKey = "${sbn.key}:$title:$text"

        if (prefs.apiKey.isNotBlank()) {
            val urlMatch = rxUrl.find(text)
            if (urlMatch != null) {
                val foundUrl = urlMatch.value.trimEnd('.', ',', ')', ']')
                if (summarizedKeys.putIfAbsent(foundUrl, true) == null) {
                    scope.launch {
                        summarizeIncomingLink(this@AssistantNotificationListenerService, prefs, title, foundUrl)
                    }
                }
            }
        }

        if (isTargetAutoReplyChat) {
            MemoryManager(this).appendChatMessage(title, title, text, isBot = false)
        }

        if (prefs.autoReplyGoogleChatEnabled && isTargetAutoReplyChat && replyAction != null && prefs.apiKey.isNotBlank()) {
            if (repliedKeys.putIfAbsent(dedupKey, true) == null) {
                scope.launch {
                    handleAutoReply(this@AssistantNotificationListenerService, prefs, item)
                }
            }
        }
    }

    private suspend fun summarizeIncomingLink(
        context: Context,
        prefs: PreferencesManager,
        sender: String,
        url: String
    ) {
        try {
            val isYoutube = url.contains("youtube.com", ignoreCase = true) || url.contains("youtu.be", ignoreCase = true)
            var summary = ""

            if (isYoutube) {
                val parts = JSONArray()
                    .put(JSONObject().put("fileData", JSONObject().put("fileUri", url)))
                    .put(JSONObject().put("text", "סכם לי בעברית בקצרה ובבהירות את הסרטון הזה (3-4 נקודות עיקריות, בלי הקדמות)."))
                val contents = JSONArray().put(JSONObject().put("role", "user").put("parts", parts))
                val res = apiClient.generateContent(
                    apiKey = prefs.apiKey,
                    model = prefs.modelName,
                    systemInstruction = "סכם סרטונים בעברית בצורה תמציתית ומדויקת.",
                    contents = contents,
                    tools = JSONArray(),
                    disableThinking = true
                )
                summary = res.getOrNull()?.text?.trim().orEmpty()
            }

            if (summary.isBlank()) {
                val client = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val req = okhttp3.Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                    .build()
                val html = client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string().orEmpty().take(25000) else ""
                }
                if (html.isNotBlank()) {
                    val cleanText = html
                        .replace(rxScriptStyle, " ")
                        .replace(rxHtmlTags, " ")
                        .replace(rxMultiSpace, " ")
                        .trim()
                        .take(5000)
                    if (cleanText.isNotBlank()) {
                        val prompt = "סכם בעברית בקצרה (3-4 נקודות) את התוכן של הקישור הבא שנשלח מ-$sender:\nURL: $url\n\nתוכן:\n$cleanText"
                        val contents = JSONArray().put(
                            JSONObject().put("role", "user")
                                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                        )
                        val res = apiClient.generateContent(
                            apiKey = prefs.apiKey,
                            model = prefs.modelName,
                            systemInstruction = "סכם קישורים בעברית בצורה תמציתית ומדויקת.",
                            contents = contents,
                            tools = JSONArray(),
                            disableThinking = true
                        )
                        summary = res.getOrNull()?.text?.trim().orEmpty()
                    }
                }
            }

            if (summary.isNotBlank()) {
                MemoryManager(context).saveFact("link_${System.currentTimeMillis()}", "סיכום קישור מ-$sender ($url): ${summary.take(300)}")
                showSummaryNotification(context, sender.ifBlank { "חבר" }, summary)
            }
        } catch (_: Throwable) {}
    }

    private fun showSummaryNotification(context: Context, sender: String, summary: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val channelId = "jarvis_summaries"
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val ch = android.app.NotificationChannel(
                channelId,
                "סיכומי קישורים וסרטונים",
                android.app.NotificationManager.IMPORTANCE_DEFAULT
            )
            nm.createNotificationChannel(ch)
        }
        val notif = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("סיכום מהיר מ-$sender")
            .setContentText(summary.lines().firstOrNull() ?: summary)
            .setStyle(Notification.BigTextStyle().bigText(summary))
            .setAutoCancel(true)
            .build()
        nm.notify((System.currentTimeMillis() % 100000).toInt() + 2000, notif)
    }

    private suspend fun handleAutoReply(
        context: Context,
        prefs: PreferencesManager,
        item: NotificationItem
    ) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
        val userOnDevice = pm.isInteractive && !km.isKeyguardLocked
        val memMgr = MemoryManager(context)
        val memory = memMgr.getAllFactsFormatted()
        val chatHistory = memMgr.getChatHistoryFormatted(item.title, 25)
        val inActiveBotThread = memMgr.isRecentBotThread(item.title)
        val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

        val prompt =
            "You are ${prefs.assistantName}, the user's personal AI & Chat Specialist. Current time: $nowTime. User active on phone: $userOnDevice. Active bot conversation with this friend: $inActiveBotThread.\n" +
            "Sender: ${item.title}\nLatest Message: ${item.text}\n" +
            "$chatHistory\n$memory\n" +
            "RULES:\n" +
            "1. CONTEXT & STYLE MATCHING: Read the full conversation history with ${item.title}. Match their exact vibe, slang, humor, and language naturally, and remember previous topics and inside context.\n" +
            "2. FRIEND CHAT MODE (ENGAGE FREELY): If ${item.title} is talking to you (${prefs.assistantName}/Jarvis/הבוט), asking you a question, opening a chat with you, OR replying in an active bot thread ($inActiveBotThread == true), chat back naturally, warmly, and entertainingly as ${prefs.assistantName}! You can hold a real back-and-forth conversation (never leak passwords/financials).\n" +
            "3. WHEN USER IS ON DEVICE ($userOnDevice == true && $inActiveBotThread == false): Unless they are addressing you, auto-reply ONLY to quick factual status questions ('איפה אתה?', 'מה המייל שלך?', 'מתי תגיע?'). Otherwise reply: SKIP.\n" +
            "4. WHEN USER IS AWAY ($userOnDevice == false): Answer from memory/chat history if you know it, or politely say the user is away and will reply soon.\n" +
            "Output ONLY the exact reply text to send, or SKIP."

        val contents = JSONArray().put(
            JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }
        )
        val res = apiClient.generateContent(
            apiKey = prefs.apiKey,
            model = prefs.modelName,
            systemInstruction = "Keep chat replies natural, context-aware, matching the friend's style and language.",
            contents = contents,
            tools = JSONArray(),
            disableThinking = true
        )
        val replyText = res.getOrNull()?.text?.trim().orEmpty()
        if (replyText.isNotBlank() && !replyText.equals("SKIP", ignoreCase = true)) {
            memMgr.appendChatMessage(item.title, prefs.assistantName, replyText, isBot = true)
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
        private val summarizedKeys = ConcurrentHashMap<String, Boolean>()
        private val rxUrl: Regex = Regex("https?://[^\\s]+")
        private val rxScriptStyle: Regex = Regex("(?is)<(script|style)[^>]*>.*?</\\1>")
        private val rxHtmlTags: Regex = Regex("<[^>]+>")
        private val rxMultiSpace: Regex = Regex("\\s+")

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
