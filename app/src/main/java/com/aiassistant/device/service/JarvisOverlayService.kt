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
    private lateinit var rootContainer: android.widget.LinearLayout
    private lateinit var inputBar: android.widget.LinearLayout
    private lateinit var inputField: android.widget.EditText
    private lateinit var overlayParams: WindowManager.LayoutParams

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val d = resources.displayMetrics.density

        fun makePillBg(strokeHex: String = "#FF00E5FF"): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * d
            setColor(Color.parseColor("#D9081424"))
            setStroke((1.2f * d).toInt().coerceAtLeast(1), Color.parseColor(strokeHex))
        }
        fun makeTransparentBg(): GradientDrawable = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
        }

        rootContainer = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val pillsRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val botBtn = TextView(this).apply {
            text = "בוט"
            setTextColor(Color.parseColor("#FF00E5FF"))
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            background = makeTransparentBg()
            setPadding((9 * d).toInt(), (2 * d).toInt(), (9 * d).toInt(), (2 * d).toInt())
        }

        val spacer = View(this).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams((5 * d).toInt(), 1)
        }

        val musicBtn = TextView(this).apply {
            text = "מוזיקה"
            setTextColor(Color.parseColor("#FF00E676"))
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            background = makeTransparentBg()
            setPadding((9 * d).toInt(), (2 * d).toInt(), (9 * d).toInt(), (2 * d).toInt())
        }

        val spacer2 = View(this).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams((5 * d).toInt(), 1)
        }

        val shazamBtn = TextView(this).apply {
            text = "שזם"
            setTextColor(Color.parseColor("#FF40C4FF"))
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            background = makeTransparentBg()
            setPadding((9 * d).toInt(), (2 * d).toInt(), (9 * d).toInt(), (2 * d).toInt())
        }

        pillsRow.addView(botBtn)
        pillsRow.addView(spacer)
        pillsRow.addView(musicBtn)
        pillsRow.addView(spacer2)
        pillsRow.addView(shazamBtn)

        inputBar = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = makePillBg("#FF00E5FF")
            setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
            val lp = android.widget.LinearLayout.LayoutParams(
                (260 * d).toInt(),
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = (4 * d).toInt()
            layoutParams = lp
        }

        inputField = android.widget.EditText(this).apply {
            hint = "פקודה לג'רוויס..."
            setHintTextColor(Color.parseColor("#88A8B9D0"))
            setTextColor(Color.WHITE)
            textSize = 13f
            background = null
            isSingleLine = true
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val sendBtn = TextView(this).apply {
            text = "שלח"
            setTextColor(Color.parseColor("#FF00E5FF"))
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding((8 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
        }

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#FFFF5252"))
            textSize = 12f
            setPadding((6 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
        }

        inputBar.addView(inputField)
        inputBar.addView(sendBtn)
        inputBar.addView(closeBtn)

        rootContainer.addView(pillsRow)
        rootContainer.addView(inputBar)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = (4 * d).toInt()
        }

        fun setInputVisible(show: Boolean) {
            inputBar.visibility = if (show) View.VISIBLE else View.GONE
            overlayParams.flags = if (show) {
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            } else {
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            }
            try { windowManager.updateViewLayout(rootContainer, overlayParams) } catch (_: Throwable) {}
            if (show) {
                inputField.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(inputField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }

        fun executeOverlayCommand(raw: String) {
            val cmd = raw.trim()
            if (cmd.isBlank()) return
            inputField.setText("")
            setInputVisible(false)
            val activeVm = com.aiassistant.device.ui.AssistantViewModel.activeInstance?.get()
            if (activeVm != null && !activeVm.isRunning.value && MainActivity.isAppInForeground) {
                android.os.Handler(android.os.Looper.getMainLooper()).post { activeVm.sendMessage(cmd) }
            } else {
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val prefs = PreferencesManager(applicationContext)
                        val key = prefs.getPrimaryApiKey()
                        if (key.isNotBlank()) {
                            val mem = MemoryManager(applicationContext)
                            val api = com.aiassistant.device.agent.GeminiApiClient()
                            val reg = com.aiassistant.device.agent.ToolRegistry(applicationContext, prefs, api, mem)
                            val eng = com.aiassistant.device.agent.GeminiAgentEngine(api, reg, mem, prefs)
                            val res = eng.runTurn(cmd, key, prefs.modelName.ifBlank { "gemini-2.5-flash" }, prefs.systemPrompt, false, 12, { _, _, _, _ -> }, { true })
                            res.onSuccess { reply ->
                                if (reply.isNotBlank()) VoiceManager(applicationContext).speak(reply.trim(), instantLocal = true)
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }
        }

        sendBtn.setOnClickListener { executeOverlayCommand(inputField.text.toString()) }
        closeBtn.setOnClickListener { setInputVisible(false) }

        fun attachDrag(view: View, onTap: () -> Unit) {
            var initX = 0
            var initY = 0
            var tx = 0f
            var ty = 0f
            view.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = overlayParams.x; initY = overlayParams.y; tx = ev.rawX; ty = ev.rawY; true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        overlayParams.x = initX + (ev.rawX - tx).toInt()
                        overlayParams.y = initY + (ev.rawY - ty).toInt()
                        try { windowManager.updateViewLayout(rootContainer, overlayParams) } catch (_: Throwable) {}
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (kotlin.math.abs(ev.rawX - tx) + kotlin.math.abs(ev.rawY - ty) < 15) onTap()
                        true
                    }
                    else -> false
                }
            }
        }

        attachDrag(botBtn) {
            setInputVisible(inputBar.visibility != View.VISIBLE)
        }
        attachDrag(musicBtn) {
            if (com.aiassistant.device.tools.InternalMusicPlayer.isPlayingNow) {
                com.aiassistant.device.tools.InternalMusicPlayer.stop(applicationContext)
            } else {
                com.aiassistant.device.tools.InternalMusicPlayer.playShuffle(applicationContext)
            }
        }
        attachDrag(shazamBtn) {
            val shazamIntent = Intent(applicationContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("open_tab", 8)
                putExtra("shazam_auto_start", true)
            }
            startActivity(shazamIntent)
        }

        windowManager.addView(rootContainer, overlayParams)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::rootContainer.isInitialized && ::windowManager.isInitialized) {
            try { windowManager.removeView(rootContainer) } catch (_: Throwable) {}
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra("open_input", false) == true && ::inputBar.isInitialized) {
            inputBar.visibility = View.VISIBLE
            overlayParams.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            try { windowManager.updateViewLayout(rootContainer, overlayParams) } catch (_: Throwable) {}
            inputField.requestFocus()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

class QuickCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_QUICK_MUSIC) {
            val appCtx = context.applicationContext
            val msg = com.aiassistant.device.tools.InternalMusicPlayer.playShuffle(appCtx)
            showPersistentQuickNotification(appCtx, msg.take(90))
            return
        }
        if (intent?.action == ACTION_QUICK_BOT_OPEN) {
            val appCtx = context.applicationContext
            val botIntent = Intent(appCtx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("open_tab", 0)
            }
            appCtx.startActivity(botIntent)
            return
        }
        if (intent?.action == ACTION_QUICK_SHAZAM) {
            val appCtx = context.applicationContext
            val shazamIntent = Intent(appCtx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("open_tab", 8)
                putExtra("shazam_auto_start", true)
            }
            appCtx.startActivity(shazamIntent)
            return
        }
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
                val lowerCmd = cmd.lowercase()
                if (lowerCmd.contains("מה השעה") || lowerCmd == "שעה") {
                    val nowStr = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                    val ans = "השעה עכשיו $nowStr, אדוני."
                    showPersistentQuickNotification(appCtx, ans)
                    val vm = VoiceManager(appCtx)
                    val done = kotlinx.coroutines.CompletableDeferred<Unit>()
                    vm.speak(ans, instantLocal = true) { done.complete(Unit) }
                    kotlinx.coroutines.withTimeoutOrNull(8_000L) { done.await() }
                    vm.release()
                    return@launch
                }
                val openMatch = Regex("^(?:פתח|תפתח|הפעל)\\s+(.+)$").find(cmd)
                if (openMatch != null) {
                    val appTarget = openMatch.groupValues[1].trim()
                    val launcher = com.aiassistant.device.tools.AppLauncherTool(appCtx)
                    launcher.launchApp(appTarget)
                    showPersistentQuickNotification(appCtx, "פותח את $appTarget")
                    return@launch
                }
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
        const val ACTION_QUICK_MUSIC = "com.aiassistant.device.ACTION_QUICK_MUSIC"
        const val ACTION_QUICK_SHAZAM = "com.aiassistant.device.ACTION_QUICK_SHAZAM"
        const val ACTION_QUICK_BOT_OPEN = "com.aiassistant.device.ACTION_QUICK_BOT_OPEN"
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
                "בוט",
                replyPi
            ).addRemoteInput(remoteInput).build()
        }

        fun buildQuickMusicAction(context: Context): androidx.core.app.NotificationCompat.Action {
            val musicIntent = Intent(context, QuickCommandReceiver::class.java).apply {
                action = ACTION_QUICK_MUSIC
                setPackage(context.packageName)
            }
            val musicPi = android.app.PendingIntent.getBroadcast(
                context, 4207, musicIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            return androidx.core.app.NotificationCompat.Action.Builder(
                android.R.drawable.ic_media_play,
                "מוזיקה",
                musicPi
            ).build()
        }

        fun buildQuickShazamAction(context: Context): androidx.core.app.NotificationCompat.Action {
            val shazamIntent = Intent(context, QuickCommandReceiver::class.java).apply {
                action = ACTION_QUICK_SHAZAM
                setPackage(context.packageName)
            }
            val shazamPi = android.app.PendingIntent.getBroadcast(
                context, 4208, shazamIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            return androidx.core.app.NotificationCompat.Action.Builder(
                android.R.drawable.ic_btn_speak_now,
                "שזם",
                shazamPi
            ).build()
        }

        fun buildQuickRemoteViews(context: Context): android.widget.RemoteViews {
            val rv = android.widget.RemoteViews(context.packageName, com.aiassistant.device.R.layout.notif_quick_bar)
            val botPi = android.app.PendingIntent.getActivity(
                context, 4209,
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra("open_tab", 0)
                },
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val musicPi = android.app.PendingIntent.getBroadcast(
                context, 4207,
                Intent(context, QuickCommandReceiver::class.java).apply {
                    action = ACTION_QUICK_MUSIC
                    setPackage(context.packageName)
                },
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val shazamPi = android.app.PendingIntent.getActivity(
                context, 4208,
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra("open_tab", 8)
                    putExtra("shazam_auto_start", true)
                },
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            rv.setOnClickPendingIntent(com.aiassistant.device.R.id.btn_quick_bot, botPi)
            rv.setOnClickPendingIntent(com.aiassistant.device.R.id.btn_quick_music, musicPi)
            rv.setOnClickPendingIntent(com.aiassistant.device.R.id.btn_quick_shazam, shazamPi)
            return rv
        }

        fun showPersistentQuickNotification(context: Context, statusText: String = "") {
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
                val builder = androidx.core.app.NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle("J.A.R.V.I.S.")
                    .setContentText(statusText.ifBlank { "פעיל ברקע" })
                    .setContentIntent(openPi)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setSilent(true)
                // Idle notification suppressed per user preference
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
            // Unsolicited daily council notification suppressed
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
