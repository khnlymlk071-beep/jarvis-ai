package com.aiassistant.device.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.json.JSONObject

class AssistantAccessibilityService : AccessibilityService() {

    private val cornerViews = mutableListOf<android.view.View>()
    private var lastCornerTriggerMs = 0L
    @Volatile private var lastVideoSongHint: String = ""
    @Volatile private var lastVideoSongHintMs: Long = 0L
    @Volatile private var lastVideoHintCheckMs: Long = 0L
    private val serviceBgScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private var bgShazamJob: kotlinx.coroutines.Job? = null
    private var bgVoiceMgr: com.aiassistant.device.voice.VoiceManager? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            val wm = getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
            cornerViews.forEach { try { wm.removeViewImmediate(it) } catch (_: Throwable) {} }
            cornerViews.clear()
        } catch (_: Throwable) {}
    }

    private fun triggerBackgroundShazamToggle() {
        val activeJob = bgShazamJob
        if (activeJob != null && activeJob.isActive) {
            activeJob.cancel()
            bgShazamJob = null
            JarvisBackgroundService.isForegroundMicBusy = false
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(this, "🛑 שזם כובה", android.widget.Toast.LENGTH_SHORT).show()
            }
            return
        }
        bgShazamJob = serviceBgScope.launch {
            try {
                val prefs = com.aiassistant.device.data.PreferencesManager(this@AssistantAccessibilityService)
                val key = prefs.getPrimaryApiKey()
                if (key.isBlank()) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        android.widget.Toast.makeText(this@AssistantAccessibilityService, "חסר מפתח Gemini API בהגדרות", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                val apiClient = com.aiassistant.device.agent.GeminiApiClient()
                val searchTool = JSONArray().put(JSONObject().put("google_search", JSONObject()))
                val botPlaying = com.aiassistant.device.tools.InternalMusicPlayer.isPlayingNow

                var knownTitle = ""
                if (botPlaying) {
                    val t = com.aiassistant.device.tools.InternalMusicPlayer.currentTrackTitle
                    val a = com.aiassistant.device.tools.InternalMusicPlayer.currentTrackArtist
                    knownTitle = listOf(t, a).filter { it.isNotBlank() && it != "אין שיר מתנגן" }.joinToString(" - ")
                }

                if (knownTitle.isBlank()) {
                    try {
                        val msm = getSystemService(android.content.Context.MEDIA_SESSION_SERVICE) as? android.media.session.MediaSessionManager
                        val comp = android.content.ComponentName(this@AssistantAccessibilityService, AssistantNotificationListenerService::class.java)
                        val ctrl = msm?.getActiveSessions(comp).orEmpty().firstOrNull {
                            it.packageName != packageName &&
                                it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING
                        }
                        val meta = ctrl?.metadata
                        val mt = meta?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE).orEmpty().trim()
                        val ma = meta?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST).orEmpty().trim()
                        if (mt.isNotBlank()) {
                            knownTitle = listOf(mt, ma).filter { it.isNotBlank() }.joinToString(" - ")
                        }
                    } catch (_: Throwable) {}
                }

                if (knownTitle.isBlank()) {
                    try {
                        val hint = extractActiveVideoSongHint()
                        if (hint.isNotBlank()) knownTitle = hint
                    } catch (_: Throwable) {}
                }
                var song = ""
                var ytUrl = ""

                if (knownTitle.isNotBlank()) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        android.widget.Toast.makeText(this@AssistantAccessibilityService, "🎵 מאתר ביוטיוב: $knownTitle", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    val prompt = "השיר שמתנגן כרגע הוא: '$knownTitle'. מצא בגוגל את השם הרשמי של השיר והזמר ואת הקישור המדויק ביוטיוב (YouTube). החזר רק 2 שורות:\nSONG: שם השיר - שם הזמר\nYT_URL: https://www.youtube.com/watch?v=..."
                    val contents = JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt))))
                    val raw = apiClient.generateContent(key, prefs.modelName.ifBlank { "gemini-2.5-flash" }, "אתה מזהה שירים ומאתר קישורי יוטיוב.", contents, searchTool, true).getOrNull()?.text.orEmpty()
                    song = Regex("SONG:\\s*(.+)").find(raw)?.groupValues?.get(1)?.trim().orEmpty().ifBlank { knownTitle }
                    ytUrl = Regex("YT_URL:\\s*(https?://\\S+)").find(raw)?.groupValues?.get(1)?.trim().orEmpty()
                } else {
                    if (androidx.core.content.ContextCompat.checkSelfPermission(this@AssistantAccessibilityService, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            android.widget.Toast.makeText(this@AssistantAccessibilityService, "חסרה הרשאת מיקרופון לשזם", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        return@launch
                    }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        android.widget.Toast.makeText(this@AssistantAccessibilityService, "🎵 שזם מאזין ברקע...", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    JarvisBackgroundService.isForegroundMicBusy = true
                    com.aiassistant.device.voice.VoiceProfileManager.forceReleaseSharedRecorder()
                    val wavB64 = try {
                        val sr = 16000
                        val durMs = 6000
                        val minBuf = android.media.AudioRecord.getMinBufferSize(sr, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
                        val rec = android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC, sr, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, minBuf)
                        if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) {
                            try { rec.release() } catch (_: Throwable) {}
                            null
                        } else {
                            val total = (sr * durMs) / 1000
                            val pcm = ShortArray(total)
                            var off = 0
                            rec.startRecording()
                            while (off < total && kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == true) {
                                val r = rec.read(pcm, off, minOf(1024, total - off))
                                if (r > 0) off += r else break
                            }
                            try { rec.stop() } catch (_: Throwable) {}
                            try { rec.release() } catch (_: Throwable) {}
                            val bytes = com.aiassistant.device.voice.VoiceProfileManager(this@AssistantAccessibilityService, prefs).pcmToWavBytes(pcm, sr)
                            Base64.encodeToString(bytes, Base64.NO_WRAP)
                        }
                    } catch (_: Throwable) { null } finally {
                        JarvisBackgroundService.isForegroundMicBusy = false
                    }
                    if (wavB64 == null) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            android.widget.Toast.makeText(this@AssistantAccessibilityService, "לא נקלט שמע לזיהוי", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        return@launch
                    }
                    val parts = JSONArray()
                        .put(JSONObject().put("text", "האזן לקטע האודיו הזה בסגנון Shazam. זהה את שם השיר והזמר וחפש בגוגל קישור יוטיוב מדויק. החזר:\nSONG: שם השיר - שם הזמר\nYT_URL: https://www.youtube.com/watch?v=..."))
                        .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/wav").put("data", wavB64)))
                    val contents = JSONArray().put(JSONObject().put("role", "user").put("parts", parts))
                    val raw = apiClient.generateContent(key, prefs.modelName.ifBlank { "gemini-2.5-flash" }, "אתה תחליף Shazam מתקדם המזהה שירים ומאתר יוטיוב.", contents, searchTool, true).getOrNull()?.text.orEmpty()
                    song = Regex("SONG:\\s*(.+)").find(raw)?.groupValues?.get(1)?.trim().orEmpty()
                    ytUrl = Regex("YT_URL:\\s*(https?://\\S+)").find(raw)?.groupValues?.get(1)?.trim().orEmpty()
                }

                if (song.isBlank()) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        android.widget.Toast.makeText(this@AssistantAccessibilityService, "שזם לא הצליח לזהות את השיר", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                val finalYtUrl = ytUrl.ifBlank {
                    "https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(song, "UTF-8")
                }
                val ytIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(finalYtUrl)).apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val ytPi = android.app.PendingIntent.getActivity(
                    this@AssistantAccessibilityService,
                    8812,
                    ytIntent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
                val nm = getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                val chId = "jarvis_shazam_bg"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    nm.createNotificationChannel(android.app.NotificationChannel(chId, "שזם ברקע", android.app.NotificationManager.IMPORTANCE_HIGH))
                }
                val notif = androidx.core.app.NotificationCompat.Builder(this@AssistantAccessibilityService, chId)
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle("🎵 זוהה: $song")
                    .setContentText("לפתוח ביוטיוב?")
                    .setContentIntent(ytPi)
                    .addAction(0, "פתח ביוטיוב", ytPi)
                    .setAutoCancel(true)
                    .build()
                nm.notify(8812, notif)

                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    android.widget.Toast.makeText(this@AssistantAccessibilityService, "🎵 $song — לפתוח ביוטיוב?", android.widget.Toast.LENGTH_LONG).show()
                }
                if (!botPlaying) {
                    if (bgVoiceMgr == null) bgVoiceMgr = com.aiassistant.device.voice.VoiceManager(this@AssistantAccessibilityService)
                    bgVoiceMgr?.speak("זיהיתי את השיר $song. רוצה שאפתח אותו ביוטיוב?", instantLocal = true)
                }
            } catch (_: Throwable) {
                JarvisBackgroundService.isForegroundMicBusy = false
            }
        }
    }

    private var bgScreenJob: kotlinx.coroutines.Job? = null
    private var bgBannerView: android.view.View? = null

    private fun showOutsideExplainBanner(text: String) {
        try {
            val wm = getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
            bgBannerView?.let { try { wm.removeViewImmediate(it) } catch (_: Throwable) {} }
            val density = resources.displayMetrics.density
            val pad = (14 * density).toInt()
            val tv = android.widget.TextView(this).apply {
                this.text = text
                setTextColor(android.graphics.Color.WHITE)
                textSize = 14f
                setPadding(pad, pad, pad, pad)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xEB101828.toInt())
                    cornerRadius = 16 * density
                    setStroke((1 * density).toInt(), 0xFF38BDF8.toInt())
                }
                setOnClickListener {
                    try { wm.removeViewImmediate(this) } catch (_: Throwable) {}
                    if (bgBannerView === this) bgBannerView = null
                }
            }
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                android.view.WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            }
            val lp = android.view.WindowManager.LayoutParams(
                android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                android.graphics.PixelFormat.TRANSLUCENT
            ).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
                y = (42 * density).toInt()
            }
            wm.addView(tv, lp)
            bgBannerView = tv
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                try { wm.removeViewImmediate(tv) } catch (_: Throwable) {}
                if (bgBannerView === tv) bgBannerView = null
            }, 11000L)
        } catch (_: Throwable) {
            android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun triggerBackgroundScreenExplain(userQuestion: String = "") {
        bgScreenJob?.cancel()
        android.widget.Toast.makeText(this, "👁️ בודק מה על המסך...", android.widget.Toast.LENGTH_SHORT).show()
        bgScreenJob = serviceBgScope.launch {
            try {
                val b64 = try { captureScreenVisualBase64() } catch (_: Throwable) { null }
                val txt = try { dumpScreenTree().toString() } catch (_: Throwable) { "" }
                val prefs = com.aiassistant.device.data.PreferencesManager(this@AssistantAccessibilityService)
                val key = prefs.getPrimaryApiKey()
                if (key.isBlank()) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        showOutsideExplainBanner("נדרש מפתח Gemini API בהגדרות")
                    }
                    return@launch
                }
                val qHint = if (userQuestion.isNotBlank()) "המשתמש שאל: '$userQuestion'. ענה ישירות על השאלה לפי מה שרואים על המסך, " else ""
                val parts = JSONArray()
                if (!b64.isNullOrBlank()) {
                    parts.put(JSONObject().put("text", "${qHint}הסבר בקצרה ובעברית טבעית (2-3 משפטים, בלי כוכביות או סימני עיצוב) מה המשתמש רואה כרגע על המסך, ומה המידע או הפעולה המרכזית שם."))
                    parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", b64)))
                } else {
                    parts.put(JSONObject().put("text", "${qHint}הסבר בקצרה ובעברית טבעית (2-3 משפטים) מה מופיע כרגע על המסך לפי הטקסט הבא: ${txt.take(2500)}"))
                }
                val contents = JSONArray().put(JSONObject().put("role", "user").put("parts", parts))
                val res = com.aiassistant.device.agent.GeminiApiClient().generateContent(
                    apiKey = key,
                    model = prefs.modelName.ifBlank { "gemini-2.5-flash" },
                    systemInstruction = "אתה ג'ארוויס. הסבר בקצרה, בצורה ישירה וברורה בעברית מה מופיע על המסך.",
                    contents = contents,
                    tools = JSONArray(),
                    disableThinking = true
                )
                val ans = res.getOrNull()?.text?.trim().orEmpty().ifBlank { "לא הצלחתי לנתח את המסך כרגע." }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    showOutsideExplainBanner("👁️ $ans")
                }
                if (bgVoiceMgr == null) bgVoiceMgr = com.aiassistant.device.voice.VoiceManager(this@AssistantAccessibilityService)
                bgVoiceMgr?.speak(ans.take(260), instantLocal = true)
            } catch (_: Throwable) {}
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    private fun setupCornerMusicGestures() {
        try {
            val wm = getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
            cornerViews.forEach { try { wm.removeViewImmediate(it) } catch (_: Throwable) {} }
            cornerViews.clear()
            val density = resources.displayMetrics.density
            val sizeW = (64 * density).toInt().coerceAtLeast(110)
            val sizeH = (84 * density).toInt().coerceAtLeast(140)
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                android.view.WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            }
            listOf(
                "tl" to (android.view.Gravity.TOP or android.view.Gravity.LEFT),
                "tr" to (android.view.Gravity.TOP or android.view.Gravity.RIGHT),
                "bl" to (android.view.Gravity.BOTTOM or android.view.Gravity.LEFT),
                "br" to (android.view.Gravity.BOTTOM or android.view.Gravity.RIGHT)
            ).forEach { (cornerId, grav) ->
                val v = android.view.View(this).apply {
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    var downX = 0f
                    var downY = 0f
                    var fired = false
                    setOnTouchListener { _, ev ->
                        when (ev.actionMasked) {
                            android.view.MotionEvent.ACTION_DOWN -> {
                                downX = ev.rawX
                                downY = ev.rawY
                                fired = false
                                return@setOnTouchListener true
                            }
                            android.view.MotionEvent.ACTION_MOVE, android.view.MotionEvent.ACTION_UP -> {
                                if (!fired) {
                                    val dx = ev.rawX - downX
                                    val dy = ev.rawY - downY
                                    val gestureOk = when (cornerId) {
                                        "tl" -> (dy > 55f && dx > 30f)
                                        "tr" -> (dy > 55f && dx < -30f)
                                        "bl" -> (dy < -40f)
                                        "br" -> (dy < -40f)
                                        else -> false
                                    }
                                    val now = System.currentTimeMillis()
                                    if (gestureOk && now - lastCornerTriggerMs > 1000L) {
                                        fired = true
                                        lastCornerTriggerMs = now
                                        when (cornerId) {
                                            "tl" -> triggerBackgroundShazamToggle()
                                            "tr" -> {
                                                val msg = if (!com.aiassistant.device.tools.InternalMusicPlayer.isPlayingNow) {
                                                    com.aiassistant.device.tools.InternalMusicPlayer.playShuffle(this@AssistantAccessibilityService)
                                                    "🎵 המוזיקה הודלקה"
                                                } else {
                                                    com.aiassistant.device.tools.InternalMusicPlayer.stop(this@AssistantAccessibilityService)
                                                    "⏹️ המוזיקה הופסקה"
                                                }
                                                android.widget.Toast.makeText(this@AssistantAccessibilityService, msg, android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                            "bl" -> {
                                                val intent = android.content.Intent(this@AssistantAccessibilityService, com.aiassistant.device.MainActivity::class.java).apply {
                                                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                                    putExtra("open_tab", 1)
                                                    putExtra("jarvis_action", "ar_radar")
                                                }
                                                startActivity(intent)
                                            }
                                            "br" -> triggerBackgroundScreenExplain()
                                        }
                                    }
                                }
                                return@setOnTouchListener true
                            }
                        }
                        false
                    }
                }
                val lp = android.view.WindowManager.LayoutParams(
                    sizeW,
                    sizeH,
                    overlayType,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    android.graphics.PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = grav
                    x = 0
                    y = 0
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && (cornerId == "bl" || cornerId == "br")) {
                    v.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                        if (view.width > 0 && view.height > 0) {
                            view.systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, view.width, view.height))
                        }
                    }
                }
                wm.addView(v, lp)
                cornerViews.add(v)
            }
        } catch (_: Throwable) {}
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastUserActivityMs = System.currentTimeMillis()
        val pkg = event?.packageName?.toString() ?: return
        if (pkg.isNotBlank() &&
            pkg != "com.aiassistant.device" &&
            pkg != "com.android.systemui" &&
            pkg != "com.google.android.apps.dynamite" &&
            !pkg.contains("launcher", ignoreCase = true) &&
            !pkg.contains("inputmethod", ignoreCase = true)
        ) {
            lastForegroundPackage = pkg
            lastForegroundTimestampMs = System.currentTimeMillis()
        }
        // Lightweight 0ms Auto-Ad-Skipper across all apps (throttled every 600ms)
        val now = System.currentTimeMillis()
        val lowPkg = pkg.lowercase()
        val isVideoApp = lowPkg.contains("musically") || lowPkg.contains("trill") || lowPkg.contains("tiktok") ||
            lowPkg.contains("instagram") || lowPkg.contains("youtube") || lowPkg.contains("facebook")
        if (isVideoApp && now - lastVideoHintCheckMs >= 1200L) {
            lastVideoHintCheckMs = now
            val liveRoot = rootInActiveWindow
            val rootPkg = liveRoot?.packageName?.toString()?.lowercase().orEmpty()
            if (liveRoot != null && rootPkg == lowPkg && !rootPkg.contains("systemui") && !rootPkg.contains("aiassistant")) {
                val hint = extractSongHintFromNode(liveRoot)
                if (hint.isNotBlank()) {
                    lastVideoSongHint = hint
                    lastVideoSongHintMs = now
                }
            }
        }
        if (pkg !in setOf("com.aiassistant.device", "com.android.settings", "com.google.android.apps.bard", "com.termux") && !pkg.contains("inputmethod") && now - lastAdCheckMs >= 600L) {
            lastAdCheckMs = now
            trySkipAd(pkg)
        }
    }

    fun forceSkipAdNow() {
        trySkipAd(getActivePackage())
    }

    fun tapCornerAdClose() {
        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()
        tapAt(w * 0.93f, h * 0.055f)
    }

    fun clickSearchIconByViewId(): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = findNodeByViewId(root, "search") ?: return false
        clickOrTapNode(node)
        return true
    }

    private fun trySkipAd(pkg: String) {
        try {
            val roots = mutableListOf<AccessibilityNodeInfo>()
            try {
                windows?.forEach { w -> w.root?.let { roots.add(it) } }
            } catch (_: Throwable) {}
            rootInActiveWindow?.let { if (it !in roots) roots.add(it) }
            if (roots.isEmpty()) return

            val alwaysSkip = listOf("דלג על המודעה", "דלג על מודעות", "דלג על מודעה", "דילוג", "המשך לאפליקציה", "Continue to app", "לא תודה", "No thanks", "Skip Ad", "Skip Ads", "סגור מודעה", "Close ad", "✕", "×")
            val adIds = listOf("skip_ad", "ad_skip", "tt_video_ad_close", "interstitial_close", "ia_tv_close_button", "mbridge_iv_close")
            for (root in roots) {
                for (idPart in adIds) {
                    val idNode = findNodeByViewId(root, idPart)
                    if (idNode != null) {
                        clickOrTapNode(idNode)
                        return
                    }
                }
                for (lbl in alwaysSkip) {
                    val node = findNodeByText(root, lbl, skipEditable = true)
                    if (node != null) {
                        clickOrTapNode(node)
                        return
                    }
                }
                val isVideoApp = pkg == "com.google.android.youtube" || pkg == "com.zhiliaoapp.musically"
                val hasAdContext = isVideoApp || findNodeByText(root, "מודעה", true) != null || findNodeByText(root, "Sponsored", true) != null || findNodeByText(root, "ממומן", true) != null
                if (hasAdContext) {
                    for (lbl in listOf("דלג", "Skip", "סגור", "Close")) {
                        val node = findExactNodeByText(root, lbl)
                        if (node != null) {
                            clickOrTapNode(node)
                            return
                        }
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    private fun findNodeByViewId(node: AccessibilityNodeInfo, idPart: String): AccessibilityNodeInfo? {
        val vid = node.viewIdResourceName?.lowercase().orEmpty()
        if (vid.contains(idPart)) return node
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { c -> findNodeByViewId(c, idPart)?.let { return it } }
        }
        return null
    }

    private fun findExactNodeByText(node: AccessibilityNodeInfo, exact: String): AccessibilityNodeInfo? {
        if (!node.isEditable) {
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (t.equals(exact, ignoreCase = true) || d.equals(exact, ignoreCase = true)) return node
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { c -> findExactNodeByText(c, exact)?.let { return it } }
        }
        return null
    }

    private fun clickOrTapNode(target: AccessibilityNodeInfo) {
        var clickable: AccessibilityNodeInfo? = target
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent
        }
        if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        val rect = Rect()
        target.getBoundsInScreen(rect)
        tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        try {
            val wm = getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
            cornerViews.forEach { try { wm.removeViewImmediate(it) } catch (_: Throwable) {} }
            cornerViews.clear()
        } catch (_: Throwable) {}
        if (instance === this) instance = null
    }

    fun dumpScreenTree(): JSONObject {
        val root = rootInActiveWindow
            ?: return JSONObject().put("error", "No active window available.")
        val nodes = JSONArray()
        collectNodes(root, nodes, depth = 0)
        return JSONObject().apply {
            put("packageName", root.packageName?.toString() ?: "")
            put("elementCount", nodes.length())
            put("elements", nodes)
        }
    }

    private fun collectNodes(node: AccessibilityNodeInfo, out: JSONArray, depth: Int) {
        if (out.length() >= 120 || depth > 14) return
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        if (text.isNotBlank() || desc.isNotBlank() || node.isClickable || node.isEditable) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            out.put(JSONObject().apply {
                if (text.isNotBlank()) put("text", text)
                if (desc.isNotBlank()) put("desc", desc)
                put("class", node.className?.toString()?.substringAfterLast('.') ?: "")
                put("clickable", node.isClickable)
                put("editable", node.isEditable)
                put("centerX", rect.centerX())
                put("centerY", rect.centerY())
            })
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child -> collectNodes(child, out, depth + 1) }
        }
    }

    fun getActivePackage(): String = rootInActiveWindow?.packageName?.toString().orEmpty()

    private fun extractSongHintFromNode(root: AccessibilityNodeInfo): String {
        val rootPkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (rootPkg.contains("systemui") || rootPkg.contains("aiassistant") || rootPkg.contains("launcher")) return ""
        val uiJunkExact = setOf(
            "בית", "חברים", "יצירה", "תיבת דואר נכנס", "פרופיל", "חיפוש", "קהילה", "במעקב", "עבורך",
            "מועדפים", "שמורים", "לייק", "תגובות", "שיתוף", "הוסף", "עקוב", "שידור חי",
            "סרטון", "סרטון חדש", "סרטונים", "שיר", "מוזיקה", "צליל", "סאונד", "הפעלה", "השהיה", "עצירה",
            "video", "videos", "clip", "reel", "short", "song", "sound", "audio", "music", "play", "pause",
            "home", "friends", "create", "inbox", "profile", "search", "community", "following", "for you",
            "like", "comment", "comments", "share", "follow", "live", "shop", "discover", "reels", "shorts"
        )
        val musicIdHits = LinkedHashSet<String>()
        val captionHits = LinkedHashSet<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 280) {
            val node = queue.removeFirst()
            visited++
            val nPkg = node.packageName?.toString()?.lowercase().orEmpty()
            if (nPkg.contains("systemui") || nPkg.contains("aiassistant")) continue
            val vid = node.viewIdResourceName?.lowercase().orEmpty()
            val isMusicNode = vid.contains("music") || vid.contains("sound") || vid.contains("song") ||
                vid.contains("audio") || vid.contains("track") || vid.contains("marquee")
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            for (s in listOf(t, d)) {
                val sl = s.lowercase().trim()
                val isJunk = sl in uiJunkExact ||
                    sl.contains("j.a.r.v.i.s") || sl.contains("פעיל ברקע") || sl.contains("הסבר מסך") ||
                    sl.contains("bluetooth") || sl.contains("wi-fi") || sl.contains("wifi") ||
                    sl.contains("סוללה") || sl.contains("חיסכון") || sl.contains("ניקוי הכול") ||
                    sl.contains("עמוד הבית") || sl.contains("תיבת דואר") || sl.contains("העלה סרטון") ||
                    sl.startsWith("לייק") || sl.startsWith("תגובה") || sl.startsWith("שיתוף") ||
                    s.matches(Regex("^[0-9,.]+[KkMm]?$")) ||
                    s.matches(Regex("^[0-9]{1,3}%[.]?$"))
                if (s.length in 3..140 && !isJunk) {
                    if (isMusicNode || sl.contains("♫") || sl.contains("🎵") || sl.contains("🎶") ||
                        sl.contains("צליל מקורי") || sl.contains("original sound") || sl.contains("סאונד")
                    ) {
                        musicIdHits.add(s)
                    } else if (s.length >= 6) {
                        captionHits.add(s)
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        if (musicIdHits.isNotEmpty()) {
            return musicIdHits.take(4).joinToString(" | ").take(320)
        }
        val dashOrArtist = captionHits.filter { it.contains(" - ") || it.contains("שיר") || it.contains("music", true) }
        if (dashOrArtist.isNotEmpty()) {
            return dashOrArtist.take(3).joinToString(" | ").take(320)
        }
        return ""
    }

    fun extractActiveVideoSongHint(): String {
        try {
            val allWindows = windows.orEmpty()
            for (w in allWindows) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString()?.lowercase().orEmpty()
                val isVideoApp = pkg.contains("musically") || pkg.contains("trill") || pkg.contains("tiktok") ||
                    pkg.contains("instagram") || pkg.contains("youtube") || pkg.contains("facebook")
                if (isVideoApp) {
                    val hint = extractSongHintFromNode(r)
                    if (hint.isNotBlank()) {
                        lastVideoSongHint = hint
                        lastVideoSongHintMs = System.currentTimeMillis()
                        return hint
                    }
                }
            }
        } catch (_: Throwable) {}
        val root = rootInActiveWindow
        if (root != null) {
            val pkg = root.packageName?.toString()?.lowercase().orEmpty()
            val isVideoApp = pkg.contains("musically") || pkg.contains("trill") || pkg.contains("tiktok") ||
                pkg.contains("instagram") || pkg.contains("youtube") || pkg.contains("facebook")
            if (isVideoApp) {
                val hint = extractSongHintFromNode(root)
                if (hint.isNotBlank()) {
                    lastVideoSongHint = hint
                    lastVideoSongHintMs = System.currentTimeMillis()
                    return hint
                }
            }
        }
        if (lastVideoSongHint.isNotBlank() && System.currentTimeMillis() - lastVideoSongHintMs < 90_000L) {
            return lastVideoSongHint
        }
        return ""
    }

    fun hasEditableField(): Boolean {
        val root = rootInActiveWindow ?: return false
        return findFirstEditable(root) != null
    }

    fun isBottomBoxEmpty(): Boolean {
        val root = getPackageRootOrActive("dynamite") ?: return false
        val bottom = findLastEditable(root) ?: return false
        val t = bottom.text?.toString().orEmpty().trim()
        val hint = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            bottom.hintText?.toString().orEmpty().trim()
        } else ""
        return t.isEmpty() || (hint.isNotEmpty() && t == hint) || t.contains("ההיסטוריה")
    }

    fun hasBottomMessageBox(): Boolean {
        val root = getPackageRootOrActive("dynamite") ?: return false
        val win = Rect()
        root.getBoundsInScreen(win)
        if (win.width() <= 100) win.set(getWindowBounds())
        val bottom = findLastEditable(root) ?: return false
        val rect = Rect()
        bottom.getBoundsInScreen(rect)
        return rect.centerY() > win.top + win.height() * 0.42f
    }

    fun clickFirstYouTubeVideoMenu(): Boolean {
        val root = rootInActiveWindow ?: return false
        val wb = Rect()
        root.getBoundsInScreen(wb)
        val minY = wb.top + (wb.height() * 0.22f).toInt()
        val maxY = wb.top + (wb.height() * 0.85f).toInt()

        fun subtreeHasAd(node: AccessibilityNodeInfo): Boolean {
            val txt = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (txt.contains("ממומן") || desc.contains("ממומן") ||
                txt.contains("Sponsored", ignoreCase = true) || desc.contains("Sponsored", ignoreCase = true)) {
                return true
            }
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                if (subtreeHasAd(c)) return true
            }
            return false
        }

        val candidates = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        fun scan(n: AccessibilityNodeInfo) {
            if (n.isVisibleToUser && n.isClickable) {
                val desc = n.contentDescription?.toString().orEmpty()
                if (desc.contains("תפריט פעולות") || desc.contains("אפשרויות נוספות") ||
                    desc.contains("עוד פעולות") || desc.contains("תפריט") ||
                    desc.contains("Action menu", ignoreCase = true) || desc.contains("More options", ignoreCase = true) ||
                    desc.contains("More actions", ignoreCase = true)) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (r.centerY() in minY..maxY) {
                        var isAd = false
                        var p = n.parent
                        var steps = 0
                        while (p != null && steps < 4) {
                            if (subtreeHasAd(p)) { isAd = true; break }
                            p = p.parent
                            steps++
                        }
                        if (!isAd) candidates.add(r.centerY() to n)
                    }
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { scan(it) }
            }
        }
        scan(root)
        val best = candidates.minByOrNull { it.first }?.second
        if (best != null) {
            clickOrTapNode(best)
            return true
        }
        return false
    }

    fun clickGoogleChatBottomTab(isSpaces: Boolean): Boolean {
        val labels = if (isSpaces) {
            listOf("מרחבים", "Spaces", "צ'אטים קבוצתיים", "קבוצות", "Groups")
        } else {
            listOf("צ'אטים אישיים", "צ'אטים", "הודעות ישירות", "Direct messages", "Chats", "Chat")
        }
        for (lbl in labels) {
            if (!clickNodeByText(lbl, skipEditable = true).has("error")) return true
        }
        val root = rootInActiveWindow ?: return false
        val wb = Rect()
        root.getBoundsInScreen(wb)
        val minY = wb.top + (wb.height() * 0.83f).toInt()
        val minX = wb.left + (wb.width() * 0.28f).toInt()
        val maxX = wb.left + (wb.width() * 0.90f).toInt()
        val navNodes = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        fun collectBottomNav(n: AccessibilityNodeInfo) {
            if (n.isVisibleToUser && n.isClickable) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.centerY() >= minY && r.centerX() in minX..maxX && r.width() < wb.width() * 0.25f) {
                    navNodes.add(r.centerX() to n)
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { collectBottomNav(it) }
            }
        }
        collectBottomNav(root)
        // In RTL Hebrew Google Chat bottom pill: rightmost=Home(0), 2nd from right=Personal Chats(1), 3rd from right=Spaces(2)
        val sortedRtl = navNodes.sortedByDescending { it.first }
        val targetIdx = if (isSpaces) 2 else 1
        if (sortedRtl.size > targetIdx) {
            clickOrTapNode(sortedRtl[targetIdx].second)
            return true
        }
        val tapX = wb.left + wb.width() * (if (isSpaces) 0.53f else 0.66f)
        val tapY = wb.top + wb.height() * 0.90f
        tapAt(tapX, tapY)
        return true
    }

    fun isChatHeaderMatching(query: String): Boolean {
        if (query.isBlank()) return false
        val root = getPackageRootOrActive("dynamite") ?: return false
        val win = Rect()
        root.getBoundsInScreen(win)
        if (win.width() <= 100) win.set(getWindowBounds())
        val maxY = (win.top + win.height() * 0.28f).toInt()
        fun scanHeader(n: AccessibilityNodeInfo): Boolean {
            val t = n.text?.toString().orEmpty()
            val d = n.contentDescription?.toString().orEmpty()
            if (t.contains(query, ignoreCase = true) || d.contains(query, ignoreCase = true)) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.centerY() <= maxY) return true
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                if (scanHeader(c)) return true
            }
            return false
        }
        return scanHeader(root)
    }

    fun clickChatListContact(query: String): Boolean {
        if (query.isBlank() || hasBottomMessageBox()) return false
        val root = getPackageRootOrActive("dynamite") ?: rootInActiveWindow ?: return false
        val win = Rect()
        root.getBoundsInScreen(win)
        if (win.width() <= 100) win.set(getWindowBounds())
        val minY = (win.top + win.height() * 0.17f).toInt()
        val maxY = (win.top + win.height() * 0.85f).toInt()
        var found: AccessibilityNodeInfo? = null
        fun scan(n: AccessibilityNodeInfo) {
            if (found != null) return
            if (n.isVisibleToUser && !n.isEditable) {
                val t = n.text?.toString().orEmpty()
                val d = n.contentDescription?.toString().orEmpty()
                if (t.contains(query, ignoreCase = true) || d.contains(query, ignoreCase = true)) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (r.centerY() in minY..maxY) {
                        found = n
                        return
                    }
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { scan(it) }
            }
        }
        scan(root)
        val target = found ?: return false
        clickOrTapNode(target)
        return true
    }

    fun clickFirstEditable(): Boolean {
        val root = rootInActiveWindow ?: return false
        fun findEd(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (n.isVisibleToUser && n.isEditable) return n
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { findEd(it)?.let { res -> return res } }
            }
            return null
        }
        val ed = findEd(root) ?: return false
        clickOrTapNode(ed)
        return true
    }

    fun clickBottomSendButton(): Boolean {
        val root = getPackageRootOrActive("dynamite") ?: return false
        val win = Rect()
        root.getBoundsInScreen(win)
        if (win.width() <= 100) win.set(getWindowBounds())
        val minY = (win.top + win.height() * 0.28f).toInt()
        val sendLabels = listOf("שליחת הודעה", "שלח הודעה", "שליחה", "שלח", "Send message", "Send")
        for (lbl in sendLabels) {
            val node = findBottomNodeByText(root, lbl, minY)
            if (node != null) {
                clickOrTapNode(node)
                return true
            }
        }
        return false
    }

    private fun findBottomNodeByText(node: AccessibilityNodeInfo, query: String, minY: Int): AccessibilityNodeInfo? {
        if (!node.isEditable) {
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (text.contains(query, ignoreCase = true) || desc.contains(query, ignoreCase = true)) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.centerY() >= minY) return node
            }
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { c -> findBottomNodeByText(c, query, minY)?.let { return it } }
        }
        return null
    }

    fun tapNextToBottomBox() {
        val root = getPackageRootOrActive("dynamite") ?: return
        val win = Rect()
        root.getBoundsInScreen(win)
        if (win.width() <= 100) win.set(getWindowBounds())
        val bottom = findLastEditable(root) ?: return
        val editRect = Rect()
        bottom.getBoundsInScreen(editRect)
        val isRtl = resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL ||
            editRect.left > win.left + win.width() * 0.15f
        val candidates = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        fun collectNearY(node: AccessibilityNodeInfo) {
            if (node.isVisibleToUser && node.isClickable && !node.isEditable) {
                val r = Rect()
                node.getBoundsInScreen(r)
                val desc = node.contentDescription?.toString().orEmpty()
                val isEmoji = desc.contains("אימוג", ignoreCase = true) || desc.contains("emoji", ignoreCase = true) || desc.contains("סמיילי")
                if (!isEmoji && kotlin.math.abs(r.centerY() - editRect.centerY()) < 80 && r.width() in 24..190) {
                    if (isRtl && r.centerX() < editRect.left) candidates.add(r.centerX() to node)
                    if (!isRtl && r.centerX() > editRect.right) candidates.add(r.centerX() to node)
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { collectNearY(it) }
            }
        }
        collectNearY(root)
        // Pick the OUTERMOST icon (leftmost in RTL, rightmost in LTR) so we NEVER tap Emoji inside the input pill
        val sendIcon = if (isRtl) candidates.minByOrNull { it.first }?.second else candidates.maxByOrNull { it.first }?.second
        if (sendIcon != null) {
            clickOrTapNode(sendIcon)
            return
        }
        val targetX = if (isRtl) (win.left + win.width() * 0.07f) else (win.right - win.width() * 0.07f)
        tapAt(targetX, editRect.centerY().toFloat())
    }

    private fun getPackageRootOrActive(pkgHint: String): AccessibilityNodeInfo? {
        try {
            for (w in windows) {
                val r = w.root ?: continue
                if (r.packageName?.toString()?.contains(pkgHint, ignoreCase = true) == true) return r
            }
        } catch (_: Throwable) {}
        return rootInActiveWindow
    }

    fun scrollForwardInPackage(pkgHint: String): Boolean {
        val root = getPackageRootOrActive(pkgHint) ?: return false
        fun findScrollable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (n.isScrollable) return n
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                val found = findScrollable(c)
                if (found != null) return found
            }
            return null
        }
        return findScrollable(root)?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
    }

    fun clickContactResultBelowSearch(query: String): Boolean {
        val root = getPackageRootOrActive("dynamite") ?: return false
        val win = Rect()
        root.getBoundsInScreen(win)
        if (win.width() <= 100 || win.height() <= 100) {
            val wb = getWindowBounds()
            win.set(wb)
        }
        val editable = findFirstEditable(root)
        val edRect = Rect()
        val minY = if (editable != null) {
            editable.getBoundsInScreen(edRect)
            maxOf(edRect.bottom + 6, (win.top + win.height() * 0.11f).toInt())
        } else {
            (win.top + win.height() * 0.11f).toInt()
        }
        val maxY = (win.top + win.height() * 0.98f).toInt()
        val node = findContactRowNode(root, query, minY, maxY) ?: return false
        var clickable: AccessibilityNodeInfo? = node
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent
        }
        if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        clickOrTapNode(node)
        return true
    }

    private fun findContactRowNode(node: AccessibilityNodeInfo, query: String, minY: Int, maxY: Int): AccessibilityNodeInfo? {
        if (!node.isEditable) {
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val combined = "$text $desc"
            if (combined.contains(query, ignoreCase = true) &&
                !combined.contains("חפש", ignoreCase = true) &&
                !combined.contains("search", ignoreCase = true) &&
                !combined.contains("בהודעות", ignoreCase = true)
            ) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.centerY() in minY..maxY) return node
            }
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { c -> findContactRowNode(c, query, minY, maxY)?.let { return it } }
        }
        return null
    }

    fun clickLinkBelowSearchBar(query: String): Boolean {
        val root = rootInActiveWindow
        val win = getWindowBounds()
        if (root != null) {
            val minY = (win.top + win.height() * 0.24f).toInt()
            val node = findBottomNodeByText(root, query, minY)
                ?: findBottomNodeByText(root, "http", minY)
            if (node != null) {
                clickOrTapNode(node)
                return true
            }
        }
        // Fallback: tap #1 organic Google search result position
        tapAt(win.centerX().toFloat(), win.top + win.height() * 0.36f)
        return true
    }

    fun clickSmallTopCornerButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val win = getWindowBounds()
        val maxY = (win.top + win.height() * 0.14f).toInt()
        val node = findSmallClickableInTop(root, maxY) ?: return false
        clickOrTapNode(node)
        return true
    }

    private fun findSmallClickableInTop(node: AccessibilityNodeInfo, maxY: Int): AccessibilityNodeInfo? {
        if (node.isClickable && !node.isEditable) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.centerY() in 10..maxY && r.width() in 24..160 && r.height() in 24..160) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { c -> findSmallClickableInTop(c, maxY)?.let { return it } }
        }
        return null
    }

    fun submitTopSearchFallback() {
        val root = rootInActiveWindow ?: return
        val win = getWindowBounds()
        val topEdit = findFirstEditable(root) ?: return
        val rect = Rect()
        topEdit.getBoundsInScreen(rect)
        val btnX = if (rect.left - win.left > win.width() * 0.12f) (rect.left - 55f) else (win.right - 55f)
        tapAt(btnX, rect.centerY().toFloat())
        Thread.sleep(150)
        tapAt(win.centerX().toFloat(), (rect.bottom + 95).toFloat())
    }

    fun tapNodeByText(query: String): JSONObject {
        val root = rootInActiveWindow
            ?: return JSONObject().put("error", "No active window.")
        val target = findNodeByText(root, query, skipEditable = true)
            ?: return JSONObject().put("error", "No UI element found matching '$query'.")
        val rect = Rect()
        target.getBoundsInScreen(rect)
        return tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    fun clickNodeByText(query: String, skipEditable: Boolean = true): JSONObject {
        val root = rootInActiveWindow
            ?: return JSONObject().put("error", "No active window.")
        val target = findNodeByText(root, query, skipEditable)
            ?: return JSONObject().put("error", "No UI element found matching '$query'.")

        var clickable: AccessibilityNodeInfo? = target
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent
        }
        val rect = Rect()
        target.getBoundsInScreen(rect)
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isNotBlank()) {
            nodeCoordsCache["$pkg::${query.lowercase()}"] = rect.centerX().toFloat() to rect.centerY().toFloat()
        }
        if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return JSONObject().put("status", "clicked").put("text", query)
        }
        return tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    private fun findNodeByText(node: AccessibilityNodeInfo, query: String, skipEditable: Boolean = true): AccessibilityNodeInfo? {
        if (!(skipEditable && node.isEditable)) {
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (text.contains(query, ignoreCase = true) || desc.contains(query, ignoreCase = true)) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                findNodeByText(child, query, skipEditable)?.let { return it }
            }
        }
        return null
    }

    fun tapAt(x: Float, y: Float): JSONObject {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        val dispatched = dispatchGesture(gesture, null, null)
        return JSONObject().put("status", if (dispatched) "tapped" else "failed")
            .put("x", x).put("y", y)
    }

    fun longPressAt(x: Float, y: Float): JSONObject {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 650))
            .build()
        val dispatched = dispatchGesture(gesture, null, null)
        return JSONObject().put("status", if (dispatched) "long_pressed" else "failed")
    }

    fun moveCurrentAppToFreeform(appLabelHint: String = ""): Boolean {
        return try {
            performGlobal("recents")
            Thread.sleep(220)
            val w = resources.displayMetrics.widthPixels.toFloat()
            val h = resources.displayMetrics.heightPixels.toFloat()
            var menuOpened = false
            if (appLabelHint.isNotBlank()) {
                val root = rootInActiveWindow
                val iconNode = if (root != null) findNodeByText(root, appLabelHint, skipEditable = true) else null
                if (iconNode != null) {
                    val r = Rect()
                    iconNode.getBoundsInScreen(r)
                    if (r.centerY() < h * 0.35f) {
                        clickOrTapNode(iconNode)
                        Thread.sleep(200)
                        menuOpened = true
                    }
                }
            }
            if (!menuOpened) {
                // Tap the app icon at the very top of the card (~11% height)
                tapAt(w * 0.50f, h * 0.115f)
                Thread.sleep(200)
            }
            if (!clickNodeByText("מצב חופשי", skipEditable = true).has("error") ||
                !clickNodeByText("Freeform", skipEditable = true).has("error")
            ) {
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float): JSONObject {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 300))
            .build()
        val dispatched = dispatchGesture(gesture, null, null)
        return JSONObject().put("status", if (dispatched) "swiped" else "failed")
    }

    fun getWindowBounds(): Rect {
        val r = Rect()
        val root = rootInActiveWindow
        if (root != null) {
            root.getBoundsInScreen(r)
            if (r.width() > 100 && r.height() > 100) return r
        }
        return Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
    }

    fun getScreenWidth(): Float = getWindowBounds().width().toFloat()
    fun getScreenHeight(): Float = getWindowBounds().height().toFloat()

    fun typeIntoFocusedOrEditable(text: String, submitSearch: Boolean = false, bottomOnly: Boolean = false): JSONObject {
        val root = (if (bottomOnly) getPackageRootOrActive("dynamite") else rootInActiveWindow)
            ?: return JSONObject().put("error", "No active window.")
        val bottomEdit = findLastEditable(root)
        val winBounds = Rect()
        root.getBoundsInScreen(winBounds)
        if (winBounds.width() <= 100) winBounds.set(getWindowBounds())
        val editable = if (bottomOnly && bottomEdit != null) {
            val r = Rect()
            bottomEdit.getBoundsInScreen(r)
            if (r.centerY() > winBounds.top + winBounds.height() * 0.35f) bottomEdit else bottomEdit
        } else {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: bottomEdit ?: findFirstEditable(root)
        } ?: return JSONObject().put("error", "No editable input field found on screen.")

        if (!bottomOnly) {
            editable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok && submitSearch && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            editable.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return JSONObject().put("status", if (ok) "typed" else "failed").put("text", text)
    }

    fun pasteClipboardIntoFocusedOrEditable(): JSONObject {
        val root = rootInActiveWindow
            ?: return JSONObject().put("error", "No active window.")
        val editable = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findLastEditable(root)
            ?: findFirstEditable(root)
            ?: return JSONObject().put("error", "No editable input field found on screen.")

        editable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val ok = editable.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        return JSONObject().put("status", if (ok) "pasted" else "failed")
    }

    private fun findLastEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        if (node.isEditable) found = node
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                findLastEditable(child)?.let { found = it }
            }
        }
        return found
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                findFirstEditable(child)?.let { return it }
            }
        }
        return null
    }

    fun performGlobal(action: String): JSONObject {
        val code = when (action.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "split_screen" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "lock_screen" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else -1
            else -> -1
        }
        if (code == -1) return JSONObject().put("error", "Unsupported global action: $action")
        val ok = performGlobalAction(code)
        return JSONObject().put("status", if (ok) "performed" else "failed").put("action", action)
    }

    suspend fun captureScreenVisualBase64(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val deferred = CompletableDeferred<String?>()
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    try {
                        val hwBuf = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        val wrap = Bitmap.wrapHardwareBuffer(hwBuf, colorSpace)
                        hwBuf.close()
                        if (wrap == null) {
                            deferred.complete(null)
                            return
                        }
                        val swBitmap = wrap.copy(Bitmap.Config.ARGB_8888, false)
                        wrap.recycle()
                        val stream = ByteArrayOutputStream()
                        swBitmap.compress(Bitmap.CompressFormat.JPEG, 75, stream)
                        swBitmap.recycle()
                        deferred.complete(Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP))
                    } catch (e: Exception) {
                        deferred.complete(null)
                    }
                }
                override fun onFailure(errorCode: Int) {
                    deferred.complete(null)
                }
            }
        )
        return withTimeoutOrNull(8_000L) { deferred.await() }
    }

    companion object {
        @Volatile
        var instance: AssistantAccessibilityService? = null
        @Volatile
        var lastForegroundPackage: String? = null
            private set
        @Volatile
        var lastForegroundTimestampMs: Long = 0L
            private set
        @Volatile
        var lastUserActivityMs: Long = System.currentTimeMillis()
        @Volatile var pendingCornerScreenB64: String? = null
        @Volatile var pendingCornerScreenText: String? = null
        @Volatile
        private var lastAdCheckMs: Long = 0L
        val nodeCoordsCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Float, Float>>()
    }
}
