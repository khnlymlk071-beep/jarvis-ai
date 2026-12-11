package com.aiassistant.device.service

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.aiassistant.device.MainActivity
import com.aiassistant.device.data.MemoryManager
import com.aiassistant.device.data.PreferencesManager
import com.aiassistant.device.voice.VoiceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Calendar

class JarvisOverlayService : Service() {
    private lateinit var windowManager: WindowManager
    private lateinit var hudView: TextView

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#CC0A192F"))
            setStroke(6, Color.parseColor("#FF00E5FF"))
        }

        hudView = TextView(this).apply {
            text = "J"
            setTextColor(Color.parseColor("#FF00E5FF"))
            textSize = 20f
            gravity = Gravity.CENTER
            background = bg
            val size = (58 * resources.displayMetrics.density).toInt()
            width = size
            height = size
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 260
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        hudView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - touchX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(hudView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = kotlin.math.abs(event.rawX - touchX) > 12 || kotlin.math.abs(event.rawY - touchY) > 12
                    if (!moved) {
                        val intent = Intent(this, MainActivity::class.java).apply {
                            action = Intent.ACTION_ASSIST
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(hudView, params)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::hudView.isInitialized && hudView.isAttachedToWindow) {
            windowManager.removeView(hudView)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

class QuickCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val results = intent?.let { androidx.core.app.RemoteInput.getResultsFromIntent(it) }
        val cmd = results?.getCharSequence(KEY_QUICK_CMD)?.toString()?.trim().orEmpty()
        if (cmd.isBlank()) {
            showPersistentQuickNotification(context)
            return
        }
        // Immediately clear RemoteInput spinner and show processing status on the single unified notification
        showPersistentQuickNotification(context, "מבצע: $cmd")

        val activeVm = com.aiassistant.device.ui.AssistantViewModel.activeInstance?.get()
        if (activeVm != null && !activeVm.isRunning.value) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                activeVm.sendMessage(cmd)
            }
            showPersistentQuickNotification(context)
            return
        }

        // App is closed or busy -> execute command directly in background using AgentEngine + VoiceManager!
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val appCtx = context.applicationContext
                val prefs = PreferencesManager(appCtx)
                val key = prefs.getPrimaryApiKey()
                if (key.isNotBlank()) {
                    val memory = MemoryManager(appCtx)
                    val apiClient = com.aiassistant.device.agent.GeminiApiClient()
                    val registry = com.aiassistant.device.agent.ToolRegistry(appCtx, prefs, apiClient, memory)
                    val engine = com.aiassistant.device.agent.GeminiAgentEngine(apiClient, registry, memory, prefs)
                    val model = prefs.modelName.ifBlank { "gemini-2.5-flash" }
                    val res = engine.runTurn(
                        userMessage = cmd,
                        apiKey = key,
                        model = model,
                        systemPrompt = prefs.systemPrompt,
                        maxSteps = 12,
                        requireConfirmationForSensitive = false,
                        onToolLog = { _, _, _, _ -> },
                        onConfirmSensitiveTool = { true }
                    )
                    res.onSuccess { reply ->
                        val clean = reply.trim()
                        if (clean.isNotBlank()) {
                            showPersistentQuickNotification(appCtx, clean.take(140))
                            val vm = VoiceManager(appCtx)
                            val done = kotlinx.coroutines.CompletableDeferred<Unit>()
                            vm.speak(clean, instantLocal = true) { done.complete(Unit) }
                            kotlinx.coroutines.withTimeoutOrNull(12_000L) { done.await() }
                            vm.release()
                        } else {
                            showPersistentQuickNotification(appCtx)
                        }
                    }.onFailure {
                        showPersistentQuickNotification(appCtx, "שגיאה בהרצת הפקודה")
                    }
                } else {
                    showPersistentQuickNotification(appCtx, "נדרש מפתח API בהגדרות")
                }
            } catch (_: Throwable) {
                showPersistentQuickNotification(context)
            } finally {
                try { pending.finish() } catch (_: Throwable) {}
            }
        }
    }

    companion object {
        const val ACTION_QUICK_CMD = "com.aiassistant.device.ACTION_QUICK_COMMAND"
        const val CHANNEL_ID = JarvisBackgroundService.CHANNEL_ID
        const val NOTIF_ID = JarvisBackgroundService.NOTIF_ID
        const val KEY_QUICK_CMD = "jarvis_quick_cmd"

        fun buildQuickReplyAction(context: Context): androidx.core.app.NotificationCompat.Action {
            val remoteInput = androidx.core.app.RemoteInput.Builder(KEY_QUICK_CMD)
                .setLabel("הקלד פקודה או הודעה לג'רוויס...")
                .build()
            val replyIntent = Intent(context, QuickCommandReceiver::class.java).apply {
                action = ACTION_QUICK_CMD
                setPackage(context.packageName)
            }
            val flags = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_MUTABLE
            } else {
                android.app.PendingIntent.FLAG_UPDATE_CURRENT
            }
            val replyPi = android.app.PendingIntent.getBroadcast(context, NOTIF_ID, replyIntent, flags)
            return androidx.core.app.NotificationCompat.Action.Builder(
                android.R.drawable.ic_menu_edit,
                "כתוב לג'רוויס",
                replyPi
            ).addRemoteInput(remoteInput).build()
        }

        fun showPersistentQuickNotification(context: Context, statusText: String = "מאזין ברקע — לחץ 'כתוב לג'רוויס' להקלדה מכל מסך") {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                nm.cancel(4205)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    val ch = android.app.NotificationChannel(
                        CHANNEL_ID,
                        "J.A.R.V.I.S. Always-On Service",
                        android.app.NotificationManager.IMPORTANCE_LOW
                    )
                    nm.createNotificationChannel(ch)
                }
                val openIntent = Intent(context, com.aiassistant.device.MainActivity::class.java)
                val openPi = android.app.PendingIntent.getActivity(
                    context, 4206, openIntent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
                val notif = androidx.core.app.NotificationCompat.Builder(context, CHANNEL_ID)
                    .setContentTitle("J.A.R.V.I.S. AI")
                    .setContentText(statusText)
                    .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(statusText))
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentIntent(openPi)
                    .addAction(buildQuickReplyAction(context))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .build()
                nm.notify(NOTIF_ID, notif)
            } catch (_: Throwable) {}
        }
    }
}

class DailyCouncilReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = PreferencesManager(context)
        val memory = MemoryManager(context)
        val apiKey = prefs.getPrimaryApiKey()
        if (apiKey.isBlank()) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val telemetry = memory.getDailyTelemetry().ifBlank { "No major errors logged today." }
                val convs = memory.getDailyConversations().ifBlank { "No conversations logged today." }
                val prompt = "DAILY 22:00-22:15 AGENT COUNCIL MEETING. Each agent MUST report the history of its own area of responsibility today: (1) Gemini Conversation Agent reports ALL user<->J.A.R.V.I.S. conversations today: [$convs]. (2) Speech-to-Text Agent, 10 App Specialist Agents (YouTube, TikTok, DDMusic, Google Chat, Files, Play Store, Maps, Google, Settings), and Split-Screen Agent report what succeeded, felt slow, or failed today: [$telemetry]. Saved playbooks: ${memory.getAllFactsFormatted()}. Cross-reference conversations + agent telemetry ('1 + 1') and synthesize concrete improved rules for tomorrow in Hebrew."
                val contents = org.json.JSONArray().put(org.json.JSONObject().apply {
                    put("role", "user")
                    put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", prompt)))
                })
                val res = com.aiassistant.device.agent.GeminiApiClient().generateContent(
                    apiKey = apiKey,
                    model = prefs.seniorAdvisorModel,
                    systemInstruction = "You are the Lead AI Architect running the 22:00 daily agent council. Improve agent coordination and speed.",
                    contents = contents,
                    tools = org.json.JSONArray(),
                    disableThinking = false
                )
                res.onSuccess { resp ->
                    val summary = resp.text?.trim().orEmpty()
                    if (summary.isNotBlank()) {
                        memory.saveFact("daily_council_improvements", summary.take(1500))
                        showCouncilNotification(context, summary)
                        VoiceManager(context).speak("ישיבת הסוכנים היומית של שעה עשר הסתיימה, אדוני. הטמעתי שיפורים לביצועים של מחר.")
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showCouncilNotification(context: Context, summary: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            val channelId = "jarvis_council"
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val ch = android.app.NotificationChannel(
                    channelId,
                    "סיכומי ישיבת צוות יומית",
                    android.app.NotificationManager.IMPORTANCE_DEFAULT
                )
                nm.createNotificationChannel(ch)
            }
            val notif = android.app.Notification.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("סיכום ישיבת צוות 22:00")
                .setContentText(summary.lines().firstOrNull() ?: summary)
                .setStyle(android.app.Notification.BigTextStyle().bigText(summary))
                .setAutoCancel(true)
                .build()
            nm.notify(2201, notif)
        } catch (_: Throwable) {}
    }

    companion object {
        fun scheduleDailyAt2200(context: Context) {
            try {
                val am = context.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
                val intent = Intent(context, DailyCouncilReceiver::class.java)
                val pi = android.app.PendingIntent.getBroadcast(
                    context, 2200, intent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
                val cal = java.util.Calendar.getInstance().apply {
                    set(java.util.Calendar.HOUR_OF_DAY, 22)
                    set(java.util.Calendar.MINUTE, 0)
                    set(java.util.Calendar.SECOND, 0)
                    if (timeInMillis <= System.currentTimeMillis()) {
                        add(java.util.Calendar.DAY_OF_YEAR, 1)
                    }
                }
                am.setInexactRepeating(
                    android.app.AlarmManager.RTC_WAKEUP,
                    cal.timeInMillis,
                    android.app.AlarmManager.INTERVAL_DAY,
                    pi
                )
            } catch (_: Throwable) {}
        }
    }
}

class MorningBriefingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_POWER_DISCONNECTED) {
            val prefs = PreferencesManager(context)
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            if (prefs.morningBriefingEnabled && hour in 5..11) {
                val launch = Intent(context, MainActivity::class.java).apply {
                    action = Intent.ACTION_ASSIST
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(launch)
            }
        }
    }
}
