package com.aiassistant.device.ui

import android.app.Application
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aiassistant.device.agent.GeminiAgentEngine
import com.aiassistant.device.agent.GeminiApiClient
import com.aiassistant.device.agent.GeminiLiveClient
import com.aiassistant.device.agent.JarvisProactiveMonitor
import com.aiassistant.device.agent.ToolRegistry
import com.aiassistant.device.data.ChatMessage
import com.aiassistant.device.data.MemoryManager
import com.aiassistant.device.data.MessageRole
import com.aiassistant.device.data.PendingToolConfirmation
import com.aiassistant.device.data.PreferencesManager
import com.aiassistant.device.service.JarvisBackgroundService
import com.aiassistant.device.voice.VoiceManager
import com.aiassistant.device.voice.VoiceProfileManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AssistantViewModel(application: Application) : AndroidViewModel(application) {
    companion object {
        @Volatile var activeInstance: java.lang.ref.WeakReference<AssistantViewModel>? = null
    }
    val prefs = PreferencesManager(application)
    val memoryManager = MemoryManager(application)
    private val apiClient = GeminiApiClient()
    private val toolRegistry = ToolRegistry(application, prefs, apiClient, memoryManager)
    private val agentEngine = GeminiAgentEngine(apiClient, toolRegistry, memoryManager, prefs)
    val voiceManager = VoiceManager(application)
    private val proactiveMonitor = JarvisProactiveMonitor(application)
    val voiceProfile = VoiceProfileManager(application, prefs)

    private val _messages = MutableStateFlow(
        listOf(
            ChatMessage(
                role = MessageRole.ASSISTANT,
                text = "מערכות J.A.R.V.I.S. פעילות עם גישה מלאה למידע הפרטי שלך, מיקום, שיחות, התראות ושירותי Google."
            )
        )
    )
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _liveStatus = MutableStateFlow<String?>(null)
    val liveStatus: StateFlow<String?> = _liveStatus.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _dictationText = MutableStateFlow("")
    val dictationText: StateFlow<String> = _dictationText.asStateFlow()

    private val _handsFreeMode = MutableStateFlow(false)
    val handsFreeMode: StateFlow<Boolean> = _handsFreeMode

    private val _chatMode = MutableStateFlow(0)
    val chatMode: StateFlow<Int> = _chatMode
    private var currentSessionId: String = java.util.UUID.randomUUID().toString()

    fun setChatMode(mode: Int) {
        _chatMode.value = mode
        if (mode == 2 && !_handsFreeMode.value) {
            toggleHandsFreeMode()
        } else if (mode != 2 && _handsFreeMode.value) {
            toggleHandsFreeMode()
        }
    }

    fun startNewChat() {
        persistCurrentSession()
        currentSessionId = java.util.UUID.randomUUID().toString()
        clearChat()
    }

    fun getRecentChatSessions(): List<Triple<String, String, String>> = memoryManager.listGeminiSessions()

    fun loadChatSession(sessionId: String) {
        persistCurrentSession()
        currentSessionId = sessionId
        val raw = memoryManager.loadGeminiSession(sessionId)
        val arr = try { org.json.JSONArray(raw) } catch (_: Throwable) { org.json.JSONArray() }
        val loaded = mutableListOf<ChatMessage>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val r = if (o.optString("role") == "USER") MessageRole.USER else MessageRole.ASSISTANT
            loaded.add(ChatMessage(role = r, text = o.optString("text")))
        }
        if (loaded.isNotEmpty()) _messages.value = loaded
    }

    private fun persistCurrentSession() {
        val msgs = _messages.value.filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
        if (msgs.size < 2) return
        val firstUser = msgs.firstOrNull { it.role == MessageRole.USER }?.text ?: "שיחה"
        val arr = org.json.JSONArray()
        msgs.forEach { m ->
            arr.put(org.json.JSONObject().put("role", m.role.name).put("text", m.text))
        }
        memoryManager.saveGeminiSession(currentSessionId, firstUser, arr.toString())
    }

    private val _pendingConfirmation = MutableStateFlow<PendingToolConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingToolConfirmation?> = _pendingConfirmation.asStateFlow()

    private var confirmationDeferred: CompletableDeferred<Boolean>? = null
    private var activeJob: Job? = null
    private var activeUiJob: Job? = null
    private var listenJob: Job? = null
    private var monitorJob: Job? = null
    private var liveClient: GeminiLiveClient? = null
    private var preWarmedRecognizer: SpeechRecognizer? = null
    private val contactLookupCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val rxStripReturn: Regex = Regex("\\s*(?:ואז\\s+)?(?:חזור|תחזור)\\s+(?:ל|אל\\s+)?.+$")
    private val rxWhitespace: Regex = Regex("\\s+")
    private val rxReturnTarget: Regex = Regex("(?:ואז|ו)?(?:חזור|תחזור)\\s+(?:ל|אל\\s+)?(.+)$")
    private val rxAppQuery: Regex = Regex("(?:וחפש|תחפש|חפש|ותקליד|תקליד|הקלד)\\s+(.+)$")

    private var lowBatteryWarned = false
    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { apiClient.preWarm(); voiceManager.preWarmCommonPhrases() }
        viewModelScope.launch {
            while (true) {
                try {
                    val bm = getApplication<Application>().getSystemService(android.content.Context.BATTERY_SERVICE) as android.os.BatteryManager
                    val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    if (pct in 1..14 && !bm.isCharging && !lowBatteryWarned) {
                        lowBatteryWarned = true
                        val warn = "התראת מערכת, אדוני: הסוללה ירדה ל-${pct}%. מומלץ לחבר למטען."
                        _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = warn)
                        if (prefs.autoSpeakResponses) voiceManager.speak(warn)
                    } else if (pct >= 20 || bm.isCharging) {
                        lowBatteryWarned = false
                    }
                } catch (_: Throwable) {}
                kotlinx.coroutines.delay(180_000L)
            }
        }
        try {
            val app = getApplication<Application>()
            if (SpeechRecognizer.isRecognitionAvailable(app)) {
                preWarmedRecognizer = SpeechRecognizer.createSpeechRecognizer(app)
            }
        } catch (_: Throwable) {}
        com.aiassistant.device.service.DailyCouncilReceiver.scheduleDailyAt2200(getApplication())
        activeInstance = java.lang.ref.WeakReference(this)
        com.aiassistant.device.service.QuickCommandReceiver.showPersistentQuickNotification(getApplication())
        try {
            val spokenReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
                    val spoken = i?.getStringExtra("text")?.trim().orEmpty()
                    if (spoken.isNotBlank()) {
                        sendMessage(spoken)
                    }
                }
            }
            val filter = android.content.IntentFilter("com.aiassistant.device.ACTION_SPOKEN_COMMAND")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                getApplication<Application>().registerReceiver(spokenReceiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
            } else {
                getApplication<Application>().registerReceiver(spokenReceiver, filter)
            }
        } catch (_: Throwable) {}
        com.aiassistant.device.agent.WatchdogAgent(getApplication()).start {
            // Reset stale listening/running lock if stuck
        }
        try {
            val appCtx = getApplication<Application>()
            val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(appCtx, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (prefs.runWhenScreenOff && hasMic) {
                setScreenOffBackgroundService(true)
            }
        } catch (_: Throwable) {}
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            com.aiassistant.device.tools.MusicYouTubeBridge(getApplication()).syncAndCheck(forceCheck = false)
        }
        try {
            val obs = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        com.aiassistant.device.tools.MusicYouTubeBridge(getApplication()).syncAndCheck(forceCheck = false)
                    }
                }
            }
            getApplication<Application>().contentResolver.registerContentObserver(
                android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                obs
            )
        } catch (_: Throwable) {}
        startProactiveMonitoring()
    }

    fun setFloatingHud(enabled: Boolean) {
        prefs.floatingHudEnabled = enabled
        val app = getApplication<Application>()
        val svc = Intent(app, com.aiassistant.device.service.JarvisOverlayService::class.java)
        if (enabled) app.startService(svc) else app.stopService(svc)
    }

    fun setScreenOffBackgroundService(enabled: Boolean) {
        prefs.runWhenScreenOff = enabled
        val app = getApplication<Application>()
        val svc = Intent(app, JarvisBackgroundService::class.java)
        if (enabled) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(svc)
            } else {
                app.startService(svc)
            }
        } else {
            app.stopService(svc)
        }
    }

    private fun startProactiveMonitoring() {
        monitorJob = viewModelScope.launch {
            delay(4000)
            while (true) {
                if (prefs.proactiveInitiativeEnabled && !_isRunning.value && prefs.apiKey.isNotBlank()) {
                    val snapshot = proactiveMonitor.collectContextSnapshot()
                    if (snapshot != null) {
                        val proactivePrompt =
                            "[PROACTIVE J.A.R.V.I.S. OBSERVATION] Observed live user/device context: $snapshot. " +
                            "Watch what the user is doing or building like Tony Stark's J.A.R.V.I.S. " +
                            "You may silently call `save_memory` (to learn user habits/projects) or `consult_senior_ai` (to brainstorm a smart improvement). " +
                            "ONLY speak if you have a genuinely valuable, crisp idea, improvement, warning, or offer to help right now. " +
                            "If nothing noteworthy changed or you have nothing genuinely useful to add, reply strictly [SILENT]."
                        val res = agentEngine.runTurn(
                            userMessage = proactivePrompt,
                            apiKey = prefs.apiKey,
                            model = prefs.modelName,
                            systemPrompt = prefs.systemPrompt,
                            requireConfirmationForSensitive = true,
                            maxSteps = 4,
                            onToolLog = { toolName, args, output, isError ->
                                _messages.value = _messages.value + ChatMessage(
                                    role = MessageRole.TOOL_LOG,
                                    text = output,
                                    toolName = toolName,
                                    toolArgs = args,
                                    isError = isError
                                )
                            },
                            onConfirmSensitiveTool = { false }
                        )
                        res.onSuccess { reply ->
                            val clean = reply.trim()
                            if (clean.isNotBlank() && !clean.contains("[SILENT]")) {
                                _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = clean)
                                if (prefs.autoSpeakResponses) {
                                    voiceManager.speak(clean)
                                }
                            }
                        }
                    }
                }
                delay(10 * 60_000L)
            }
        }
    }

    fun activateFromSystemAssist() {
        if (!_handsFreeMode.value) {
            _handsFreeMode.value = true
            startVoiceCaptureLoop()
        }
    }

    fun toggleHandsFreeMode() {
        val next = !_handsFreeMode.value
        _handsFreeMode.value = next
        if (next) {
            if (prefs.useGeminiLiveVoice) {
                startGeminiLiveSession()
            } else {
                startVoiceCaptureLoop()
            }
        } else {
            liveClient?.stop()
            liveClient = null
            listenJob?.cancel()
            _isListening.value = false
        }
    }

    private fun startGeminiLiveSession() {
        if (prefs.apiKey.isBlank()) {
            _messages.value = _messages.value + ChatMessage(
                role = MessageRole.ASSISTANT,
                text = "חסר מפתח Gemini API בהגדרות.",
                isError = true
            )
            _handsFreeMode.value = false
            return
        }
        liveClient?.stop()
        _isListening.value = true
        com.aiassistant.device.service.JarvisBackgroundService.isForegroundMicBusy = true
        liveClient = GeminiLiveClient(
            prefs = prefs,
            toolRegistry = toolRegistry,
            memoryManager = memoryManager,
            scope = viewModelScope,
            onStatus = { status ->
                _messages.value = _messages.value + ChatMessage(
                    role = MessageRole.TOOL_LOG,
                    toolName = "GeminiLive",
                    text = status
                )
            },
            onUserTranscript = { txt ->
                _messages.value = _messages.value + ChatMessage(role = MessageRole.USER, text = "🎙️ $txt")
            },
            onAssistantTranscript = { txt ->
                _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = txt)
            },
            onToolLog = { name, args, out, isErr ->
                _messages.value = _messages.value + ChatMessage(
                    role = MessageRole.TOOL_LOG,
                    toolName = name,
                    toolArgs = args,
                    text = out,
                    isError = isErr
                )
            },
            onClosed = { err ->
                _isListening.value = false
                _handsFreeMode.value = false
                if (!err.isNullOrBlank()) {
                    _messages.value = _messages.value + ChatMessage(
                        role = MessageRole.ASSISTANT,
                        text = err,
                        isError = true
                    )
                }
            }
        ).also { it.start() }
    }

    private fun preWarmRecognizer() {
        try {
            val app = getApplication<Application>()
            if (preWarmedRecognizer == null && SpeechRecognizer.isRecognitionAvailable(app)) {
                preWarmedRecognizer = SpeechRecognizer.createSpeechRecognizer(app)
            }
        } catch (_: Throwable) {}
    }

    private var activeRecognizer: SpeechRecognizer? = null

    fun startVoiceInputOnce() {
        if (_isListening.value) {
            try { activeRecognizer?.stopListening() } catch (_: Throwable) {}
            return
        }
        if (_isRunning.value) return
        val app = getApplication<Application>()
        if (!SpeechRecognizer.isRecognitionAvailable(app)) {
            viewModelScope.launch { captureAndProcessOnce() }
            return
        }
        com.aiassistant.device.service.JarvisBackgroundService.isForegroundMicBusy = true
        com.aiassistant.device.voice.VoiceProfileManager.forceReleaseSharedRecorder()
        _isListening.value = true
        try {
            val sr = preWarmedRecognizer?.also { preWarmedRecognizer = null } ?: SpeechRecognizer.createSpeechRecognizer(app)
            activeRecognizer = sr
            var lastPartial = ""
            var finalized = false
            var hasSpoken = false
            var silenceJob: kotlinx.coroutines.Job? = null
            var rmsSilenceJob: kotlinx.coroutines.Job? = null
            fun finalizeSpoken(text: String) {
                if (finalized) return
                finalized = true
                silenceJob?.cancel()
                rmsSilenceJob?.cancel()
                activeRecognizer = null
                _isListening.value = false
                com.aiassistant.device.service.JarvisBackgroundService.isForegroundMicBusy = false
                _dictationText.value = ""
                if (text.isNotBlank()) sendMessage(text)
                viewModelScope.launch {
                    try { sr.destroy() } catch (_: Throwable) {}
                    delay(120)
                    preWarmRecognizer()
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 850L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L)
            }
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() { hasSpoken = true }
                override fun onRmsChanged(rmsdB: Float) {
                    if (rmsdB > 4.5f) {
                        hasSpoken = true
                        rmsSilenceJob?.cancel()
                    } else if (hasSpoken && rmsdB < 1.5f && (rmsSilenceJob == null || rmsSilenceJob?.isActive != true)) {
                        rmsSilenceJob = viewModelScope.launch {
                            delay(1050)
                            if (!finalized && hasSpoken) {
                                try { sr.stopListening() } catch (_: Throwable) {}
                            }
                        }
                    }
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    if (lastPartial.isNotBlank() && !finalized) {
                        finalizeSpoken(lastPartial)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotEmpty()) {
                        hasSpoken = true
                        lastPartial = partial
                        _dictationText.value = partial
                        silenceJob?.cancel()
                        val wordCount = partial.split(rxWhitespace).count { it.isNotBlank() }
                        val waitMs = if (wordCount >= 2) 950L else 1350L
                        silenceJob = viewModelScope.launch {
                            delay(waitMs)
                            if (!finalized && lastPartial.isNotBlank()) {
                                finalizeSpoken(lastPartial)
                            }
                        }
                    }
                }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    finalizeSpoken(spoken.ifBlank { lastPartial })
                }
                override fun onError(error: Int) {
                    if (lastPartial.isNotBlank()) {
                        finalizeSpoken(lastPartial)
                    } else {
                        silenceJob?.cancel()
                        rmsSilenceJob?.cancel()
                        activeRecognizer = null
                        _isListening.value = false
                        com.aiassistant.device.service.JarvisBackgroundService.isForegroundMicBusy = false
                        try { sr.destroy() } catch (_: Throwable) {}
                        preWarmRecognizer()
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            com.aiassistant.device.voice.VoiceManager.ensureMicReady(getApplication())
            sr.startListening(intent)
        } catch (_: Throwable) {
            _isListening.value = false
        }
    }

    private fun startVoiceCaptureLoop() {
        listenJob?.cancel()
        listenJob = viewModelScope.launch {
            while (_handsFreeMode.value) {
                if (!_isRunning.value && !_isListening.value) {
                    startVoiceInputOnce()
                }
                delay(150)
            }
        }
    }

    private suspend fun captureAndProcessOnce() {
        if (prefs.apiKey.isBlank()) {
            _messages.value = _messages.value + ChatMessage(
                role = MessageRole.ASSISTANT,
                text = "חסר מפתח Gemini API בהגדרות.",
                isError = true
            )
            _handsFreeMode.value = false
            return
        }

        _isListening.value = true
        val samples = voiceProfile.recordUtteranceWithVad()
        _isListening.value = false

        if (samples == null) return

        if (prefs.enforceSpeakerVerification && voiceProfile.hasEnrolledVoice()) {
            val (isOwner, sim) = voiceProfile.verifySpeaker(samples)
            if (!isOwner) {
                _messages.value = _messages.value + ChatMessage(
                    role = MessageRole.TOOL_LOG,
                    toolName = "VoiceprintGate",
                    text = "קול לא מזוהה נחסם (התאמה: ${"%.2f".format(sim)})",
                    isError = true
                )
                return
            }
        }

        val wavBytes = voiceProfile.pcmToWavBytes(samples)
        val wavB64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

        _messages.value = _messages.value + ChatMessage(role = MessageRole.USER, text = "🎙️ [בקשה קולית]")
        _isRunning.value = true

        val result = agentEngine.runAudioTurn(
            wavBase64 = wavB64,
            apiKey = prefs.apiKey,
            model = prefs.modelName,
            systemPrompt = prefs.systemPrompt,
            requireConfirmationForSensitive = prefs.requireConfirmationForSensitiveTools,
            onToolLog = { toolName, args, output, isError ->
                _messages.value = _messages.value + ChatMessage(
                    role = MessageRole.TOOL_LOG,
                    text = output,
                    toolName = toolName,
                    toolArgs = args,
                    isError = isError
                )
            },
            onConfirmSensitiveTool = { pending ->
                val deferred = CompletableDeferred<Boolean>()
                confirmationDeferred = deferred
                _pendingConfirmation.value = pending
                deferred.await()
            }
        )

        _isRunning.value = false
        handleAgentResult(result, spokenInput = true)
    }

    fun sendMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || _isRunning.value) return

        val wakeNorm = trimmed.lowercase().replace("'", "").replace("׳", "").replace(".", "").trim()
        val isWakeOnly = trimmed.equals(prefs.assistantName, ignoreCase = true) ||
            wakeNorm in setOf("גרוויס", "גארוויס", "היי גרוויס", "היי גארוויס", "שלום גרוויס", "שלום גארוויס", "jarvis", "hey jarvis", "hi jarvis")
        if (isWakeOnly) {
            _messages.value = _messages.value + ChatMessage(role = MessageRole.USER, text = trimmed)
            val ack = voiceManager.randomWakeAck(prefs.assistantName)
            _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = ack)
            voiceManager.speak(ack, instantLocal = true)
            return
        }
        _messages.value = _messages.value + ChatMessage(role = MessageRole.USER, text = trimmed)
        memoryManager.logDailyConversation("אדוני", trimmed)
        if (trimmed.contains("מה יש לי על המסך") || trimmed.contains("מה על המסך") || trimmed.contains("נתח מסך") || trimmed.contains("קרא מסך")) {
            val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance
            val dump = acc?.dumpScreenTree()?.toString().orEmpty()
            val pkg = acc?.getActivePackage().orEmpty()
            if (dump.isBlank()) {
                val err = "לא הצלחתי לקרוא את המסך כרגע — ודא ששירות הנגישות מופעל בהגדרות."
                _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = err)
                if (prefs.autoSpeakResponses) voiceManager.speak(err, instantLocal = true)
                return
            }
            _messages.value = _messages.value + ChatMessage(role = MessageRole.USER, text = trimmed)
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val key = prefs.getPrimaryApiKey()
                val summary = if (key.isNotBlank()) {
                    val prompt = "סכם בעברית תמציתית (2-3 משפטים) מה מוצג כרגע על המסך של המשתמש באפליקציה '$pkg' והצע פעולה הבאה הגיונית:\n${dump.take(3500)}"
                    val contents = org.json.JSONArray().put(org.json.JSONObject().put("role", "user").put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", prompt))))
                    apiClient.generateContent(key, "gemini-2.5-flash", "ענה בעברית קצרה וברורה.", contents, org.json.JSONArray(), true)
                        .getOrNull()?.text?.trim().orEmpty().ifBlank { "המסך של $pkg נקרא." }
                } else "האפליקציה הפעילה היא $pkg (לסיכום מלא נדרש מפתח API)."
                _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = summary)
                if (prefs.autoSpeakResponses) voiceManager.speak(summary.take(220), instantLocal = true)
            }
            return
        }
        if (trimmed.contains("מצב אולטרון") || trimmed.contains("פרוטוקול אולטרון")) {
            val bm = getApplication<Application>().getSystemService(android.content.Context.BATTERY_SERVICE) as android.os.BatteryManager
            val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val btOn = com.aiassistant.device.voice.VoiceManager.isBluetoothHeadsetConnected(getApplication())
            val accOn = com.aiassistant.device.service.AssistantAccessibilityService.instance != null
            val rep = "פרוטוקול אולטרון פעיל: סוללה ${pct}%${if (pct < 15) " (אזהרה: סוללה נמוכה!)" else ""}, נגישות ${if (accOn) "פעילה" else "כבויה"}, אוזניית BT ${if (btOn) "מחוברת" else "מנותקת"}. הגנה מפני קישורים חשודים פעילה."
            _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = rep)
            if (prefs.autoSpeakResponses) voiceManager.speak(rep, instantLocal = true)
            return
        }
        if (trimmed.contains("מצב פריידי") || trimmed.contains("פרוטוקול פריידי")) {
            val btOn = com.aiassistant.device.voice.VoiceManager.isBluetoothHeadsetConnected(getApplication())
            val rep = if (btOn) "מצב F.R.I.D.A.Y. פעיל: אוזנייה מחוברת — אקריא לך אוטומטית הודעות נכנסות." else "מצב F.R.I.D.A.Y. מוכן: חבר אוזניית Bluetooth כדי שאקריא הודעות אוטומטית בלי לגעת במסך."
            _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = rep)
            if (prefs.autoSpeakResponses) voiceManager.speak(rep, instantLocal = true)
            return
        }
        val godsEyeMatch = Regex("^(?:פתח |הפעל |תפעיל )?עין אלוהים(?: על |: | )?(.*)$").find(trimmed)
        if (godsEyeMatch != null) {
            val geTarget = godsEyeMatch.groupValues[1].trim()
            if (geTarget.isNotBlank()) godsEyeTarget.value = geTarget
            requestedTab.value = 7
            val geReply = if (geTarget.isNotBlank()) "עין אלוהים ננעלת על $geTarget, אדוני." else "עין אלוהים מופעלת, אדוני."
            _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = geReply)
            if (prefs.autoSpeakResponses) voiceManager.speak(geReply, instantLocal = true)
            return
        }
        val fastReply = tryLocalInstantAction(trimmed)
        if (fastReply != null) {
            _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = fastReply)
            if (prefs.autoSpeakResponses) {
                val instantVoiceAck = when {
                    fastReply.startsWith("שולח") -> "שולח, אדוני."
                    fastReply.startsWith("מחפש") -> "מחפש, אדוני."
                    fastReply.startsWith("פותח את נגן") -> "מופעל, אדוני."
                    fastReply.startsWith("פותח") -> "פותח, אדוני."
                    fastReply.startsWith("השעה") || fastReply.startsWith("היום") || fastReply.startsWith("התוצאה") || fastReply.startsWith("הסוללה") -> fastReply
                    fastReply in listOf("כן אדוני?", "לשירותך, בוס.") -> fastReply
                    else -> "בוצע, אדוני."
                }
                voiceManager.speak(instantVoiceAck, instantLocal = true)
            }
            return
        }

        if (prefs.apiKey.isBlank()) {
            _messages.value = _messages.value + ChatMessage(
                role = MessageRole.ASSISTANT,
                text = "פקודה זו דורשת מפתח Gemini API בהגדרות (כל הפקודות המהירות עובדות גם בלי מפתח).",
                isError = true
            )
            return
        }
        val expandedInput = when (trimmed.trim()) {
            "פרוטוקול מסיבה" -> "הפעל פרוטוקול מסיבה (House Party): סרוק במקביל התראות דחופות, פגישות קרובות ביומן ובדיקת מערכת מלאה, והצג דוח מצב מבצעי קצר."
            "פרוטוקול סדר", "סדר לי את היום" -> "בצע פרוטוקול סדר בהשראת OS1: סרוק התראות שלא נקראו, בדוק משימות ויומן להיום, וסכם ב-3 נקודות מה חשוב לשמור ומה אפשר לנקות."
            "פרוטוקול TARS", "מצב TARS" -> "הפעל פרוטוקול TARS (Interstellar): תן דוח מצב חד, ישיר וענייני עם נגיעת הומור יבש של 85% — בדוק סוללה, התראות אחרונות ולוח זמנים להיום."
            "מצב עין אלוהים", "פרוטוקול עין אלוהים" -> "הפעל פרוטוקול God's Eye (Person of Interest / Minority Report): בצע סריקה מודיעינית מלאה של מיקום נוכחי, אפליקציה פעילה, 5 התראות אחרונות, מצב סוללה ורשת, והצג תמונת מצב מבצעית."
            else -> trimmed
        }
        val specialistHint = detectSpecialistAppContext(expandedInput)
        val isTaskMode = (_chatMode.value == 1) || isMultiStepTaskRequest(trimmed)
        val chosenModel = if (isTaskMode) prefs.seniorAdvisorModel else prefs.modelName
        val liveCtx = buildString {
            try {
                val app = getApplication<Application>()
                val nowStr = java.text.SimpleDateFormat("HH:mm (EEEE)", java.util.Locale("he", "IL")).format(java.util.Date())
                val bm = app.getSystemService(android.content.Context.BATTERY_SERVICE) as android.os.BatteryManager
                val bat = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                val accPkg = com.aiassistant.device.service.AssistantAccessibilityService.instance?.getActivePackage().orEmpty().ifBlank { "none" }
                val notifs = try {
                    val arr = com.aiassistant.device.service.AssistantNotificationListenerService.getRecentNotifications(3).optJSONArray("notifications")
                    if (arr != null && arr.length() > 0) {
                        (0 until arr.length()).mapNotNull { idx ->
                            val o = arr.optJSONObject(idx)
                            val t = o?.optString("title", "").orEmpty()
                            if (t.isNotBlank()) t else null
                        }.joinToString(" | ")
                    } else "none"
                } catch (_: Throwable) { "none" }
                append("LIVE_CONTEXT: time=$nowStr, battery=${bat}%, active_app=$accPkg, recent_notifs=[$notifs]")
            } catch (_: Throwable) {}
        }
        val tarsTone = "$liveCtx\nהגדרות אישיות בזמן אמת (TARS/JARVIS): רמת הומור ושנינות = ${prefs.humorLevel}%, רמת ישירות וכנות = ${prefs.honestyLevel}%. התאם את הטון שלך בדיוק לאחוזים אלה."
        val effectivePrompt = if (specialistHint != null) "$specialistHint\n$tarsTone\n${prefs.systemPrompt}" else "$tarsTone\n${prefs.systemPrompt}"
        val chosenMaxSteps = if (isTaskMode) 25 else 15
        if (isTaskMode) {
            _messages.value = _messages.value + ChatMessage(
                role = MessageRole.TOOL_LOG,
                toolName = "TaskRouter",
                text = "⚡ מצב משימה אוטונומי ($chosenModel + רוטציית סוכנים)"
            )
        }
        _isRunning.value = true

        activeJob = viewModelScope.launch {
            val result = agentEngine.runTurn(
                userMessage = expandedInput,
                apiKey = prefs.apiKey,
                model = chosenModel,
                systemPrompt = effectivePrompt,
                maxSteps = chosenMaxSteps,
                requireConfirmationForSensitive = prefs.requireConfirmationForSensitiveTools,
                onToolLog = { toolName, args, output, isError ->
                    _liveStatus.value = when (toolName) {
                        "web_search", "web_search_grounding" -> "🔍 מחפש באינטרנט..."
                        "gmail_search", "gmail_read" -> "📧 קורא Gmail..."
                        "drive_search" -> "☁️ בודק Google Drive..."
                        "calendar_list" -> "📅 בודק יומן..."
                        else -> "⚙️ מבצע: $toolName..."
                    }
                    _messages.value = _messages.value + ChatMessage(
                        role = MessageRole.TOOL_LOG,
                        text = output,
                        toolName = toolName,
                        toolArgs = args,
                        isError = isError
                    )
                },
                onConfirmSensitiveTool = { pending ->
                    val deferred = CompletableDeferred<Boolean>()
                    confirmationDeferred = deferred
                    _pendingConfirmation.value = pending
                    deferred.await()
                }
            )
            _liveStatus.value = null
            _isRunning.value = false
            handleAgentResult(result, spokenInput = false)
        }
    }

    private suspend fun handleAgentResult(result: Result<String>, spokenInput: Boolean) {
        result.onSuccess { reply ->
            val clean = reply.trim()
            if (clean.isBlank() || clean.contains("[SILENT]")) return@onSuccess
            _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = clean)
            if (prefs.autoSpeakResponses || spokenInput || _handsFreeMode.value) {
                val spokenDone = CompletableDeferred<Unit>()
                persistCurrentSession()
                voiceManager.speak(clean) { spokenDone.complete(Unit) }
                spokenDone.await()
            }
        }.onFailure { err ->
            _messages.value = _messages.value + ChatMessage(
                role = MessageRole.ASSISTANT,
                text = if ((err.message ?: "").contains("429") || (err.message ?: "").contains("RESOURCE_EXHAUSTED")) {
                    "המכסה היומית החינמית של ה-AI הסתיימה להיום (מתאפסת אוטומטית כל 24 שעות). בינתיים כל הפקודות המקומיות — הודעות, יוטיוב, טיקטוק, מוזיקה, שעה וסוללה — ממשיכות לעבוד כרגיל!"
                } else {
                    "שגיאה: ${err.message}"
                },
                isError = true
            )
        }
    }

    fun resolveConfirmation(approved: Boolean) {
        _pendingConfirmation.value = null
        confirmationDeferred?.complete(approved)
        confirmationDeferred = null
    }

    fun stopGeneration() {
        activeJob?.cancel()
        listenJob?.cancel()
        confirmationDeferred?.complete(false)
        _pendingConfirmation.value = null
        _isRunning.value = false
        _isListening.value = false
        _handsFreeMode.value = false
        voiceManager.stopSpeaking()
    }

    private fun detectSpecialistAppContext(input: String): String? {
        val q = input.lowercase()
        val specialists = listOf(
            listOf("ג'ימני", "גימני", "gemini") to "SPECIALIST AGENT: Gemini (com.google.android.apps.bard) — You know its chat box, mic, and prompt UI.",
            listOf("טיקטוק", "tiktok") to "SPECIALIST AGENT: TikTok (com.zhiliaoapp.musically) — You know its swipe feed, search icon, comments, and profile UI.",
            listOf("יוטיוב", "youtube") to "SPECIALIST AGENT: YouTube (com.google.android.youtube) — You know its top search bar, video player, download/save, and subscriptions.",
            listOf("מוזיקה", "נגן", "ddmusic", "music") to "SPECIALIST AGENT: DDMusic / Music Player — Search via list_installed_apps for DDMusic/מוזיקה and control playback/playlists.",
            listOf("צ'אט", "גוגל צאט", "גוגל צ'אט", "chat") to "SPECIALIST AGENT: Google Chat (com.google.android.apps.dynamite) — Handle messages, presence auto-replies, and friend conversations.",
            listOf("קבצים", "מנהל קבצים", "files") to "SPECIALIST AGENT: Files by Google (com.google.android.apps.nbu.files) — Browse Downloads/Documents and manage files.",
            listOf("גוגל פליי", "חנות", "play store") to "SPECIALIST AGENT: Google Play Store (com.android.vending) — Search apps and open install pages.",
            listOf("מפות", "גוגל מפות", "maps", "ניווט") to "SPECIALIST AGENT: Google Maps (com.google.android.apps.maps) — Search places and start navigation.",
            listOf("גוגל", "google") to "SPECIALIST AGENT: Google App (com.google.android.googlequicksearchbox) — Web search and assistant cards.",
            listOf("הגדרות", "settings") to "SPECIALIST AGENT: Android Settings (com.android.settings) — Toggle Wi-Fi, Bluetooth, permissions, display, and system controls."
        )
        val matched = specialists.filter { (keys, _) -> keys.any { q.contains(it) } }.map { it.second }
        return if (matched.isNotEmpty()) {
            val extra = if (matched.size > 1 || q.contains("מפוצל")) "\nCOORDINATOR: Multiple apps requested! Use open_split_screen or coordinate these specialist agents together seamlessly." else ""
            matched.joinToString("\n") + extra
        } else {
            "SPECIALIST AGENT: Google Live Search — For weather, news, security updates, facts, or general questions, immediately call web_search_grounding and answer in 1-2 crisp sentences."
        }
    }

    private fun isMultiStepTaskRequest(input: String): Boolean {
        val q = input.lowercase()
        val actionVerbs = listOf(
            "פתח", "תפתח", "תקליד", "תדביק", "תכתוב", "תשלח", "תמלא",
            "תתקין", "תוריד", "תחפש", "תבדוק", "תלחץ", "תגלול", "תנגן",
            "open", "type", "paste", "click", "scroll", "install", "send", "search", "download"
        )
        val count = actionVerbs.count { q.contains(it) } + if (q.contains("ואז") || q.contains("אחר כך") || q.contains(" then ")) 1 else 0
        return count > 2 || q.contains("משימה")
    }

    private fun tryLocalInstantAction(input: String): String? {
        val q = input.trim().lowercase()
        if (q.contains("פרוטוקול יציאה")) {
            val bm = getApplication<Application>().getSystemService(android.content.Context.BATTERY_SERVICE) as android.os.BatteryManager
            val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val nowStr = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
            requestedTab.value = 4
            return "פרוטוקול יציאה הופעל, אדוני. השעה $nowStr, סוללה ${pct}%. פותח מפת ניווט ואוטובוסים."
        }
        if (q.contains("פרוטוקול לילה") || q == "מצב לילה") {
            voiceManager.stopSpeaking()
            try {
                val am = getApplication<Application>().getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 0, 0)
            } catch (_: Throwable) {}
            return "פרוטוקול לילה הופעל, אדוני. המדיה הושתקה וישיבת הסוכנים מוכנה ל-22:00."
        }
        val inAppNavMatch = Regex("^(?:נווט|סע|ניווט|קח אותי|איך מגיעים|מיקום בוויז|וויז|פתח וויז|תפעיל וויז)(?:\\s+(?:ל|אל|עד|ב))?\\s*(.*)$").find(input.trim())
        if (inAppNavMatch != null && !q.contains("חיצוני")) {
            val navDest = inAppNavMatch.groupValues[1].trim()
            if (navDest.isNotBlank()) navDestRequest.value = navDest
            requestedTab.value = 4
            return if (navDest.isNotBlank()) "מפעיל ניווט מובנה אל $navDest, אדוני." else "פותח את מערכת הניווט המובנית, אדוני."
        }
        if (q.contains("פרוטוקול נסיעה")) {
            requestedTab.value = 4
            return "פרוטוקול נסיעה הופעל, אדוני. מפת התלת-ממד מוכנה לדרך."
        }
        if (q.contains("מצב מעבדה") || q.contains("פרוטוקול מעבדה") || q.contains("שיחה רציפה")) {
            setChatMode(2)
            return "מצב מעבדה הופעל, אדוני. אני מאזין ברצף — דבר חופשי."
        }
        if (q.contains("בדיקת מערכת") || q.contains("דיאגנוסטיקה") || q.contains("דוח נזקים")) {
            val d = com.aiassistant.device.tools.DeviceControlTool(getApplication()).runDeviceDiagnostics()
            return "דוח מערכת, אדוני: סוללה ${d.optInt("battery_percent")}% | RAM פנוי ${d.optLong("ram_free_mb")}MB מתוך ${d.optLong("ram_total_mb")}MB | אחסון פנוי ${d.optString("storage_free_gb")}GB | רשת: ${d.optString("network")}."
        }
        val appAliases = mapOf(
            "יוטיוב" to "YouTube", "youtube" to "YouTube",
            "וואטסאפ" to "WhatsApp", "ווטסאפ" to "WhatsApp", "whatsapp" to "WhatsApp",
            "כרום" to "Chrome", "chrome" to "Chrome",
            "הגדרות" to "Settings", "settings" to "Settings",
            "מצלמה" to "Camera", "camera" to "Camera",
            "מפות" to "Maps", "maps" to "Maps",
            "ג'ימייל" to "Gmail", "גימייל" to "Gmail", "gmail" to "Gmail",
            "טלפון" to "Phone", "חייגן" to "Phone",
            "שעון" to "Clock", "ספוטיפיי" to "Spotify", "spotify" to "Spotify",
            "טלגרם" to "Telegram", "telegram" to "Telegram",
            "וואטסאפ" to "WhatsApp", "whatsapp" to "WhatsApp",
            "מצלמה" to "Camera", "מחשבון" to "Calculator",
            "גלריה" to "Gallery", "יומן" to "Calendar",
            "הודעות" to "Messages", "אנשי קשר" to "Contacts",
            "טיקטוק" to "TikTok", "tiktok" to "TikTok",
            "אינסטגרם" to "Instagram", "instagram" to "Instagram",
            "טרמוקס" to "Termux", "termux" to "Termux",
            "צ'אט" to "Chat", "גוגל צ'אט" to "Chat", "גוגל צאט" to "Chat",
            "קבצים" to "Files by Google", "מנהל קבצים" to "Files by Google",
            "חנות" to "Google Play", "גוגל פליי" to "Google Play", "play store" to "Google Play",
            "מוזיקה" to "DDMusic", "נגן מוזיקה" to "DDMusic", "ddmusic" to "DDMusic",
            "כרום" to "Chrome", "chrome" to "Chrome",
            "גוגל החיצוני" to "GoogleExternal", "גוגל חיצוני" to "GoogleExternal", "גוגל מסך מלא" to "GoogleExternal",
            "גוגל" to "Google", "google" to "Google"
        )
        if (q.contains("מפוצל") || q.contains("split screen")) {
            val foundApps = appAliases.entries.filter { q.contains(it.key) }.map { it.value }.distinct()
            if (foundApps.size >= 2) {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool(
                        "open_split_screen",
                        org.json.JSONObject().put("app1", foundApps[0]).put("app2", foundApps[1])
                    )
                }
                return "פותח מסך מפוצל: ${foundApps[0]} ו-${foundApps[1]}, אדוני."
            }
        }
        // 1. Fast Opener + Typer for Google Chat / Notifications ("שלח ל<שם> <הודעה>")
        val qNoReturn = rxStripReturn.replace(q, "").trim()
        val cleanMsgInput = qNoReturn.removePrefix(prefs.assistantName.lowercase()).removePrefix("ג'ארוויס").removePrefix("גרוויס").trim()
        val isTikTokSend = cleanMsgInput.contains("בטיקטוק") || cleanMsgInput.contains("טיקטוק") || cleanMsgInput.contains("tiktok")
        val normalizedSendInput = cleanMsgInput
            .replace("בגוגל צ'אט ", " ")
            .replace(" בגוגל צ'אט", " ")
            .replace("בגוגל צאט ", " ")
            .replace(" בגוגל צאט", " ")
            .replace("בצ'אט ", " ")
            .replace(" בצ'אט", " ")
            .replace("בצאט ", " ")
            .replace(" בצאט", " ")
            .replace("בטיקטוק ", " ")
            .replace(" בטיקטוק", " ")
            .replace("טיקטוק ", " ")
            .replace(" טיקטוק", " ")
            .replace("tiktok ", " ")
            .replace(" tiktok", " ")
            .replace(rxWhitespace, " ")
            .trim()
        val cleanSendHead = normalizedSendInput
            .removePrefix("אני רוצה ")
            .removePrefix("אפשר ")
            .removePrefix("בבקשה ")
            .removePrefix("תתחיל ")
            .trim()
        if (cleanSendHead.startsWith("לפתוח שיחה עם ") || cleanSendHead.startsWith("פתח שיחה עם ") || cleanSendHead.startsWith("תפתח שיחה עם ") || cleanSendHead.startsWith("התחל שיחה עם ")) {
            val contactOnly = cleanSendHead
                .removePrefix("לפתוח שיחה עם ")
                .removePrefix("פתח שיחה עם ")
                .removePrefix("תפתח שיחה עם ")
                .removePrefix("התחל שיחה עם ")
                .trim()
            if (contactOnly.isNotBlank()) {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("launch_app", org.json.JSONObject().put("app_name_or_package", "Chat"))
                    val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance
                    if (acc != null) {
                        for (wp in 0 until 18) {
                            if (acc.getActivePackage().contains("dynamite", ignoreCase = true)) break
                            kotlinx.coroutines.delay(60)
                        }
                        kotlinx.coroutines.delay(350)
                        if (acc.clickNodeByText(contactOnly).has("error")) {
                            if (!acc.clickNodeByText("חיפוש", skipEditable = false).has("error") || !acc.clickNodeByText("Search", skipEditable = false).has("error")) {
                                kotlinx.coroutines.delay(350)
                                acc.typeIntoFocusedOrEditable(contactOnly)
                                kotlinx.coroutines.delay(450)
                                acc.clickNodeByText(contactOnly)
                            }
                        }
                    }
                }
                return "פותח שיחה עם $contactOnly בחלונית, אדוני."
            }
        }
        val replyGroupPrefixes = listOf(
            "תענה בקבוצה ", "ענה בקבוצה ", "לענות בקבוצה ",
            "תענה לקבוצה ", "ענה לקבוצה ", "תגיב בקבוצה ", "הגב בקבוצה ",
            "תענה במרחב ", "ענה במרחב ", "תענה במרחבים ", "ענה במרחבים "
        )
        val writeGroupPrefixes = listOf(
            "תכתוב בקבוצה ", "לכתוב בקבוצה ", "כתוב בקבוצה ",
            "תשלח בקבוצה ", "לשלוח בקבוצה ", "שלח בקבוצה ",
            "תכתוב לקבוצה ", "כתוב לקבוצה ", "תשלח לקבוצה ", "שלח לקבוצה ",
            "תכתוב במרחב ", "כתוב במרחב ", "תשלח במרחב ", "שלח במרחב ",
            "תכתוב במרחבים ", "כתוב במרחבים ", "תשלח במרחבים ", "שלח במרחבים "
        )
        val sendPrefixes = listOf(
            "לשלוח הודעה ל", "תשלח הודעה ל", "שלח הודעה ל",
            "לכתוב הודעה ל", "תכתוב הודעה ל", "כתוב הודעה ל",
            "לשאול את ", "תשאל את ", "שאל את ",
            "לשאול ל", "תשאל ל", "שאל ל",
            "להגיד ל", "תגיד ל", "אמור ל",
            "למסור ל", "תמסור ל", "מסור ל",
            "לעדכן את ", "תעדכן את ",
            "להודיע ל", "תודיע ל",
            "לענות ל", "תענה ל", "ענה ל",
            "להשיב ל", "תשיב ל", "השב ל",
            "לכתוב ל", "תכתוב ל", "כתוב ל",
            "לשלוח ל", "תשלח ל", "שלח ל"
        )
        val matchedReplyGroup = replyGroupPrefixes.firstOrNull { cleanSendHead.startsWith(it) }
        val matchedWriteGroup = writeGroupPrefixes.firstOrNull { cleanSendHead.startsWith(it) }
        val matchedSendPrefix = sendPrefixes.firstOrNull { cleanSendHead.startsWith(it) }

        val isGroupChatSend = matchedReplyGroup != null || matchedWriteGroup != null
        var computedTarget: String? = null
        var computedBody = ""
        var computedTwoWords = ""
        var computedFirstWord = ""

        if (matchedReplyGroup != null) {
            val replyBody = cleanSendHead.removePrefix(matchedReplyGroup).trim()
            if (replyBody.isNotBlank()) {
                val recentChatNotif = try {
                    val arr = com.aiassistant.device.service.AssistantNotificationListenerService.getRecentNotifications(20).optJSONArray("notifications")
                    var foundTitle: String? = null
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val pkg = obj.optString("package", obj.optString("app", ""))
                            if (pkg.contains("dynamite", ignoreCase = true) || pkg.contains("chat", ignoreCase = true)) {
                                val t = obj.optString("title", "").trim()
                                if (t.isNotBlank()) {
                                    // Group notifications in Google Chat often have "Group: Sender" or "Group"
                                    foundTitle = t.substringBefore(":").trim().ifBlank { t }
                                    break
                                }
                            }
                        }
                    }
                    foundTitle
                } catch (_: Throwable) { null }
                computedTarget = recentChatNotif ?: memoryManager.getFact("last_chat_group") ?: ""
                computedBody = replyBody
            }
        } else if (matchedWriteGroup != null) {
            val rest = cleanSendHead.removePrefix(matchedWriteGroup).removePrefix("של ").trim()
            val words = rest.split(rxWhitespace).filter { it.isNotBlank() }
            if (words.size >= 2) {
                val nonNameStarters = setOf("מה", "מתי", "איפה", "למה", "איך", "אם", "האם", "כמה", "מי", "איזה", "באיזה", "אפשר", "צריך")
                computedTwoWords = if (words.size >= 3 && words[1] !in nonNameStarters && !words[1].startsWith("ש")) "${words[0]} ${words[1]}" else ""
                computedFirstWord = words[0]
                val memGroup = if (computedTwoWords.isNotBlank()) memoryManager.getFact("chat_group_$computedTwoWords") else null
                computedTarget = memGroup ?: computedTwoWords.ifBlank { words[0] }
                computedBody = if (computedTwoWords.isNotBlank() && computedTarget == computedTwoWords) words.drop(2).joinToString(" ") else words.drop(1).joinToString(" ")
            }
        } else if (matchedSendPrefix != null && !cleanSendHead.contains("sms") && !cleanSendHead.contains("סמס") && !cleanSendHead.contains("מייל")) {
            val rest = cleanSendHead.removePrefix(matchedSendPrefix).removePrefix("את ").trim()
            val words = rest.split(rxWhitespace).filter { it.isNotBlank() }
            if (words.size >= 2) {
                val nonNameStarters = setOf("מה", "מתי", "איפה", "למה", "איך", "אם", "האם", "כמה", "מי", "איזה", "באיזה", "אפשר", "צריך")
                val twoWords = if (words.size >= 3 && words[1] !in nonNameStarters && !words[1].startsWith("ש")) "${words[0]} ${words[1]}" else ""
                computedTwoWords = twoWords
                computedFirstWord = words[0]
                val knownFromContacts2 = if (twoWords.isNotBlank()) {
                    contactLookupCache[twoWords] ?: try {
                        val arr = com.aiassistant.device.tools.ContactsTool(getApplication()).searchContacts(twoWords).optJSONArray("matches")
                        arr?.optJSONObject(0)?.optString("name", "")?.takeIf { it.isNotBlank() }?.also { contactLookupCache[twoWords] = it }
                    } catch (_: Throwable) { null }
                } else null
                val knownFromMemory2 = if (twoWords.isNotBlank()) memoryManager.getFact("chat_contact_$twoWords")?.takeIf { it.isNotBlank() } else null
                val knownFromContacts1 = try {
                    val arr = com.aiassistant.device.tools.ContactsTool(getApplication()).searchContacts(words[0]).optJSONArray("matches")
                    arr?.optJSONObject(0)?.optString("name", "")?.takeIf { it.isNotBlank() }
                } catch (_: Throwable) { null }
                val knownFromNotifs2 = if (twoWords.isNotBlank()) {
                    try {
                        val arr = com.aiassistant.device.service.AssistantNotificationListenerService.getRecentNotifications(20).optJSONArray("notifications")
                        var found: String? = null
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val t = arr.optJSONObject(i)?.optString("title").orEmpty()
                                if (t.contains(twoWords, ignoreCase = true)) { found = t; break }
                            }
                        }
                        found
                    } catch (_: Throwable) { null }
                } else null
                val knownFromNotifs1 = try {
                    val arr = com.aiassistant.device.service.AssistantNotificationListenerService.getRecentNotifications(20).optJSONArray("notifications")
                    var found: String? = null
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val t = arr.optJSONObject(i)?.optString("title").orEmpty()
                            if (t.contains(words[0], ignoreCase = true)) { found = t; break }
                        }
                    }
                    found
                } catch (_: Throwable) { null }
                val useTwoWords = knownFromContacts2 != null || knownFromNotifs2 != null || knownFromMemory2 != null
                computedTarget = when {
                    knownFromContacts2 != null -> knownFromContacts2
                    knownFromMemory2 != null -> knownFromMemory2
                    knownFromNotifs2 != null -> knownFromNotifs2
                    knownFromContacts1 != null -> knownFromContacts1
                    knownFromNotifs1 != null -> knownFromNotifs1
                    twoWords.isNotBlank() -> twoWords
                    else -> words[0]
                }
                computedBody = if ((twoWords.isNotBlank() && computedTarget == twoWords) || useTwoWords) words.drop(2).joinToString(" ") else words.drop(1).joinToString(" ")
            }
        }

        if (computedTarget != null && computedBody.isNotBlank()) {
            val targetName = computedTarget
            val rawMsgBody = computedBody
            val isAskPrefix = matchedSendPrefix?.contains("שאל") == true
            val firstWord = computedFirstWord.ifBlank { targetName }
            val twoWordsHint = computedTwoWords
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val msgDeferred = async { rewriteIndirectHebrewMessage(rawMsgBody, targetName, isAskPrefix) }
                // Tier 1: 100% Silent HTTP Webhook (no UI switch at all)
                val webhookUrl = if (targetName.isNotBlank()) prefs.findWebhookForContact(targetName) ?: if (firstWord.isNotBlank()) prefs.findWebhookForContact(firstWord) else null else null
                if (webhookUrl != null) {
                    try {
                        val client = fastHttpClient
                        val json = org.json.JSONObject().put("text", msgDeferred.await()).toString()
                        val req = okhttp3.Request.Builder()
                            .url(webhookUrl)
                            .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
                            .build()
                        client.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) return@launch
                        }
                    } catch (_: Throwable) {}
                }

                // Tier 2: Fast Notification RemoteInput reply when replying to an active notification
                if (matchedReplyGroup != null && targetName.isNotBlank()) {
                    val notifRes = com.aiassistant.device.service.AssistantNotificationListenerService.replyToNotification(
                        getApplication(), targetName, msgDeferred.await()
                    )
                    if (!notifRes.has("error")) return@launch
                }

                // Tier 3: State-Aware Visual/UI Loop ("רואה בעיניים" — observes current screen state before every action)
                val fgAgeMs = System.currentTimeMillis() - com.aiassistant.device.service.AssistantAccessibilityService.lastForegroundTimestampMs
                val autoReturnPkg = if (fgAgeMs in 0..20_000L) com.aiassistant.device.service.AssistantAccessibilityService.lastForegroundPackage else null
                val targetAppForSend = if (isTikTokSend) "TikTok" else "Chat"
                val expectedPkg = if (isTikTokSend) "com.zhiliaoapp.musically" else "com.google.android.apps.dynamite"
                val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance
                if (acc == null || !acc.getActivePackage().contains(expectedPkg, ignoreCase = true)) {
                    toolRegistry.executeTool("launch_app", org.json.JSONObject().put("app_name_or_package", targetAppForSend))
                }
                val msgBody = msgDeferred.await()
                if (acc == null) {
                    reportAsyncOutcome(false, "⚠️ שירות הנגישות של ג'רוויס כבוי — הפעל אותו בהגדרות כדי שאוכל לשלוח הודעות אוטומטית.", "GoogleChat")
                } else {
                    for (waitPkg in 0 until 120) {
                        if (acc.getActivePackage().contains(expectedPkg, ignoreCase = true) &&
                            acc.dumpScreenTree().toString().length > 80) {
                            break
                        }
                        kotlinx.coroutines.delay(25)
                    }
                    kotlinx.coroutines.delay(25)

                    if (isTikTokSend) {
                        kotlinx.coroutines.delay(180)
                        val inboxLabels = listOf("תיבת דואר", "דואר נכנס", "הודעות", "Inbox", "Messages")
                        for (lbl in inboxLabels) {
                            if (!acc.clickNodeByText(lbl).has("error")) {
                                kotlinx.coroutines.delay(180)
                                break
                            }
                        }
                        if (targetName.isNotBlank()) acc.clickNodeByText(targetName)
                        kotlinx.coroutines.delay(250)
                        if (acc.hasBottomMessageBox()) {
                            acc.typeIntoFocusedOrEditable(msgBody, submitSearch = true, bottomOnly = true)
                            kotlinx.coroutines.delay(70)
                            if (!acc.clickBottomSendButton()) acc.tapNextToBottomBox()
                        }
                    } else {
                        var sent = false
                        var tabSwitched = false
                        var searched = false
                        for (step in 0 until 12) {
                            val screenDump = acc.dumpScreenTree().toString()
                            val hasBox = acc.hasBottomMessageBox()
                            val headerMatches = (targetName.isNotBlank() && acc.isChatHeaderMatching(targetName)) ||
                                (twoWordsHint.isNotBlank() && acc.isChatHeaderMatching(twoWordsHint)) ||
                                (firstWord.isNotBlank() && acc.isChatHeaderMatching(firstWord))

                            // State 1: Already inside the target conversation -> type, verify text entered, click Send, poll until cleared!
                            if (hasBox && (headerMatches || (isGroupChatSend && targetName.isBlank()))) {
                                acc.typeIntoFocusedOrEditable(msgBody, submitSearch = false, bottomOnly = true)
                                kotlinx.coroutines.delay(40)
                                if (!acc.isBottomBoxEmpty()) {
                                    if (!acc.clickBottomSendButton()) {
                                        acc.tapNextToBottomBox()
                                    }
                                    for (wSend in 0 until 12) {
                                        kotlinx.coroutines.delay(30)
                                        if (acc.isBottomBoxEmpty()) break
                                    }
                                    if (!acc.isBottomBoxEmpty()) {
                                        if (!acc.clickBottomSendButton()) {
                                            acc.tapNextToBottomBox()
                                        }
                                        kotlinx.coroutines.delay(180)
                                    }
                                    sent = true
                                    break
                                } else {
                                    kotlinx.coroutines.delay(60)
                                    continue
                                }
                            }

                            // State 2: Inside a DIFFERENT conversation -> go Back to chat list
                            if (hasBox && !headerMatches) {
                                acc.performGlobal("back")
                                kotlinx.coroutines.delay(55)
                                continue
                            }

                            // State 3: On "הוספת אנשים" / "סיום" confirmation screen -> tap "סיום"
                            if (screenDump.contains("הוספת אנשים") || screenDump.contains("סיום") || screenDump.contains("Done")) {
                                if (!acc.clickNodeByText("סיום", skipEditable = true).has("error") ||
                                    !acc.clickNodeByText("Done", skipEditable = true).has("error")) {
                                    kotlinx.coroutines.delay(140)
                                    continue
                                }
                            }

                            // State 3b: Profile bottom sheet (contact card) opened -> dismiss with Back! (Never trigger on '@' in chat previews)
                            val isProfileSheet = !hasBox && (
                                screenDump.contains("שליחת אימייל") ||
                                screenDump.contains("קביעת פגישה") ||
                                screenDump.contains("הוספה לאנשי קשר") ||
                                screenDump.contains("Send email") ||
                                screenDump.contains("Schedule a meeting")
                            )
                            if (isProfileSheet) {
                                acc.performGlobal("back")
                                kotlinx.coroutines.delay(250)
                                continue
                            }

                            // State 4: Target contact/group is visible in the chat list -> tap safely (never header/profile)
                            var tappedContact = false
                            if (targetName.isNotBlank() && acc.clickChatListContact(targetName)) {
                                tappedContact = true
                            } else if (twoWordsHint.isNotBlank() && twoWordsHint != targetName && acc.clickChatListContact(twoWordsHint)) {
                                tappedContact = true
                            } else if (firstWord.isNotBlank() && firstWord != targetName && acc.clickChatListContact(firstWord)) {
                                tappedContact = true
                            }
                            if (tappedContact) {
                                for (wOpen in 0 until 15) {
                                    kotlinx.coroutines.delay(30)
                                    if (acc.hasBottomMessageBox()) break
                                }
                                continue
                            }

                            // State 5: Switch to the right bottom tab (Tab 2 Personal Chats / Tab 3 Spaces) if not switched yet
                            if (!tabSwitched) {
                                acc.clickGoogleChatBottomTab(isSpaces = isGroupChatSend)
                                tabSwitched = true
                                kotlinx.coroutines.delay(45)
                                if (isGroupChatSend && targetName.isBlank()) {
                                    val wb = acc.getWindowBounds()
                                    acc.tapAt(wb.centerX().toFloat(), wb.top + wb.height() * 0.25f)
                                    kotlinx.coroutines.delay(105)
                                }
                                continue
                            }

                            // State 6: Not visible on Tab 2/3 -> use Search or New Chat
                            if (!searched && targetName.isNotBlank()) {
                                val searchClicked = !acc.clickNodeByText("חיפוש בצ'אט", skipEditable = false).has("error") ||
                                    !acc.clickNodeByText("חיפוש", skipEditable = false).has("error") ||
                                    !acc.clickNodeByText("Search in chat", skipEditable = false).has("error") ||
                                    !acc.clickNodeByText("צ'אט חדש", skipEditable = false).has("error") ||
                                    !acc.clickNodeByText("New chat", skipEditable = false).has("error")
                                if (searchClicked) {
                                    searched = true
                                    kotlinx.coroutines.delay(120)
                                    acc.typeIntoFocusedOrEditable(targetName, submitSearch = true)
                                    kotlinx.coroutines.delay(260)
                                    acc.clickContactResultBelowSearch(targetName)
                                    for (wRes in 0 until 10) {
                                        kotlinx.coroutines.delay(50)
                                        if (acc.hasBottomMessageBox()) break
                                    }
                                    continue
                                }
                            }

                            // State 7: Stuck on unfamiliar screen -> Vision/UI self-heal ("רואה בעיניים")
                            if (selfHealClick("open chat with $targetName and send message", expectedPkg)) {
                                kotlinx.coroutines.delay(180)
                            } else {
                                kotlinx.coroutines.delay(100)
                            }
                        }
                        val finalHeaderOk = (targetName.isNotBlank() && acc.isChatHeaderMatching(targetName)) ||
                            (twoWordsHint.isNotBlank() && acc.isChatHeaderMatching(twoWordsHint)) ||
                            (firstWord.isNotBlank() && acc.isChatHeaderMatching(firstWord)) ||
                            (isGroupChatSend && targetName.isBlank())
                        if (!sent && acc.hasBottomMessageBox() && finalHeaderOk) {
                            acc.typeIntoFocusedOrEditable(msgBody, submitSearch = false, bottomOnly = true)
                            kotlinx.coroutines.delay(140)
                            if (!acc.clickBottomSendButton()) acc.tapNextToBottomBox()
                            kotlinx.coroutines.delay(150)
                            if (acc.isBottomBoxEmpty()) {
                                        sent = true
                            }
                        }
                        if (!sent) {
                            // One last Vision recovery attempt before reporting honest failure
                            if (aiVisionRecoverStep("send message '$msgBody' to $targetName in Google Chat", acc)) {
                                kotlinx.coroutines.delay(250)
                                sent = acc.isBottomBoxEmpty()
                            }
                        }
                        if (!sent) {
                            reportAsyncOutcome(false, "⚠️ לא הצלחתי להשלים את השליחה ל$targetName (נעצר לפני השליחה הסופית). בדוק את המסך.", "GoogleChat")
                        }
                    }
                }
                val retMatch = rxReturnTarget.find(q)
                if (retMatch != null) {
                    val rawRet = retMatch.groupValues[1].trim()
                    val retApp = appAliases.entries.sortedByDescending { it.key.length }.firstOrNull { rawRet.contains(it.key) }?.value ?: rawRet
                    kotlinx.coroutines.delay(220)
                    toolRegistry.executeTool("launch_app", org.json.JSONObject().put("app_name_or_package", retApp))
                } else if (!autoReturnPkg.isNullOrBlank() && isTikTokSend) {
                    kotlinx.coroutines.delay(180)
                    toolRegistry.executeTool("launch_app", org.json.JSONObject().put("app_name_or_package", autoReturnPkg))
                }
            }
            val memLabel = targetName.ifBlank { "קבוצה" }
            if (isGroupChatSend && targetName.isNotBlank()) {
                memoryManager.saveFact("last_chat_group", targetName)
                memoryManager.saveFact("chat_group_$targetName", targetName)
            } else if (targetName.contains(" ")) {
                memoryManager.saveFact("chat_contact_$targetName", targetName)
            }
            memoryManager.appendChatMessage(memLabel, "המשתמש", rawMsgBody, isBot = false)
            return if (isGroupChatSend) "שולח בקבוצה $memLabel, אדוני." else "שולח ל$memLabel, אדוני."
        }

        // 1a. T.A.R.S. / J.A.R.V.I.S. Live Personality Parameter Control (Humor / Honesty %)
        val pctMatch = Regex("(\\d{1,3})").find(q)
        if ((q.contains("הומור") || q.contains("ציניות") || q.contains("humor")) && pctMatch != null && (q.contains("רמת") || q.contains("תוריד") || q.contains("תעלה") || q.contains("כוון") || q.contains("שנה") || q.contains("%"))) {
            val pct = pctMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: 75
            prefs.humorLevel = pct
            return "רמת ההומור עודכנה ל-$pct%, אדוני."
        }
        if ((q.contains("כנות") || q.contains("ישירות") || q.contains("honesty")) && pctMatch != null && (q.contains("רמת") || q.contains("תוריד") || q.contains("תעלה") || q.contains("כוון") || q.contains("שנה") || q.contains("%"))) {
            val pct = pctMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: 90
            prefs.honestyLevel = pct
            return "פרמטר הכנות והישירות עודכן ל-$pct%, אדוני."
        }

        // 1a-00. Fast/Quality Voice Toggle & Person of Interest Admin Check (nhWe2nf24ag)
        if (q == "קול מהיר" || q == "מצב קול מהיר" || q == "דבר מהר") {
            prefs.fastVoiceMode = true
            return "מצב קול מהיר מופעל — תגובה מיידית ללא השהיה."
        }
        if (q == "קול איכותי" || q == "קול ג'ימיני") {
            prefs.fastVoiceMode = false
            return "מצב קול איכותי מופעל."
        }
        // 1a-00b. Eagle Eye ARIIA Intel Scan (o-Lmjw2yyII) & HAL 9000 (NqCCubrky00)
        if (q.contains("דוח מודיעין") || q.contains("סריקת אריה") || q.contains("מצב אריה")) {
            val notifs = try {
                com.aiassistant.device.service.AssistantNotificationListenerService.getRecentNotifications(10).optJSONArray("notifications")?.length() ?: 0
            } catch (_: Throwable) { 0 }
            val accOk = com.aiassistant.device.service.AssistantAccessibilityService.instance != null
            return "סריקת ARIIA הושלמה: $notifs התראות אחרונות נסרקו, נגישות=${if (accOk) "פעילה" else "כבויה"}, זיכרון פעיל. מוכן לפקודה, אדוני."
        }
        if (q.contains("פתח את הדלתות") || q.contains("האל 9000")) {
            return "מצטער דייב, אני חושש שאני לא יכול לעשות את זה... סתם, אדוני — כל המערכות פתוחות בפניך."
        }

        if (q.contains("עיצוב אדום") || q.contains("מצב הוט רוד") || q.contains("צבע אדום")) {
            prefs.hotrodTheme = true
            return "משנה עיצוב הולוגרפי לאדום-זהב של איירון מן, אדוני."
        }
        if (q.contains("עיצוב כחול") || q.contains("מצב כחול") || q.contains("עיצוב רגיל")) {
            prefs.hotrodTheme = false
            return "מחזיר עיצוב הולוגרפי לכחול סייבר, אדוני."
        }
        if (q.contains("מי האדמין") || q.contains("זיהוי אדמין") || q == "אדמין") {
            return "אדמין מאומת: אתה הבוס היחיד של המערכת, אדוני. כל ההגנות והבקרה אצלך."
        }

        // 1a-0. F.R.I.D.A.Y. Tactical Analysis & 400% Overdrive (YqW1rLmZed8)
        if (q.contains("פריידי") || q.contains("ניתוח מצב") || q.contains("מצב קרב")) {
            val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance
            val activePkg = acc?.getActivePackage().orEmpty().ifBlank { "מסך הבית" }
            val bat = try {
                val bm = getApplication<Application>().getSystemService(android.content.Context.BATTERY_SERVICE) as android.os.BatteryManager
                bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            } catch (_: Throwable) { -1 }
            return "פריידי סורקת: חלון פעיל='$activePkg', סוללה=${bat}%, הומור=${prefs.humorLevel}%, כנות=${prefs.honestyLevel}%. הכל מוכן לפעולה, בוס."
        }
        if (q.contains("כוח 400") || q.contains("מצב אוברדרייב") || q.contains("אוברדרייב")) {
            voiceManager.routeToExternalSpeaker(forceSpeaker = true)
            return "הכוח עלה ל-400 אחוז קיבולת, אדוני! מצב ביצועים מהיר מופעל."
        }

        // 1a2. J.A.R.V.I.S. Subsystem Integrity Watchdog (Age of Ultron / Dark Knight inspired)
        if (q == "בדיקת שלמות" || q == "מצב שלמות" || q == "בדיקת תקינות") {
            val accOk = com.aiassistant.device.service.AssistantAccessibilityService.instance != null
            val keyOk = prefs.apiKey.isNotBlank()
            val cm = getApplication<Application>().getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val netOk = cm.activeNetwork != null
            val bm = getApplication<Application>().getSystemService(android.content.Context.BATTERY_SERVICE) as android.os.BatteryManager
            val bat = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            return "בדיקת שלמות מערכת: נגישות=${if (accOk) "תקין" else "כבוי!"}, מפתח AI=${if (keyOk) "מחובר" else "חסר!"}, רשת=${if (netOk) "מקוונת" else "מנותקת!"}, סוללה=${bat}%."
        }

        // 1b. External Speakerphone Instant Control
        if (q.contains("כבה רמקול") || q.contains("בטל רמקול") || q.contains("חזור לאוזנייה") || q.contains("דבר מהאוזנייה")) {
            prefs.forceExternalSpeaker = false
            return "חזרתי לשמע רגיל, אדוני."
        }
        if (q.contains("רמקול חיצוני") || q == "הפעל רמקול" || q == "תדליק רמקול" || q == "תעביר לרמקול") {
            voiceManager.routeToExternalSpeaker(forceSpeaker = true)
            return "הרמקול החיצוני הופעל, אדוני."
        }

        // 1c. Download Song via YouTube -> Share -> Copy Link -> Lulaot (lulaot.co.il -> ytmp3.gl) -> Convert
        val dlPrefixes = listOf(
            "תוריד לי את השיר ", "תוריד לי שיר ", "הורד לי שיר ",
            "תוריד את השיר ", "הורד את השיר ", "להוריד את השיר ",
            "תוריד שיר ", "הורד שיר ", "להוריד שיר ",
            "תוריד את ", "הורד שיר: "
        )
        val matchedDl = dlPrefixes.firstOrNull { cleanSendHead.startsWith(it) }
        if (matchedDl != null) {
            val songName = cleanSendHead
                .removePrefix(matchedDl)
                .replace("מיוטיוב", "")
                .replace("ביוטיוב", "")
                .replace("מלולאות", "")
                .replace("בלולאות", "")
                .trim()
            if (songName.isNotBlank()) {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance
                    if (acc == null) {
                        reportAsyncOutcome(false, "⚠️ שירות הנגישות כבוי — לא ניתן להוריד אוטומטית.", "SongDownload")
                        return@launch
                    }
                    val enc = java.net.URLEncoder.encode(songName, "UTF-8")
                    toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", "https://www.youtube.com/results?search_query=$enc"))

                    // Wait up to 5s for YouTube search results to render
                    var menuOpened = false
                    for (w in 0 until 24) {
                        if (acc.getActivePackage().contains("youtube", ignoreCase = true)) {
                            acc.clickNodeByText("סגירה", skipEditable = true)
                            if (acc.clickFirstYouTubeVideoMenu()) {
                                menuOpened = true
                                break
                            }
                        }
                        kotlinx.coroutines.delay(200)
                    }
                    if (!menuOpened && aiVisionRecoverStep("open 3-dots menu of first video for '$songName'", acc)) {
                        menuOpened = true
                    }
                    if (!menuOpened) {
                        reportAsyncOutcome(false, "⚠️ נכשלתי ביוטיוב: לא נמצא תפריט 3 נקודות לסרטון '$songName'.", "SongDownload")
                        return@launch
                    }

                    // Wait for Share -> Copy Link
                    var shareClicked = false
                    for (s in 0 until 10) {
                        if (!acc.clickNodeByText("שיתוף", skipEditable = true).has("error") ||
                            !acc.clickNodeByText("Share", skipEditable = true).has("error")) {
                            shareClicked = true
                            break
                        }
                        kotlinx.coroutines.delay(150)
                    }
                    if (!shareClicked) {
                        reportAsyncOutcome(false, "⚠️ נכשלתי ביוטיוב: כפתור 'שיתוף' לא הופיע.", "SongDownload")
                        return@launch
                    }

                    var copyClicked = false
                    for (c in 0 until 12) {
                        if (!acc.clickNodeByText("העתקת הקישור", skipEditable = true).has("error") ||
                            !acc.clickNodeByText("העתק קישור", skipEditable = true).has("error") ||
                            !acc.clickNodeByText("Copy link", skipEditable = true).has("error")) {
                            copyClicked = true
                            break
                        }
                        kotlinx.coroutines.delay(150)
                    }
                    kotlinx.coroutines.delay(200)
                    val cm = getApplication<Application>().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val clipUrl = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                    if (!copyClicked && !clipUrl.contains("youtu")) {
                        reportAsyncOutcome(false, "⚠️ נכשלתי בהעתקת הקישור מיוטיוב.", "SongDownload")
                        return@launch
                    }

                    // Open Lulaot directly and scroll/click red button -> ytmp3.gl (with direct fallback)
                    toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", "https://lulaot.co.il/"))
                    var clickedRed = false
                    for (lTry in 0 until 16) {
                        val tStr = acc.dumpScreenTree().toString()
                        if (tStr.contains("Convert", ignoreCase = true) || tStr.contains("youtube.com/watch", ignoreCase = true)) {
                            clickedRed = true
                            break
                        }
                        if (!acc.clickNodeByText("הורדת MP3 מיוטיוב לחץ כאן", skipEditable = true).has("error") ||
                            !acc.clickNodeByText("MP3 מיוטיוב", skipEditable = true).has("error")) {
                            clickedRed = true
                            break
                        }
                        if (lTry == 4 || lTry == 8 || lTry == 12) {
                            acc.scrollForwardInPackage(acc.getActivePackage())
                        }
                        kotlinx.coroutines.delay(250)
                    }
                    if (!clickedRed) {
                        toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", "https://ytmp3.gl/"))
                    }

                    // Wait for ytmp3.gl converter input + Convert button
                    var converterReady = false
                    for (cTry in 0 until 24) {
                        val treeStr = acc.dumpScreenTree().toString()
                        if (treeStr.contains("Convert", ignoreCase = true) || treeStr.contains("youtube.com/watch", ignoreCase = true)) {
                            converterReady = true
                            break
                        }
                        kotlinx.coroutines.delay(250)
                    }
                    if (!converterReady) {
                        reportAsyncOutcome(false, "⚠️ אתר ההמרה (ytmp3.gl) לא נטען בזמן.", "SongDownload")
                        return@launch
                    }

                    if (!acc.clickFirstEditable()) {
                        acc.clickNodeByText("youtube.com/watch", skipEditable = false)
                    }
                    kotlinx.coroutines.delay(180)
                    val finalUrl = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                    if (finalUrl.contains("youtu")) {
                        acc.typeIntoFocusedOrEditable(finalUrl, submitSearch = false)
                    } else {
                        acc.pasteClipboardIntoFocusedOrEditable()
                    }
                    kotlinx.coroutines.delay(200)
                    if (acc.clickNodeByText("Convert", skipEditable = true).has("error")) {
                        aiVisionRecoverStep("click blue Convert button", acc)
                    }

                    // Wait for Download button and click it automatically!
                    var downloadReady = false
                    for (dTry in 0 until 30) {
                        val tStr = acc.dumpScreenTree().toString()
                        if (tStr.contains("Download", ignoreCase = true) && !tStr.contains("initializing conversion", ignoreCase = true)) {
                            downloadReady = true
                            break
                        }
                        kotlinx.coroutines.delay(400)
                    }
                    if (downloadReady) {
                        acc.clickNodeByText("Download", skipEditable = true)
                        reportAsyncOutcome(true, "השיר '$songName' הומר והתחלתי להוריד אותו, אדוני.", "SongDownload")
                    } else {
                        reportAsyncOutcome(false, "⚠️ ההמרה בלולאות עדיין רצה או נתקעה. בדוק את המסך ולחץ Download כשיופיע.", "SongDownload")
                    }
                }
                return "מתחיל הורדת '$songName' דרך יוטיוב ולולאות, אדוני."
            }
        }

        // 2. Fast Opener + Typer ("פתח <אפליקציה> וחפש/ותקליד <טקסט>")
        if (q.startsWith("פתח ") || q.startsWith("תפתח ") || q.startsWith("הפעל ") || q.startsWith("open ")) {
            val querySplit = rxAppQuery.find(qNoReturn)
            if (querySplit != null) {
                val searchQuery = querySplit.groupValues[1].trim()
                val appPart = qNoReturn.substring(0, querySplit.range.first)
                val rawApp = appPart.removePrefix("פתח ").removePrefix("תפתח ").removePrefix("הפעל ").removePrefix("open ").removePrefix("את ").trim()
                val mappedApp = appAliases.entries.sortedByDescending { it.key.length }.firstOrNull { appPart.contains(it.key) }?.value ?: rawApp
                if (mappedApp.isNotBlank() && searchQuery.isNotBlank()) {
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val enc = java.net.URLEncoder.encode(searchQuery, "UTF-8")
                        when (mappedApp) {
                            "YouTube" -> toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", "https://www.youtube.com/results?search_query=$enc"))
                            "Google", "Chrome", "GoogleExternal" -> runExternalGoogleSearch(searchQuery)
                            "Maps" -> toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", "geo:0,0?q=$enc"))
                            "Google Play" -> toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", "market://search?q=$enc"))
                            else -> {
                                toolRegistry.executeTool("launch_app", org.json.JSONObject().put("app_name_or_package", mappedApp))
                                val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance
                                if (acc != null) {
                                    if (mappedApp == "TikTok") {
                                        for (wp in 0 until 20) {
                                            if (acc.getActivePackage().contains("musically") || acc.getActivePackage().contains("trill")) break
                                            kotlinx.coroutines.delay(150)
                                        }
                                        kotlinx.coroutines.delay(250)
                                    } else {
                                        kotlinx.coroutines.delay(220)
                                    }
                                    var searchOpened = acc.hasEditableField()
                                    if (!searchOpened) {
                                        val searchLabels = listOf("חיפוש", "חפש", "Search", "גלה", "Discover")
                                        for (lbl in searchLabels) {
                                            if (!acc.clickNodeByText(lbl).has("error")) {
                                                searchOpened = true
                                                break
                                            }
                                        }
                                    }
                                    if (!searchOpened && mappedApp == "TikTok") {
                                        if (acc.clickSearchIconByViewId()) {
                                            kotlinx.coroutines.delay(300)
                                            searchOpened = acc.hasEditableField()
                                        }
                                        if (!searchOpened) {
                                            val wb = acc.getWindowBounds()
                                            val candidates = listOf(
                                                (wb.left + wb.width() * 0.09f) to (wb.top + wb.height() * 0.075f),
                                                (wb.left + wb.width() * 0.91f) to (wb.top + wb.height() * 0.075f),
                                                (wb.left + wb.width() * 0.09f) to (wb.top + wb.height() * 0.11f),
                                                (wb.left + wb.width() * 0.91f) to (wb.top + wb.height() * 0.11f)
                                            )
                                            for ((cx, cy) in candidates) {
                                                acc.tapAt(cx, cy)
                                                kotlinx.coroutines.delay(180)
                                                if (acc.hasEditableField()) break
                                            }
                                        }
                                    }
                                    for (w in 0 until 10) {
                                        kotlinx.coroutines.delay(250)
                                        if (mappedApp == "TikTok" && !acc.getActivePackage().contains("musically") && !acc.getActivePackage().contains("trill")) break
                                        if (acc.hasEditableField()) {
                                            acc.typeIntoFocusedOrEditable(searchQuery, submitSearch = true)
                                            kotlinx.coroutines.delay(200)
                                            if (mappedApp == "TikTok") {
                                                acc.clickNodeByText("חפש")
                                                acc.submitTopSearchFallback()
                                            } else {
                                                if (acc.clickNodeByText("חפש").has("error")) {
                                                    if (acc.clickNodeByText("חיפוש").has("error")) {
                                                        acc.clickNodeByText("Search")
                                                    }
                                                }
                                            }
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    }
                    return "פותח את $mappedApp ומקליד $searchQuery, אדוני."
                }
            }
        }

        // 3. Fast Search ("חפש ב<אפליקציה> <שאילתה>" / "תחפש ב<אפליקציה> <שאילתה>")
        if (cleanMsgInput.startsWith("חפש ") || cleanMsgInput.startsWith("תחפש ") || cleanMsgInput.startsWith("תבדוק ב") || cleanMsgInput.startsWith("search ")) {
            val afterVerb = cleanMsgInput
                .removePrefix("תחפש ")
                .removePrefix("חפש ")
                .removePrefix("תבדוק ")
                .removePrefix("search ")
                .trim()
            val matchedAlias = appAliases.entries.firstOrNull { (k, _) ->
                afterVerb.startsWith("ב$k ") || afterVerb.startsWith("$k ") || afterVerb.endsWith(" ב$k")
            }
            if (matchedAlias != null) {
                val mappedApp = matchedAlias.value
                val k = matchedAlias.key
                val searchQuery = when {
                    afterVerb.startsWith("ב$k ") -> afterVerb.removePrefix("ב$k ").trim()
                    afterVerb.startsWith("$k ") -> afterVerb.removePrefix("$k ").trim()
                    afterVerb.endsWith(" ב$k") -> afterVerb.removeSuffix(" ב$k").trim()
                    else -> ""
                }
                if (searchQuery.isNotBlank()) {
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val enc = java.net.URLEncoder.encode(searchQuery, "UTF-8")
                        when (mappedApp) {
                            "YouTube" -> toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", "https://www.youtube.com/results?search_query=$enc"))
                            "GoogleExternal", "Chrome" -> runExternalGoogleSearch(searchQuery)
                            "Google" -> {
                                _liveStatus.value = "🔍 מחפש בגוגל: $searchQuery..."
                                val webRes = toolRegistry.executeTool("web_search", org.json.JSONObject().put("query", searchQuery))
                                _liveStatus.value = null
                                _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = webRes.json.optString("summary", webRes.json.toString().take(900)))
                            }
                            "Maps" -> toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", "geo:0,0?q=$enc"))
                            "Google Play" -> toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", "market://search?q=$enc"))
                            else -> {
                                toolRegistry.executeTool("launch_app", org.json.JSONObject().put("app_name_or_package", mappedApp))
                                val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance
                                if (acc != null) {
                                    if (mappedApp == "TikTok") {
                                        for (wp in 0 until 20) {
                                            if (acc.getActivePackage().contains("musically") || acc.getActivePackage().contains("trill")) break
                                            kotlinx.coroutines.delay(150)
                                        }
                                        kotlinx.coroutines.delay(250)
                                    } else {
                                        kotlinx.coroutines.delay(220)
                                    }
                                    var searchOpened = acc.hasEditableField()
                                    if (!searchOpened) {
                                        val searchLabels = listOf("חיפוש", "חפש", "Search", "גלה", "Discover")
                                        for (lbl in searchLabels) {
                                            if (!acc.clickNodeByText(lbl).has("error")) {
                                                searchOpened = true
                                                break
                                            }
                                        }
                                    }
                                    if (!searchOpened && mappedApp == "TikTok") {
                                        if (acc.clickSearchIconByViewId()) {
                                            kotlinx.coroutines.delay(300)
                                            searchOpened = acc.hasEditableField()
                                        }
                                        if (!searchOpened) {
                                            val wb = acc.getWindowBounds()
                                            val candidates = listOf(
                                                (wb.left + wb.width() * 0.09f) to (wb.top + wb.height() * 0.075f),
                                                (wb.left + wb.width() * 0.91f) to (wb.top + wb.height() * 0.075f),
                                                (wb.left + wb.width() * 0.09f) to (wb.top + wb.height() * 0.11f),
                                                (wb.left + wb.width() * 0.91f) to (wb.top + wb.height() * 0.11f)
                                            )
                                            for ((cx, cy) in candidates) {
                                                acc.tapAt(cx, cy)
                                                kotlinx.coroutines.delay(180)
                                                if (acc.hasEditableField()) break
                                            }
                                        }
                                    }
                                    for (w in 0 until 10) {
                                        kotlinx.coroutines.delay(250)
                                        if (mappedApp == "TikTok" && !acc.getActivePackage().contains("musically") && !acc.getActivePackage().contains("trill")) break
                                        if (acc.hasEditableField()) {
                                            acc.typeIntoFocusedOrEditable(searchQuery, submitSearch = true)
                                            kotlinx.coroutines.delay(200)
                                            if (mappedApp == "TikTok") {
                                                acc.clickNodeByText("חפש")
                                                acc.submitTopSearchFallback()
                                            } else {
                                                if (acc.clickNodeByText("חפש").has("error")) {
                                                    if (acc.clickNodeByText("חיפוש").has("error")) {
                                                        acc.clickNodeByText("Search")
                                                    }
                                                }
                                            }
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    }
                    return "מחפש ב-$mappedApp: $searchQuery, אדוני."
                }
            }
        }

        val cleanOpenQ = cleanMsgInput
            .removePrefix("היי בוט ").removePrefix("הי בוט ").removePrefix("בוט ")
            .removePrefix("היי גרוויס ").removePrefix("היי ג'רוויס ").removePrefix("היי ג'ארוויס ")
            .removePrefix("היי ").removePrefix("ג'רוויס ").removePrefix("גרוויס ").removePrefix("ג'ארוויס ").trim()
        if (cleanOpenQ.startsWith("פתח ") || cleanOpenQ.startsWith("תפתח ") || cleanOpenQ.startsWith("לפתוח ") || cleanOpenQ.startsWith("הפעל ") || cleanOpenQ.startsWith("תפעיל ") || cleanOpenQ.startsWith("open ")) {
            val rawTarget = cleanOpenQ
                .removePrefix("תפתח ")
                .removePrefix("פתח ")
                .removePrefix("לפתוח ")
                .removePrefix("תפעיל ")
                .removePrefix("הפעל ")
                .removePrefix("open ")
                .removePrefix("לי ")
                .removePrefix("את ")
                .trim()
            val mapped = appAliases.entries.sortedByDescending { it.key.length }.firstOrNull { rawTarget.contains(it.key) }?.value ?: rawTarget
            if (mapped.isNotBlank()) {
                if (mapped == "Chat") {
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        com.aiassistant.device.tools.AppLauncherTool(getApplication()).launchApp("Chat")
                        kotlinx.coroutines.delay(280)
                    }
                } else {
                    com.aiassistant.device.tools.AppLauncherTool(getApplication()).launchApp(mapped)
                }
                return "פותח את $mapped, אדוני."
            }
        }
        val learnedPlaybook = memoryManager.findPlaybook(input)
        if (learnedPlaybook != null) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                for (i in 0 until learnedPlaybook.length()) {
                    val step = learnedPlaybook.optJSONObject(i) ?: continue
                    val tName = step.optString("tool")
                    val tArgs = step.optJSONObject("args") ?: org.json.JSONObject()
                    if (tName.isNotBlank()) {
                        toolRegistry.executeTool(tName, tArgs)
                        kotlinx.coroutines.delay(if (tName == "launch_app" || tName == "open_url") 450L else 150L)
                    }
                }
            }
            return "מבצע מתכון מהיר שנלמד, אדוני."
        }
        val cachedMacro = memoryManager.findMacro(input)
        if (cachedMacro != null) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                toolRegistry.executeTool(cachedMacro.first, org.json.JSONObject(cachedMacro.second))
            }
            return "מבצע קיצור שמור, אדוני."
        }
        val nameLow = prefs.assistantName.lowercase()
        if (q in listOf(nameLow, "היי", "הי", "שלום", "הלו", "אהלן", "היי $nameLow", "שלום $nameLow", "הלו $nameLow", "היי ג'ארוויס", "שלום ג'ארוויס", "ג'ארוויס", "hey jarvis", "jarvis", "hi", "hello")) {
            return voiceManager.randomWakeAck(prefs.assistantName)
        }
        if (q in listOf("מה נשמע", "מה קורה", "מה המצב", "איך אתה", "מה שלומך")) {
            return "הכול תקין ומהיר, אדוני. במה מטפלים?"
        }
        if (q in listOf("בוקר טוב", "בוקר אור")) {
            return "בוקר טוב, אדוני. המערכות מוכנות."
        }
        if (q in listOf("תודה", "תודה רבה", "אלוף")) {
            return "תמיד לשירותך, אדוני."
        }
        if (q.contains("מצב לילה") || q in listOf("לילה טוב", "לילה טוב ג'ארוויס")) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                toolRegistry.executeTool("set_volume", org.json.JSONObject().put("stream", "media").put("level_percent", 20))
            }
            return "לילה טוב, אדוני. הנמכתי את העוצמה."
        }
        if (q.contains("תגביר") || q.contains("הגבר עוצמה")) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                toolRegistry.executeTool("set_volume", org.json.JSONObject().put("stream", "media").put("level_percent", 85))
            }
            return "מגביר עוצמה, אדוני."
        }
        if (q.contains("תנמיך") || q.contains("הנמך עוצמה")) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                toolRegistry.executeTool("set_volume", org.json.JSONObject().put("stream", "media").put("level_percent", 25))
            }
            return "מנמיך עוצמה, אדוני."
        }
        if (false) {
            return voiceManager.randomWakeAck(prefs.assistantName)
        }
        return when {
            ((q.contains("להוריד") || q.contains("תוריד") || q.contains("הורד")) && !q.contains("אפליקצי") && !q.contains("עדכון") && !q.contains("apk")) || q.contains("העבר מיוטיוב לגוגל") || q.contains("העתק קישור מיוטיוב") -> {
                val songQuery = q
                    .replace("אני רוצה", "")
                    .replace("אפשר", "")
                    .replace("תוריד לי", "")
                    .replace("להוריד", "")
                    .replace("תוריד", "")
                    .replace("הורד", "")
                    .replace("את השיר", "")
                    .replace("שיר", "")
                    .replace("העבר מיוטיוב לגוגל", "")
                    .replace("העתק קישור מיוטיוב", "")
                    .trim()
                if (songQuery.isNotBlank()) {
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        var ytUrl = ""
                        try {
                            val enc = java.net.URLEncoder.encode(songQuery, "UTF-8")
                            val client = fastHttpClient
                            val req = okhttp3.Request.Builder()
                                .url("https://www.youtube.com/results?search_query=$enc")
                                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                                .build()
                            val html = client.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                            val vidMatch = Regex("\"videoId\":\"([A-Za-z0-9_-]{11})\"").find(html)
                            if (vidMatch != null) {
                                ytUrl = "https://youtu.be/${vidMatch.groupValues[1]}"
                            }
                        } catch (_: Throwable) {}

                        if (ytUrl.isNotBlank()) {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                val cm = getApplication<Application>().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("YouTube", ytUrl))
                            }
                        } else {
                            val enc = java.net.URLEncoder.encode(songQuery, "UTF-8")
                            ytUrl = "https://www.youtube.com/results?search_query=$enc"
                        }

                        val site = prefs.targetLinkSite.ifBlank { "לולאות" }
                        if (site.startsWith("http")) {
                            toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", site))
                        } else {
                            val siteEnc = java.net.URLEncoder.encode(site, "UTF-8")
                            toolRegistry.executeTool("open_url", org.json.JSONObject().put("url", "https://www.google.com/search?q=$siteEnc"))
                            for (_w in 0 until 15) { kotlinx.coroutines.delay(80); if (com.aiassistant.device.service.AssistantAccessibilityService.instance?.hasEditableField() == true) break }
                            val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance
                            if (acc != null) {
                                acc.clickLinkBelowSearchBar(site)
                            }
                        }

                        val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance
                        if (acc != null) {
                            for (w in 0 until 16) {
                                kotlinx.coroutines.delay(300)
                                if (acc.hasEditableField()) {
                                    acc.typeIntoFocusedOrEditable(ytUrl)
                                    break
                                }
                            }
                        }
                    }
                    return "השגתי את הקישור של '$songQuery', פותח את אתר היעד ומדביק אותו שם, אדוני."
                }
                "איזה שיר לחפש, אדוני?"
            }
            q.contains("מצב חופשי") || q.contains("חלונית קטנה") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    com.aiassistant.device.service.AssistantAccessibilityService.instance?.moveCurrentAppToFreeform()
                }
                return "מעביר את האפליקציה למצב חופשי, אדוני."
            }
            q.contains("תשמע אותי כל הזמן") || q.contains("שישמע אותי כל הזמן") || q.contains("האזנה רציפה") || q.contains("תדליק את הרמקול") -> {
                setScreenOffBackgroundService(true)
                "הפעלתי האזנה רציפה ברקע, אדוני."
            }
            ((q.contains("שיר") || q.contains("מוזיק")) && (q.contains("דליק") || q.contains("דלק") || q.contains("שים") || q.contains("תן") || q.contains("נגן") || q.contains("פעיל") || q.contains("הפעל") || q.contains("שמיע") || q.contains("ערבב")) && !q.contains("כבה") && !q.contains("עצור") && !q.contains("הפסק") && !q.contains("סגור") && !q.contains("הורד") && !q.contains("חדשים")) || q.startsWith("נגן את ") || q.startsWith("תנגן ") -> {
                val songFilter = q
                    .replace("להדליק לי שיר", "")
                    .replace("להדליק שיר", "")
                    .replace("תדליק לי שיר", "")
                    .replace("תדליק שיר", "")
                    .replace("הדלק שיר", "")
                    .replace("תשים לי שיר", "")
                    .replace("תשים שיר", "")
                    .replace("שים לי שיר", "")
                    .replace("שים שיר", "")
                    .replace("להפעיל שיר", "")
                    .replace("תפעיל שיר", "")
                    .replace("תפעיל מוזיקה", "")
                    .replace("להדליק מוזיקה", "")
                    .replace("תדליק מוזיקה", "")
                    .replace("תנגן שיר", "")
                    .replace("לנגן שיר", "")
                    .replace("תשמיע שיר", "")
                    .replace("תערבב שירים", "")
                    .replace("נגן את ", "")
                    .replace("תנגן ", "")
                    .trim()
                return com.aiassistant.device.tools.InternalMusicPlayer.playShuffle(getApplication(), songFilter)
            }
            q.contains("כבה שיר") || q.contains("תכבה שיר") || q.contains("כבה את השיר") || q.contains("תכבה את השיר") || q.contains("כבה מוזיקה") || q.contains("תכבה מוזיקה") || q.contains("סגור שיר") || q.contains("סגור מוזיקה") -> {
                return com.aiassistant.device.tools.InternalMusicPlayer.stop(getApplication())
            }
            q in listOf("שיר הבא", "דלג שיר", "תעביר שיר", "הבא") || q.contains("תעביר לשיר הבא") -> {
                return com.aiassistant.device.tools.InternalMusicPlayer.next(getApplication())
            }
            q in listOf("שיר קודם", "תחזיר שיר", "שיר אחורה", "הקודם") || q.contains("חזור לשיר הקודם") -> {
                return com.aiassistant.device.tools.InternalMusicPlayer.previous(getApplication())
            }
            q.contains("העבר קדימה") || q.contains("תעביר קדימה") || q.contains("דלג קדימה") || q.contains("קדימה 10") -> {
                return com.aiassistant.device.tools.InternalMusicPlayer.seekForward()
            }
            q.contains("תחזיר אחורה") || q.contains("החזר אחורה") || q.contains("תעביר אחורה") || q.contains("אחורה 10") -> {
                return com.aiassistant.device.tools.InternalMusicPlayer.seekBackward()
            }
            q.contains("עצור מוזיקה") || q.contains("עצור שיר") || q.contains("עצור את השיר") || q.contains("תעצור שיר") || q.contains("תעצור את השיר") || q.contains("הפסק מוזיקה") || q.contains("השהה שיר") || q.contains("השהה מוזיקה") -> {
                return com.aiassistant.device.tools.InternalMusicPlayer.pause(getApplication())
            }
            q.contains("המשך מוזיקה") || q.contains("המשך שיר") || q.contains("תמשיך שיר") || q.contains("תמשיך את השיר") || q == "הפעל מוזיקה" -> {
                return com.aiassistant.device.tools.InternalMusicPlayer.resume(getApplication())
            }
            q.contains("כמה זמן יקח לי ל") || q.contains("כמה זמן נסיעה ל") || q.contains("זמן נסיעה ל") || q.contains("איך מגיעים ל") -> {
                val dest = q
                    .replace("כמה זמן יקח לי ל", "")
                    .replace("כמה זמן נסיעה ל", "")
                    .replace("זמן נסיעה ל", "")
                    .replace("איך מגיעים ל", "")
                    .trim()
                if (dest.isNotBlank()) {
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        _liveStatus.value = "🗺️ מחשב מסלול אל $dest..."
                        val lm = getApplication<Application>().getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
                        @Suppress("MissingPermission")
                        val loc = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                            ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
                        val lat1 = loc?.latitude ?: 31.7857
                        val lon1 = loc?.longitude ?: 35.2124
                        val client = fastHttpClient
                        val enc = java.net.URLEncoder.encode("$dest ישראל", "UTF-8")
                        val geoReq = okhttp3.Request.Builder()
                            .url("https://nominatim.openstreetmap.org/search?q=$enc&format=json&limit=1")
                            .header("User-Agent", "JarvisAndroidAssistant/1.0")
                            .build()
                        val geoBody = try { client.newCall(geoReq).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" } } catch (_: Throwable) { "" }
                        val geoArr = try { org.json.JSONArray(geoBody) } catch (_: Throwable) { org.json.JSONArray() }
                        val replyMsg = if (geoArr.length() > 0) {
                            val o = geoArr.getJSONObject(0)
                            val lat2 = o.getDouble("lat")
                            val lon2 = o.getDouble("lon")
                            val rUrl = "https://router.project-osrm.org/route/v1/driving/$lon1,$lat1;$lon2,$lat2?overview=false"
                            val rBody = try { client.newCall(okhttp3.Request.Builder().url(rUrl).build()).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" } } catch (_: Throwable) { "" }
                            val route = try { org.json.JSONObject(rBody).optJSONArray("routes")?.optJSONObject(0) } catch (_: Throwable) { null }
                            if (route != null) {
                                val km = "%.1f".format(route.getDouble("distance") / 1000.0)
                                val min = kotlin.math.max(1, (route.getDouble("duration") / 60.0).toInt())
                                "מהמיקום הנוכחי שלך אל $dest: מרחק $km ק\"מ, זמן נסיעה משוער כ-$min דקות."
                            } else {
                                "לא הצלחתי לחשב מסלול ל-$dest כרגע."
                            }
                        } else {
                            "לא הצלחתי לאתר את היעד '$dest'."
                        }
                        _liveStatus.value = null
                        _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = replyMsg)
                        if (prefs.autoSpeakResponses) voiceManager.speak(replyMsg)
                    }
                    return "מחשב זמן נסיעה מהמיקום שלך אל $dest, אדוני."
                }
                "לאן לחשב זמן נסיעה, אדוני?"
            }
            q.startsWith("מחק קובץ ") || q.startsWith("תמחק קובץ ") -> {
                val fName = q.removePrefix("תמחק קובץ ").removePrefix("מחק קובץ ").trim()
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val res = toolRegistry.executeTool("delete_file", org.json.JSONObject().put("path_or_name", fName))
                    _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = "תוצאת מחיקה: ${res.json}")
                }
                return "מטפל במחיקת '$fName' פנימית, אדוני."
            }
            q in listOf("איפה אני", "מה המיקום שלי", "מיקום") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val locRes = toolRegistry.executeTool("get_current_location", org.json.JSONObject())
                    _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = "מיקום נוכחי: ${locRes.json}")
                }
                return "בודק מיקום פנימית, אדוני."
            }
            q.startsWith("חפש קובץ ") || q.startsWith("מצא קובץ ") || q.contains("מה יש בהורדות") -> {
                val fQuery = q.removePrefix("חפש קובץ ").removePrefix("מצא קובץ ").trim()
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val res = if (q.contains("הורדות")) {
                        toolRegistry.executeTool("list_files", org.json.JSONObject().put("directory", "Download"))
                    } else {
                        toolRegistry.executeTool("search_files", org.json.JSONObject().put("query", fQuery))
                    }
                    _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = "קבצים שנמצאו: ${res.json.toString().take(800)}")
                }
                return "סורק קבצים פנימית, אדוני."
            }
            q.contains("בדוק שירים חדשים") || q.contains("שירים חדשים ביוטיוב") || q.contains("סרוק זמרים") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val bridge = com.aiassistant.device.tools.MusicYouTubeBridge(getApplication())
                    val releases = bridge.syncAndCheck(forceCheck = true)
                    val artistsCount = bridge.getSavedArtists().size
                    val msg = if (releases.isNotEmpty()) {
                        "נמצאו שירים חדשים ביוטיוב:\n" + releases.joinToString("\n")
                    } else {
                        "סרקתי $artistsCount זמרים מנגן המוזיקה מול יוטיוב — כרגע אין שירים חדשים יותר מהאחרונים, אעדכן אותך ברגע שייצא שיר חדש."
                    }
                    _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = msg)
                }
                return "בודק מול סוכן המוזיקה וסוכן היוטיוב, אדוני."
            }
            q in listOf("מה השעה", "מה השעה?", "what time is it") -> {
                val now = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                "השעה $now, אדוני."
            }
            q.contains("הדלק פנס") || q.contains("תדליק פנס") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("toggle_flashlight", org.json.JSONObject().put("enable", true))
                }
                "הפנס דולק, אדוני."
            }
            q.contains("כבה פנס") || q.contains("תכבה פנס") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("toggle_flashlight", org.json.JSONObject().put("enable", false))
                }
                "הפנס כבוי, אדוני."
            }
            q.contains("הגבר ווליום") || q.contains("תגביר ווליום") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("adjust_volume", org.json.JSONObject().put("direction", "up"))
                }
                "מגביר ווליום, אדוני."
            }
            q.contains("הנמך ווליום") || q.contains("תנמיך ווליום") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("adjust_volume", org.json.JSONObject().put("direction", "down"))
                }
                "מנמיך ווליום, אדוני."
            }
            q.contains("צלם מסך") || q.contains("צילום מסך") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    kotlinx.coroutines.delay(180)
                    toolRegistry.executeTool("take_system_screenshot", org.json.JSONObject())
                }
                "מצלם מסך, אדוני."
            }
            q.contains("נעל מסך") || q.contains("כבה מסך") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("screen_global_action", org.json.JSONObject().put("action", "lock_screen"))
                }
                "נועל מסך, אדוני."
            }
            q.contains("הגדרות מהירות") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("screen_global_action", org.json.JSONObject().put("action", "quick_settings"))
                }
                "פותח הגדרות מהירות, אדוני."
            }
            q.contains("וילון התראות") || q.contains("פתח התראות") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("screen_global_action", org.json.JSONObject().put("action", "notifications"))
                }
                "פותח התראות, אדוני."
            }
            q.contains("וויפי") || q.contains("wifi") || q.contains("wi-fi") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("open_wifi_settings", org.json.JSONObject())
                }
                "פותח שליטת Wi-Fi מהירה, אדוני."
            }
            q.contains("בלוטות") || q.contains("bluetooth") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("open_bluetooth_settings", org.json.JSONObject())
                }
                "פותח שליטת בלוטות', אדוני."
            }
            q.contains("מצב טיסה") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    com.aiassistant.device.tools.DeviceControlTool(getApplication()).openAirplaneSettings()
                }
                "פותח הגדרות מצב טיסה, אדוני."
            }
            q.contains("מצב שקט") || q.contains("שים על שקט") || q.contains("השתק טלפון") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("set_ringer_mode", org.json.JSONObject().put("mode", "silent"))
                }
                "מעביר למצב שקט, אדוני."
            }
            q.contains("מצב רטט") || q.contains("שים על רטט") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("set_ringer_mode", org.json.JSONObject().put("mode", "vibrate"))
                }
                "מעביר למצב רטט, אדוני."
            }
            q.contains("מצב רגיל") || q.contains("החזר צלצול") || q.contains("בטל שקט") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("set_ringer_mode", org.json.JSONObject().put("mode", "normal"))
                }
                "מחזיר לצלצול רגיל, אדוני."
            }
            q.contains("הגבר בהירות") || q.contains("תגביר בהירות") || q.contains("בהירות מקסימלית") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("set_brightness", org.json.JSONObject().put("level", 240))
                }
                "מגביר בהירות מסך, אדוני."
            }
            q.contains("הנמך בהירות") || q.contains("תנמיך בהירות") || q.contains("בהירות נמוכה") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("set_brightness", org.json.JSONObject().put("level", 45))
                }
                "מנמיך בהירות מסך, אדוני."
            }
            q.contains("מה התאריך") || q.contains("איזה תאריך") || q.contains("איזה יום היום") || q == "מה היום" -> {
                val sdf = java.text.SimpleDateFormat("EEEE, dd/MM/yyyy", java.util.Locale("he", "IL"))
                "היום ${sdf.format(java.util.Date())}, אדוני."
            }
            q.contains("מי אתה") || q.contains("מה אתה יודע") || q in listOf("בדיקה", "עובד", "עובד?", "אתה עובד") -> {
                "אני ${prefs.assistantName}, העוזר האישי שלך. הפקודות המהירות (אפליקציות, מוזיקה, מערכת, קבצים, ניווט, טיימרים ושיחות) עובדות מיידית בלי לצרוך מכסת API."
            }
            q.contains("ווליום מקסימלי") || q.contains("מקסימום ווליום") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("set_volume", org.json.JSONObject().put("stream", "media").put("level_percent", 100))
                }
                "ווליום על מקסימום, אדוני."
            }
            q.contains("השתק מדיה") || q.contains("השתק ווליום") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("set_volume", org.json.JSONObject().put("stream", "media").put("level_percent", 0))
                }
                "השתקתי מדיה, אדוני."
            }
            q in listOf("חזור אחורה", "אחורה") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("screen_global_action", org.json.JSONObject().put("action", "back"))
                }
                "חוזר אחורה, אדוני."
            }
            q in listOf("מסך הבית", "למסך הבית", "בית") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("screen_global_action", org.json.JSONObject().put("action", "home"))
                }
                "עובר למסך הבית, אדוני."
            }
            q in listOf("אפליקציות אחרונות", "פתח אחרונות") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    toolRegistry.executeTool("screen_global_action", org.json.JSONObject().put("action", "recents"))
                }
                "פותח אפליקציות אחרונות, אדוני."
            }
            q.contains("טיימר") -> {
                val numMatch = Regex("(\\d+)").find(q)
                val valNum = numMatch?.groupValues?.get(1)?.toIntOrNull()
                if (valNum != null && valNum > 0) {
                    val secs = if (q.contains("שני")) valNum else if (q.contains("שע")) valNum * 3600 else valNum * 60
                    val unit = if (q.contains("שני")) "שניות" else if (q.contains("שע")) "שעות" else "דקות"
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        toolRegistry.executeTool("set_timer", org.json.JSONObject().put("seconds", secs).put("message", "J.A.R.V.I.S."))
                    }
                    "מפעיל טיימר ל-$valNum $unit, אדוני."
                } else null
            }
            q.contains("שעון מעורר") || q.contains("תעיר אותי ב") -> {
                val timeMatch = Regex("(\\d{1,2})[:.](\\d{2})").find(q)
                if (timeMatch != null) {
                    val h = timeMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 7
                    val m = timeMatch.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        toolRegistry.executeTool("set_alarm", org.json.JSONObject().put("hour", h).put("minute", m).put("message", "J.A.R.V.I.S."))
                    }
                    "מכוון שעון מעורר ל-%02d:%02d, אדוני.".format(h, m)
                } else null
            }
            q.startsWith("תתקשר ל") || q.startsWith("התקשר ל") || q.startsWith("חייג ל") || q.startsWith("תחייג ל") -> {
                val target = q
                    .removePrefix("תתקשר ל")
                    .removePrefix("התקשר ל")
                    .removePrefix("תחייג ל")
                    .removePrefix("חייג ל")
                    .trim()
                if (target.isNotBlank()) {
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val digits = target.filter { it.isDigit() || it == '+' }
                        if (digits.length >= 7) {
                            toolRegistry.executeTool("make_phone_call", org.json.JSONObject().put("phone_number", digits))
                        } else {
                            val cRes = com.aiassistant.device.tools.ContactsTool(getApplication()).searchContacts(target)
                            val arr = cRes.optJSONArray("matches")
                            val phone = arr?.optJSONObject(0)?.optString("phone", "")
                                ?: arr?.optJSONObject(0)?.optString("number", "")
                                ?: ""
                            if (phone.isNotBlank()) {
                                toolRegistry.executeTool("make_phone_call", org.json.JSONObject().put("phone_number", phone))
                            } else {
                                _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = "לא מצאתי מספר טלפון עבור '$target'.")
                            }
                        }
                    }
                    "מחייג אל $target, אדוני."
                } else null
            }
            q.contains("מייל אחרון") || q.contains("מיילים") || q.contains("בדוק ג'ימייל") || q.contains("בדוק גימייל") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    _liveStatus.value = "📧 בודק Gmail בענן..."
                    val gwt = com.aiassistant.device.tools.GoogleWorkspaceTool(getApplication(), prefs)
                    val res = gwt.searchGmail("", 5)
                    _liveStatus.value = null
                    val msg = if (res.has("error")) {
                        "כדי לקרוא מיילים ישירות כאן, הדבק טוקן Google OAuth בהגדרות (חינם וללא אשראי)."
                    } else {
                        val arr = res.optJSONArray("messages")
                        if (arr == null || arr.length() == 0) "לא נמצאו מיילים חדשים."
                        else buildString {
                            appendLine("מיילים אחרונים:")
                            for (i in 0 until arr.length().coerceAtMost(5)) {
                                val m = arr.getJSONObject(i)
                                val hdrs = m.optJSONArray("headers")
                                var subj = "(ללא נושא)"
                                var from = ""
                                if (hdrs != null) {
                                    for (h in 0 until hdrs.length()) {
                                        val ho = hdrs.getJSONObject(h)
                                        if (ho.optString("name").equals("Subject", true)) subj = ho.optString("value")
                                        if (ho.optString("name").equals("From", true)) from = ho.optString("value").substringBefore("<").trim()
                                    }
                                }
                                appendLine("• $subj — $from")
                            }
                        }.trim()
                    }
                    _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = msg)
                }
                return "בודק Gmail בענן, אדוני."
            }
            q.contains("בדוק דרייב") || q.contains("קבצים בדרייב") || q.contains("גוגל דרייב") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    _liveStatus.value = "☁️ בודק Google Drive..."
                    val gwt = com.aiassistant.device.tools.GoogleWorkspaceTool(getApplication(), prefs)
                    val res = gwt.searchDriveFiles("")
                    _liveStatus.value = null
                    val msg = if (res.has("error")) {
                        "כדי לקרוא קבצים מ-Google Drive, הדבק טוקן Google OAuth בהגדרות."
                    } else {
                        val arr = res.optJSONArray("files")
                        if (arr == null || arr.length() == 0) "לא נמצאו קבצים בדרייב."
                        else buildString {
                            appendLine("קבצים אחרונים בדרייב:")
                            for (i in 0 until arr.length().coerceAtMost(6)) {
                                appendLine("• ${arr.getJSONObject(i).optString("name")}")
                            }
                        }.trim()
                    }
                    _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = msg)
                }
                return "בודק Google Drive, אדוני."
            }
            q.contains("מה יש לי ביומן") || q.contains("פגישות ביומן") || q.contains("בדוק יומן") -> {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    _liveStatus.value = "📅 בודק יומן Google..."
                    val gwt = com.aiassistant.device.tools.GoogleWorkspaceTool(getApplication(), prefs)
                    val res = gwt.listCloudCalendarEvents(6)
                    _liveStatus.value = null
                    val msg = if (res.has("error")) {
                        "כדי לקרוא את יומן Google, הדבק טוקן Google OAuth בהגדרות."
                    } else {
                        val arr = res.optJSONArray("events")
                        if (arr == null || arr.length() == 0) "אין אירועים קרובים ביומן."
                        else buildString {
                            appendLine("אירועים קרובים ביומן:")
                            for (i in 0 until arr.length()) {
                                val ev = arr.getJSONObject(i)
                                appendLine("• ${ev.optString("summary")} (${ev.optString("start").take(16).replace("T", " ")})")
                            }
                        }.trim()
                    }
                    _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = msg)
                }
                return "בודק יומן Google, אדוני."
            }
            q.startsWith("כמה זה ") -> {
                val expr = q.removePrefix("כמה זה ").replace("כפול", "*").replace("חלקי", "/").replace("פלוס", "+").replace("ועוד", "+").replace("פחות", "-").replace("מינוס", "-").trim()
                val m = Regex("^(-?\\d+(?:\\.\\d+)?)\\s*([+\\-*/xX])\\s*(-?\\d+(?:\\.\\d+)?)$").find(expr)
                if (m != null) {
                    val a = m.groupValues[1].toDoubleOrNull()
                    val op = m.groupValues[2]
                    val b = m.groupValues[3].toDoubleOrNull()
                    if (a != null && b != null) {
                        val resVal = when (op) {
                            "+" -> a + b
                            "-" -> a - b
                            "*", "x", "X" -> a * b
                            "/" -> if (b != 0.0) a / b else Double.NaN
                            else -> Double.NaN
                        }
                        if (!resVal.isNaN()) {
                            val formatted = if (resVal % 1.0 == 0.0) resVal.toLong().toString() else "%.2f".format(resVal)
                            "התוצאה היא $formatted, אדוני."
                        } else null
                    } else null
                } else null
            }
            q.contains("מה הסוללה") || q.contains("כמה סוללה") || q in listOf("סטטוס", "מצב מכשיר") -> {
                val bm = getApplication<Application>().getSystemService(android.content.Context.BATTERY_SERVICE) as android.os.BatteryManager
                val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                val now = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                "הסוללה ב-$pct%, השעה $now, הכול תקין, אדוני."
            }
            else -> null
        }
    }

    fun triggerAgentCouncilNow() {
        val telemetry = memoryManager.getDailyTelemetry().ifBlank { "אין שגיאות טכניות רשומות היום." }
        val convs = memoryManager.getDailyConversations().ifBlank { "אין שיחות מתועדות עדיין היום." }
        sendMessage(
            "כנס עכשיו ישיבת סוכנים: כל סוכן ימסור את היסטוריית האחריות שלו מהיום — סוכן ג'מיני יציג את כל השיחות שהיו היום עם המשתמש ($convs), וממיר הדיבור, 10 סוכני האפליקציות, סוכן Google Chat, הניווט והמסך המפוצל ידווחו מה עבד ומה נתקע ($telemetry). הצליבו את המידע ('אחד ועוד אחד'), זהו הרגלים חוזרים של המשתמש והציעו עבורם פרוטוקול אוטומטי במילה אחת, ושמרו ב-save_memory למחר."
        )
    }

    val requestedTab = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
    val requestedArRadar = kotlinx.coroutines.flow.MutableStateFlow(false)
    val requestedMapSubTab = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)

    fun analyzePendingCornerScreen() {
        val b64 = com.aiassistant.device.service.AssistantAccessibilityService.pendingCornerScreenB64
        val txt = com.aiassistant.device.service.AssistantAccessibilityService.pendingCornerScreenText.orEmpty()
        com.aiassistant.device.service.AssistantAccessibilityService.pendingCornerScreenB64 = null
        com.aiassistant.device.service.AssistantAccessibilityService.pendingCornerScreenText = null
        if (b64.isNullOrBlank()) {
            val prompt = if (txt.isNotBlank()) {
                "נתח וסכם בקצרה מה מופיע כרגע על המסך שלי לפי המידע הבא: ${txt.take(2500)}"
            } else {
                "תסתכל רגע על המסך שלי (capture_screen_visual / read_screen) ונתח או סכם בקצרה."
            }
            sendMessage(prompt)
            return
        }
        _messages.value = _messages.value + ChatMessage(role = MessageRole.USER, text = "מה אני רואה כרגע על המסך?")
        _isRunning.value = true
        _liveStatus.value = "👁️ מנתח את המסך שצולם..."
        viewModelScope.launch {
            val analysis = analyzeImageWithGodsEye(b64)
            _liveStatus.value = null
            _isRunning.value = false
            _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = analysis)
            if (!analysis.startsWith("שגיאה") && !analysis.startsWith("נדרש")) {
                voiceManager.speak(analysis.take(240), instantLocal = true)
            }
        }
    }
    val requestedMapQuery = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val godsEyeTarget = MutableStateFlow("")
    val navDestRequest = MutableStateFlow("")
    val shazamAutoStart = MutableStateFlow(false)

    suspend fun identifySongWithShazam(wavBase64: String): Triple<String, String, String> {
        val key = prefs.getPrimaryApiKey()
        if (key.isBlank()) return Triple("נדרש מפתח Gemini API בהגדרות כדי לזהות שירים.", "", "")
        val parts = org.json.JSONArray()
            .put(org.json.JSONObject().put("text", "האזן לקטע האודיו הזה בסגנון Shazam (זיהוי שירים). זהה במדויק את שם השיר, הזמר/אמן, וחפש בגוגל את הקישור הרשמי שלו ביוטיוב (YouTube). החזר בעברית תשובה קצרה וברורה, ובסוף הוסף שתי שורות בדיוק בפורמט:\nSONG: שם השיר - שם הזמר\nYT_URL: https://www.youtube.com/watch?v=... (אם מצאת קישור יוטיוב מדויק)"))
            .put(org.json.JSONObject().put("inlineData", org.json.JSONObject().put("mimeType", "audio/wav").put("data", wavBase64)))
        val contents = org.json.JSONArray().put(org.json.JSONObject().put("role", "user").put("parts", parts))
        val searchTool = org.json.JSONArray().put(org.json.JSONObject().put("google_search", org.json.JSONObject()))
        val res = apiClient.generateContent(
            apiKey = key,
            model = prefs.modelName.ifBlank { "gemini-2.5-flash" },
            systemInstruction = "אתה תחליף Shazam מתקדם המזהה שירים מאודיו (מילים, לחן, שפה, קצב) ומאתר מיד את השיר ביוטיוב.",
            contents = contents,
            tools = searchTool,
            disableThinking = true
        )
        val raw = res.getOrNull()?.text?.trim().orEmpty()
        if (raw.isBlank()) return Triple("לא הצלחתי לזהות את השיר. נסה להקליט שוב קרוב יותר לרמקול.", "", "")
        val sm = Regex("SONG:\\s*(.+)").find(raw)
        val ym = Regex("YT_URL:\\s*(https?://\\S+)").find(raw)
        val song = sm?.groupValues?.get(1)?.trim().orEmpty()
        val ytUrl = ym?.groupValues?.get(1)?.trim().orEmpty()
        val clean = raw.replace(Regex("SONG:.*"), "").replace(Regex("YT_URL:.*"), "").trim()
        return Triple(clean.ifBlank { song }, song, ytUrl)
    }

    suspend fun lookupSongWithShazam(query: String): Triple<String, String, String> {
        val key = prefs.getPrimaryApiKey()
        if (key.isBlank()) return Triple("מתנגן עכשיו: $query", query, "")
        val prompt = "השיר שמתנגן כרגע הוא: '$query'. מצא בגוגל את השם הרשמי של השיר והזמר ואת הקישור המדויק ביוטיוב (YouTube). החזר בעברית 2 שורות קצרות ובסוף:\nSONG: שם השיר - שם הזמר\nYT_URL: https://www.youtube.com/watch?v=..."
        val contents = org.json.JSONArray().put(
            org.json.JSONObject().put("role", "user")
                .put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", prompt)))
        )
        val searchTool = org.json.JSONArray().put(org.json.JSONObject().put("google_search", org.json.JSONObject()))
        val res = apiClient.generateContent(
            apiKey = key,
            model = prefs.modelName.ifBlank { "gemini-2.5-flash" },
            systemInstruction = "אתה מנוע זיהוי מוזיקה המאתר פרטי שיר וקישור יוטיוב מדויק.",
            contents = contents,
            tools = searchTool,
            disableThinking = true
        )
        val raw = res.getOrNull()?.text?.trim().orEmpty()
        if (raw.isBlank()) return Triple("מתנגן עכשיו: $query", query, "")
        val sm = Regex("SONG:\\s*(.+)").find(raw)
        val ym = Regex("YT_URL:\\s*(https?://\\S+)").find(raw)
        val song = sm?.groupValues?.get(1)?.trim().orEmpty().ifBlank { query }
        val ytUrl = ym?.groupValues?.get(1)?.trim().orEmpty()
        val clean = raw.replace(Regex("SONG:.*"), "").replace(Regex("YT_URL:.*"), "").trim()
        return Triple(clean.ifBlank { song }, song, ytUrl)
    }

    suspend fun fetchGodsEyeWebIntel(query: String): Triple<String, Double?, Double?> {
        val key = prefs.getPrimaryApiKey()
        if (key.isBlank()) return Triple("נדרש מפתח Gemini API בהגדרות כדי לשלוף מודיעין רשת חי.", null, null)
        val prompt = "אתה מערכת 'עין אלוהים' (God's Eye). המשתמש חיפש: '$query'. " +
            "חפש ברשת והחזר מידע מלא ומעודכן בעברית: " +
            "אם זה מקום/מסעדה/עסק: כתובת מדויקת, שעות פתיחה, טלפון, כשרות (אם רלוונטי), חוות דעת/דירוג, ואם יש מצלמת רשת/שידור חי ציבורי מהאזור ציין קישור. " +
            "אם זה שם של אדם/דמות: סכם פרטים ציבוריים רלוונטיים. " +
            "בסוף התשובה הוסף שורה בפורמט: COORDS: lat, lon (רק אם ידועות קואורדינטות מדויקות)."
        val contents = org.json.JSONArray().put(
            org.json.JSONObject().put("role", "user")
                .put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", prompt)))
        )
        val searchTool = org.json.JSONArray().put(org.json.JSONObject().put("google_search", org.json.JSONObject()))
        val res = apiClient.generateContent(
            apiKey = key,
            model = "gemini-2.5-flash",
            systemInstruction = "אתה סוכן מודיעין 'עין אלוהים'. השתמש בחיפוש גוגל להבאת מידע חי, מדויק ועדכני בעברית.",
            contents = contents,
            tools = searchTool,
            disableThinking = true
        )
        val raw = res.getOrNull()?.text?.trim().orEmpty()
        if (raw.isBlank()) return Triple("לא התקבל מידע מהרשת עבור '$query'.", null, null)
        val cm = Regex("COORDS:\\s*([-+]?\\d+\\.\\d+)\\s*,\\s*([-+]?\\d+\\.\\d+)").find(raw)
        val rLat = cm?.groupValues?.get(1)?.toDoubleOrNull()
        val rLon = cm?.groupValues?.get(2)?.toDoubleOrNull()
        val clean = raw.replace(Regex("COORDS:.*"), "").trim()
        return Triple(clean, rLat, rLon)
    }

    suspend fun analyzeImageWithGodsEye(base64Jpeg: String): String {
        val key = prefs.getPrimaryApiKey()
        if (key.isBlank()) return "נדרש מפתח Gemini API בהגדרות כדי לנתח תמונות."
        val parts = org.json.JSONArray()
            .put(org.json.JSONObject().put("text", "אתה מערכת עין אלוהים (God's Eye TARGET LOCK HUD). נתח את התמונה בעברית תמציתית: זהה אובייקטים, טקסטים/שלטים, מספרי רישוי רכב, לוגואים, עסקים או קווי אוטובוס, ותן הערכת מצב קצרה. אם יש שלט חנות/מסעדה/מותג/מקום שניתן לחפש ברשת, הוסף בשורה האחרונה: SEARCH_TERM: <השם>, אחרת SEARCH_TERM: NONE."))
            .put(org.json.JSONObject().put("inlineData", org.json.JSONObject().put("mimeType", "image/jpeg").put("data", base64Jpeg)))
        val contents = org.json.JSONArray().put(org.json.JSONObject().put("role", "user").put("parts", parts))
        val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            apiClient.generateContent(
                apiKey = key,
                model = prefs.modelName.ifBlank { "gemini-2.5-flash" },
                systemInstruction = "ענה בעברית קצרה, מדויקת וטקטית.",
                contents = contents,
                tools = org.json.JSONArray(),
                disableThinking = true
            )
        }
        val raw = res.getOrNull()?.text?.trim()?.takeIf { it.isNotBlank() } ?: return "שגיאה בניתוח התמונה."
        val termMatch = Regex("SEARCH_TERM:\\s*(.+)").find(raw)
        val term = termMatch?.groupValues?.get(1)?.trim().orEmpty()
        val cleanVision = raw.replace(Regex("SEARCH_TERM:.*"), "").trim()
        if (term.isNotBlank() && !term.equals("NONE", ignoreCase = true) && term.length >= 2) {
            val (webIntel, _, _) = fetchGodsEyeWebIntel(term)
            return "$cleanVision\n\n--- מודיעין רשת אוטומטי ($term) ---\n$webIntel"
        }
        return cleanVision
    }

    suspend fun fetchPublicLiveCams(query: String): List<Pair<String, String>> {
        val key = prefs.getPrimaryApiKey()
        if (key.isBlank()) return emptyList()
        val q = query.ifBlank { "תל אביב איילון ירושלים" }
        val prompt = "מצא קישורים אמיתיים וציבוריים למצלמות רשת חיות, מצלמות תנועה, מצלמות חופים או שידורים חיים ביוטיוב עבור: '$q'. " +
            "החזר עד 5 שורות בלבד בפורמט מדויק: CAM: <שם המצלמה בעברית> | <https://...>"
        val contents = org.json.JSONArray().put(
            org.json.JSONObject().put("role", "user")
                .put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", prompt)))
        )
        val searchTool = org.json.JSONArray().put(org.json.JSONObject().put("google_search", org.json.JSONObject()))
        val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            apiClient.generateContent(
                apiKey = key,
                model = "gemini-2.5-flash",
                systemInstruction = "החזר רק קישורי מצלמות ציבוריות אמיתיים שמצאת בחיפוש גוגל בפורמט CAM: title | url.",
                contents = contents,
                tools = searchTool,
                disableThinking = true
            )
        }
        val raw = res.getOrNull()?.text?.trim().orEmpty()
        return raw.lines().mapNotNull { line ->
            val m = Regex("CAM:\\s*(.+?)\\s*\\|\\s*(https?://\\S+)").find(line)
            if (m != null) m.groupValues[1].trim() to m.groupValues[2].trim().trimEnd('.', ',', ')') else null
        }
    }
    private var departureAlertJob: kotlinx.coroutines.Job? = null
    private fun reportAsyncOutcome(success: Boolean, message: String, agentTag: String) {
        if (!success) {
            memoryManager.logAgentEvent(agentTag, "FAILED: $message")
        }
        _messages.value = _messages.value + ChatMessage(
            role = if (success) MessageRole.ASSISTANT else MessageRole.TOOL_LOG,
            toolName = if (success) null else agentTag,
            text = message,
            isError = !success
        )
        voiceManager.speak(message, instantLocal = true)
    }

    private suspend fun aiVisionRecoverStep(goal: String, acc: com.aiassistant.device.service.AssistantAccessibilityService): Boolean {
        val tree = acc.dumpScreenTree().toString().take(3000)
        val b64 = try { acc.captureScreenVisualBase64() } catch (_: Throwable) { null }
        val parts = org.json.JSONArray()
        if (!b64.isNullOrBlank()) {
            parts.put(org.json.JSONObject().put("inlineData", org.json.JSONObject().put("mimeType", "image/jpeg").put("data", b64)))
        }
        parts.put(org.json.JSONObject().put("text",
            "Look at the Android screen & UI tree. Goal: '$goal'. Reply with ONLY ONE command: CLICK:<exact button text> OR TAP:<x_percent_0_to_100>,<y_percent_0_to_100> OR BACK OR NONE.\nUI: $tree"
        ))
        val contents = org.json.JSONArray().put(org.json.JSONObject().put("role", "user").put("parts", parts))
        val reply = apiClient.generateContent(prefs.getPrimaryApiKey(), "gemini-2.5-flash-lite", "Return only one action command.", contents, org.json.JSONArray(), true)
            .getOrNull()?.text?.trim().orEmpty()
        if (reply.startsWith("CLICK:", ignoreCase = true)) {
            val txt = reply.substringAfter(":").trim()
            if (txt.isNotBlank() && !acc.clickNodeByText(txt, skipEditable = false).has("error")) {
                memoryManager.logAgentEvent("VisionRecover", "Clicked '$txt' for $goal")
                return true
            }
        } else if (reply.startsWith("TAP:", ignoreCase = true)) {
            val coords = reply.substringAfter(":").trim().split(",")
            val xp = coords.getOrNull(0)?.trim()?.toFloatOrNull()
            val yp = coords.getOrNull(1)?.trim()?.toFloatOrNull()
            if (xp != null && yp != null) {
                val wb = acc.getWindowBounds()
                acc.tapAt(wb.left + wb.width() * (xp / 100f), wb.top + wb.height() * (yp / 100f))
                memoryManager.logAgentEvent("VisionRecover", "Tapped ($xp%, $yp%) for $goal")
                return true
            }
        } else if (reply.equals("BACK", ignoreCase = true)) {
            acc.performGlobal("back")
            return true
        }
        return false
    }

    private suspend fun rewriteIndirectHebrewMessage(rawBody: String, targetName: String, isAsk: Boolean): String {
        val trimmed = rawBody.trim()
        val hasThirdPerson = Regex("(^|\\s)(הוא|היא|הם|הן|שלו|שלה|איתו|איתה|אליו|אליה|לו|לה|שית|שיק|שיב|שאני)(?=\\s|[?.!,]|$)").containsMatchIn(trimmed) ||
            trimmed.startsWith("שאני ") || (trimmed.startsWith("ש") && isAsk)
        if (!hasThirdPerson && !isAsk) return trimmed

        // Try fast Gemini comprehension rewrite first (1.8s cap, runs in parallel with app launch)
        val key = prefs.getPrimaryApiKey()
        if (key.isNotBlank()) {
            try {
                val prompt = "המר את הטקסט הבא להודעה טבעית וקצרה בגוף שני (פנייה ישירה אל $targetName). לדוגמאות: 'איפה הוא שבת' -> 'איפה אתה שבת?'. 'בן כמה הוא' -> 'בן כמה אתה?'. 'שאני בדרך' -> 'אני בדרך'. 'שיתקשר אליי' -> 'תוכל להתקשר אליי?'. החזר אך ורק את נוסח ההודעה הסופי בלי מירכאות ובלי הסברים.\nטקסט: $trimmed"
                val contents = org.json.JSONArray().put(
                    org.json.JSONObject()
                        .put("role", "user")
                        .put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", prompt)))
                )
                val res = kotlinx.coroutines.withTimeoutOrNull(1800L) {
                    apiClient.generateContent(
                        apiKey = key,
                        model = "gemini-2.5-flash",
                        systemInstruction = "אתה מנסח הודעות קצרות וטבעיות בעברית מגוף שלישי לגוף שני.",
                        contents = contents,
                        tools = org.json.JSONArray(),
                        disableThinking = true
                    )
                }
                val rewritten = res?.getOrNull()?.text?.trim()?.trim('"', '״').orEmpty()
                if (rewritten.isNotBlank() && rewritten.length <= trimmed.length * 3 + 25) {
                    return rewritten
                }
            } catch (_: Throwable) {}
        }

        // Comprehensive deterministic Hebrew 3rd-person -> 2nd-person fallback
        var s = trimmed
        if (s.startsWith("שאני ")) s = s.removePrefix("ש")
        if (s.startsWith("שאתה ")) s = s.removePrefix("ש")
        if (s.startsWith("אם הוא ")) s = "אתה " + s.removePrefix("אם הוא ")
        if (s.startsWith("אם היא ")) s = "את " + s.removePrefix("אם היא ")
        s = s
            .replace(Regex("(^|\\s)שהוא(?=\\s|[?.!,]|$)"), "$1שאתה")
            .replace(Regex("(^|\\s)שהיא(?=\\s|[?.!,]|$)"), "$1שאת")
            .replace(Regex("(^|\\s)הוא(?=\\s|[?.!,]|$)"), "$1אתה")
            .replace(Regex("(^|\\s)היא(?=\\s|[?.!,]|$)"), "$1את")
            .replace(Regex("(^|\\s)שלו(?=\\s|[?.!,]|$)"), "$1שלך")
            .replace(Regex("(^|\\s)שלה(?=\\s|[?.!,]|$)"), "$1שלך")
            .replace(Regex("(^|\\s)איתו(?=\\s|[?.!,]|$)"), "$1איתך")
            .replace(Regex("(^|\\s)איתה(?=\\s|[?.!,]|$)"), "$1איתך")
            .replace(Regex("(^|\\s)אליו(?=\\s|[?.!,]|$)"), "$1אליך")
            .replace(Regex("(^|\\s)אליה(?=\\s|[?.!,]|$)"), "$1אלייך")
            .replace(Regex("(^|\\s)לו(?=\\s|[?.!,]|$)"), "$1לך")
            .replace(Regex("(^|\\s)לה(?=\\s|[?.!,]|$)"), "$1לך")
        if (isAsk && !s.endsWith("?")) s = "$s?"
        return s.trim()
    }

    suspend fun selfHealClick(goal: String, pkg: String): Boolean {
        val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance ?: return false
        val cacheKey = "ui_heal_${pkg}_${goal.hashCode()}"
        val cachedBtn = memoryManager.getFact(cacheKey)
        if (!cachedBtn.isNullOrBlank() && !acc.clickNodeByText(cachedBtn, skipEditable = true).has("error")) {
            return true
        }
        val tree = acc.dumpScreenTree().toString().take(3500)
        val prompt = "Given this Android UI tree, what is the EXACT text or contentDescription of the single clickable button to tap next to achieve '$goal'? Reply with ONLY the exact button text, nothing else.\nUI: $tree"
        val contents = org.json.JSONArray().put(org.json.JSONObject().put("role", "user").put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", prompt))))
        val btnText = apiClient.generateContent(prefs.apiKey, "gemini-2.5-flash-lite", "Return only exact button text.", contents, org.json.JSONArray(), true)
            .getOrNull()?.text?.trim()?.replace("\"", "")?.take(40).orEmpty()
        if (btnText.isNotBlank() && !acc.clickNodeByText(btnText, skipEditable = true).has("error")) {
            memoryManager.saveFact(cacheKey, btnText)
            memoryManager.logAgentEvent("SelfHealUI", "Learned '$btnText' for $pkg ($goal)")
            return true
        }
        return false
    }

    fun scheduleDepartureReminder(destName: String, departTimeMillis: Long) {
        val waitMs = departTimeMillis - System.currentTimeMillis()
        if (waitMs !in 10_000L..43_200_000L) return
        departureAlertJob?.cancel()
        departureAlertJob = viewModelScope.launch {
            kotlinx.coroutines.delay(waitMs)
            val msg = "התראת יציאה, אדוני: הגיע הזמן לצאת לכיוון $destName כדי להגיע בזמן."
            _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = msg)
            voiceManager.speak(msg)
        }
    }

    fun triggerMorningBriefing() {
        sendMessage("תן לי תדרוך מצב כללי, קצר וממוקד בסגנון ג'ארוויס לפי השעה הנוכחית: מה השעה, מזג האוויר העדכני במיקום שלי, מצב הסוללה והמערכת, התראות אחרונות, מיילים או הודעות חשובות ופגישות קרובות להמשך היום.")
    }

    private val fastHttpClient: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectionPool(okhttp3.ConnectionPool(5, 30, java.util.concurrent.TimeUnit.SECONDS))
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private suspend fun runExternalGoogleSearch(query: String) {
        val launchRes = toolRegistry.executeTool("launch_app", org.json.JSONObject().put("app_name_or_package", "Google"))
        if (launchRes.json.has("error")) {
            toolRegistry.executeTool("launch_app", org.json.JSONObject().put("app_name_or_package", "Chrome"))
        }
        val acc = com.aiassistant.device.service.AssistantAccessibilityService.instance ?: return
        for (i in 0 until 24) {
            val pkg = acc.getActivePackage()
            if (pkg.contains("googlequicksearchbox", ignoreCase = true) || pkg.contains("chrome", ignoreCase = true)) break
            kotlinx.coroutines.delay(60)
        }
        kotlinx.coroutines.delay(80)
        var editableReady = acc.hasEditableField()
        if (!editableReady) {
            val labels = listOf("חיפוש", "חפש", "Search", "חפש או הקלד כתובת אתר", "Search or type URL")
            for (lbl in labels) {
                if (!acc.clickNodeByText(lbl, skipEditable = false).has("error")) {
                    for (w in 0 until 10) {
                        kotlinx.coroutines.delay(50)
                        if (acc.hasEditableField()) { editableReady = true; break }
                    }
                    if (editableReady) break
                }
            }
        }
        if (!editableReady && acc.clickSearchIconByViewId()) {
            for (w in 0 until 10) {
                kotlinx.coroutines.delay(50)
                if (acc.hasEditableField()) { editableReady = true; break }
            }
        }
        if (!editableReady) {
            val wb = acc.getWindowBounds()
            acc.tapAt(wb.left + wb.width() * 0.50f, wb.top + wb.height() * 0.12f)
            for (w in 0 until 10) {
                kotlinx.coroutines.delay(50)
                if (acc.hasEditableField()) { editableReady = true; break }
            }
        }
        if (editableReady) {
            acc.typeIntoFocusedOrEditable(query, submitSearch = true)
            kotlinx.coroutines.delay(60)
            if (acc.clickNodeByText("חפש").has("error")) {
                acc.clickNodeByText("Search")
            }
        }
    }

    fun clearChat() {
        agentEngine.clearHistory()
        _messages.value = emptyList()
    }

    override fun onCleared() {
        super.onCleared()
        monitorJob?.cancel()
        voiceManager.release()
    }
}
