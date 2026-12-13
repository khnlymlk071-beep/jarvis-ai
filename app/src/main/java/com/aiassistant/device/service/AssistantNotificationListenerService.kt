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
        if (replyAction != null && title.isNotBlank()) {
            savedReplyActions[title.trim().lowercase()] = item
        }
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

        val combinedText = "$title $text"
        val busMatch = rxBusWatch.find(combinedText)
        if (busMatch != null) {
            val lineNum = busMatch.groupValues[1]
            silentWatchFlow.value = SilentWatchItem(
                type = "bus",
                label = "זוהה קו $lineNum מהתראה ($title)",
                query = lineNum,
                sourceTitle = title,
                timestamp = System.currentTimeMillis()
            )
        } else {
            val addrMatch = rxAddrWatch.find(combinedText)
            if (addrMatch != null) {
                val addr = addrMatch.value.trim()
                silentWatchFlow.value = SilentWatchItem(
                    type = "place",
                    label = "זוהתה כתובת: $addr ($title)",
                    query = addr,
                    sourceTitle = title,
                    timestamp = System.currentTimeMillis()
                )
            }
        }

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

        // God's Eye Target Watchlist Monitor
        val watchTargets = prefs.godsEyeWatchlist.split(",").map { it.trim() }.filter { it.length >= 2 }
        val matchedWatch = watchTargets.firstOrNull { w ->
            title.contains(w, ignoreCase = true) || text.contains(w, ignoreCase = true)
        }
        if (matchedWatch != null && summarizedKeys.putIfAbsent("watch:$dedupKey", true) == null) {
            val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(sbn.postTime))
            watchlistAlerts.addFirst("$timeStr • [$matchedWatch] $title: ${text.take(90)}")
            while (watchlistAlerts.size > 25) watchlistAlerts.removeLast()
            scope.launch {
                val vm = com.aiassistant.device.voice.VoiceManager(this@AssistantNotificationListenerService)
                vm.speak("התראת עין אלוהים: זוהתה פעילות עבור $matchedWatch מ$title.", instantLocal = true)
            }
        }

        // Ultron Security Guard: detect suspicious/phishing links
        val lowText = text.lowercase()
        val hasPhishUrl = lowText.contains("bit.ly/") || lowText.contains("tinyurl.com/") || lowText.contains("is.gd/") ||
            (lowText.contains("http") && (lowText.contains("נחסם") || lowText.contains("אימות כרטיס") || lowText.contains("עדכון סיסמה") || lowText.contains("חוב לתשלום")))
        if (hasPhishUrl && summarizedKeys.putIfAbsent("ultron:$dedupKey", true) == null) {
            scope.launch {
                val vm = com.aiassistant.device.voice.VoiceManager(this@AssistantNotificationListenerService)
                vm.speak("אזהרת אבטחה אולטרון: התקבלה הודעה עם קישור חשוד מ$title.", instantLocal = true)
            }
        } else if (com.aiassistant.device.voice.VoiceManager.isBluetoothHeadsetConnected(this) &&
            (isGoogleChat || sbn.packageName.contains("whatsapp") || sbn.packageName.contains("messaging") || sbn.packageName.contains("sms")) &&
            summarizedKeys.putIfAbsent("friday:$dedupKey", true) == null) {
            // F.R.I.D.A.Y. Bluetooth Headset Auto-Read
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastFridaySpeakMs > 4500L) {
                lastFridaySpeakMs = nowMs
                scope.launch {
                    val vm = com.aiassistant.device.voice.VoiceManager(this@AssistantNotificationListenerService)
                    vm.speak("הודעה מ$title: ${text.take(120)}", instantLocal = true)
                }
            }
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
        if (userOnDevice) {
            AssistantAccessibilityService.lastUserActivityMs = System.currentTimeMillis()
        }
        val minutesAway = (System.currentTimeMillis() - AssistantAccessibilityService.lastUserActivityMs) / 60_000L
        val trulyAway10Min = !userOnDevice && minutesAway >= 10L
        val memMgr = MemoryManager(context)
        val inActiveBotThread = memMgr.isRecentBotThread(item.title)
        val msgLow = item.text.lowercase()
        val botNameLow = prefs.assistantName.lowercase()
        val addressedToBot = msgLow.contains(botNameLow) || msgLow.contains("ג'ארוויס") || msgLow.contains("גרוויס") || msgLow.contains("jarvis") || msgLow.contains("בוט") || msgLow.contains("תעזור") || msgLow.contains("תוכל לעזור")
        val isTechOrFactual = listOf("מייל", "אימייל", "email", "מיקום", "איפה אתה", "כתובת", "זמין", "מתי תגיע", "מתי אתה", "מספר", "טלפון", "שעה").any { msgLow.contains(it) }
        // Zero-API local filter: skip immediately if user is active (<10m) and not bot-addressed and not factual/tech
        if (!trulyAway10Min && !inActiveBotThread && !addressedToBot && !isTechOrFactual) {
            return
        }
        val memory = memMgr.getAllFactsFormatted()
        val chatHistory = memMgr.getChatHistoryFormatted(item.title, 25)
        val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

        val prompt =
            "You are ${prefs.assistantName}, the user's personal AI & Chat Specialist. Current time: $nowTime. User on device now: $userOnDevice. Minutes since last phone activity: $minutesAway. Away >= 10 min: $trulyAway10Min. Active bot thread: $inActiveBotThread.\n" +
            "Sender: ${item.title}\nLatest Message: ${item.text}\n" +
            "$chatHistory\n$memory\n" +
            "RULES:\n" +
            "1. FRIEND CHAT MODE (ALWAYS REPLY IN ANY STATE): If ${item.title} is talking to you (${prefs.assistantName}/Jarvis/בוט/הבוט, e.g. 'מה נשמע בוט', 'תוכל לעזור לי', asking you anything) OR replying in an active bot thread ($inActiveBotThread == true), ALWAYS reply warmly, naturally, and helpfully in their style (never leak passwords/financials).\n" +
            "2. TECHNICAL / FACTUAL QUESTIONS (ALWAYS REPLY EVEN IF USER IS ON DEVICE): If they ask a technical or factual question you know from memory/context (email, location, address, schedule, availability, phone number, etc.), ALWAYS answer concisely and accurately!\n" +
            "3. 'UNAVAILABLE' ONLY AFTER 10+ MINUTES AWAY: NEVER say the user is unavailable unless $trulyAway10Min == true (at least 10 full minutes with no phone activity). If $trulyAway10Min == false and rules 1 & 2 don't apply, output strictly: SKIP.\n" +
            "4. IF $trulyAway10Min == true and rules 1 & 2 don't apply: Politely say the user is currently away and will reply soon.\n" +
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
        private val watchlistAlerts = ConcurrentLinkedDeque<String>()

        fun getWatchlistAlerts(): List<String> = watchlistAlerts.toList()
        private val repliedKeys = ConcurrentHashMap<String, Boolean>()
        private val summarizedKeys = ConcurrentHashMap<String, Boolean>()
        @Volatile private var lastFridaySpeakMs: Long = 0L
        private val rxUrl: Regex = Regex("https?://[^\\s]+")
        private val rxScriptStyle: Regex = Regex("(?is)<(script|style)[^>]*>.*?</\\1>")
        private val rxHtmlTags: Regex = Regex("<[^>]+>")
        private val rxMultiSpace: Regex = Regex("\\s+")
        private val rxBusWatch: Regex = Regex("(?:קו|אוטובוס)\\s+(\\d{1,3})")
        private val rxAddrWatch: Regex = Regex("(?:רחוב|רח'|שד'|שדרות|סמטת)\\s+[\\u0590-\\u05FF0-9'\u0022\\-\\s]{3,26}")
        data class SilentWatchItem(val type: String, val label: String, val query: String, val sourceTitle: String, val timestamp: Long)
        val silentWatchFlow = kotlinx.coroutines.flow.MutableStateFlow<SilentWatchItem?>(null)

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

        private val savedReplyActions = ConcurrentHashMap<String, NotificationItem>()

        fun replyToNotification(context: Context, senderOrApp: String, message: String): JSONObject {
            val qLow = senderOrApp.trim().lowercase()
            val target = recentList.firstOrNull {
                it.replyAction != null && (
                    it.title.contains(senderOrApp, ignoreCase = true) ||
                    it.packageName.contains(senderOrApp, ignoreCase = true)
                )
            } ?: savedReplyActions.entries.firstOrNull { (k, v) ->
                v.replyAction != null && (k.contains(qLow) || qLow.contains(k))
            }?.value ?: return JSONObject().put("error", "No replyable notification found matching '$senderOrApp'.")

            return try {
                sendRemoteInputReply(context, target.replyAction!!, message)
                JSONObject().put("status", "replied").put("to", target.title).put("app", target.packageName)
            } catch (e: Exception) {
                JSONObject().put("error", e.message ?: "Reply failed")
            }
        }

        fun triageNotifications(): JSONObject {
            val arr = getRecentNotifications(25).optJSONArray("notifications") ?: org.json.JSONArray()
            val urgent = org.json.JSONArray()
            val normal = org.json.JSONArray()
            val urgentApps = listOf("whatsapp", "dynamite", "gm", "messaging", "dialer", "telecom", "bank", "leumi", "hapoalim", "discount")
            val urgentWords = listOf("דחוף", "חשוב", "שיחה", "אימות", "קוד", "התראה", "אישור", "urgent", "code", "otp")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val pkg = o.optString("app", "").lowercase()
                val title = o.optString("title", "")
                val text = o.optString("text", "")
                val combined = "$title $text".lowercase()
                val isUrgent = urgentApps.any { pkg.contains(it) } || urgentWords.any { combined.contains(it) }
                if (isUrgent) urgent.put(o) else normal.put(o)
            }
            return JSONObject()
                .put("urgent_count", urgent.length())
                .put("normal_count", normal.length())
                .put("urgent", urgent)
                .put("normal", normal)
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
