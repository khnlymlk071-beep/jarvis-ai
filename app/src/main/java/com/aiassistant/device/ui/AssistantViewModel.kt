package com.aiassistant.device.ui

import android.app.Application
import android.content.Intent
import android.os.Build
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AssistantViewModel(application: Application) : AndroidViewModel(application) {
    val prefs = PreferencesManager(application)
    val memoryManager = MemoryManager(application)
    private val apiClient = GeminiApiClient()
    private val toolRegistry = ToolRegistry(application, prefs, apiClient, memoryManager)
    private val agentEngine = GeminiAgentEngine(apiClient, toolRegistry, memoryManager, prefs)
    private val voiceManager = VoiceManager(application)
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

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _handsFreeMode = MutableStateFlow(false)
    val handsFreeMode: StateFlow<Boolean> = _handsFreeMode.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingToolConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingToolConfirmation?> = _pendingConfirmation.asStateFlow()

    private var confirmationDeferred: CompletableDeferred<Boolean>? = null
    private var activeJob: Job? = null
    private var listenJob: Job? = null
    private var monitorJob: Job? = null
    private var liveClient: GeminiLiveClient? = null

    init {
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

    fun startVoiceInputOnce() {
        if (_isRunning.value || _isListening.value) return
        viewModelScope.launch {
            captureAndProcessOnce()
        }
    }

    private fun startVoiceCaptureLoop() {
        listenJob?.cancel()
        listenJob = viewModelScope.launch {
            while (_handsFreeMode.value) {
                if (!_isRunning.value) {
                    captureAndProcessOnce()
                }
                delay(250)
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

        if (prefs.apiKey.isBlank()) {
            _messages.value = _messages.value + ChatMessage(
                role = MessageRole.ASSISTANT,
                text = "חסר מפתח Gemini API בהגדרות.",
                isError = true
            )
            return
        }

        if (trimmed.equals(prefs.assistantName, ignoreCase = true)) {
            _messages.value = _messages.value + ChatMessage(role = MessageRole.USER, text = trimmed)
            val ack = voiceManager.randomWakeAck(prefs.assistantName)
            _messages.value = _messages.value + ChatMessage(role = MessageRole.ASSISTANT, text = ack)
            voiceManager.speak(ack)
            return
        }
        _messages.value = _messages.value + ChatMessage(role = MessageRole.USER, text = trimmed)
        _isRunning.value = true

        activeJob = viewModelScope.launch {
            val result = agentEngine.runTurn(
                userMessage = trimmed,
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
                voiceManager.speak(clean) { spokenDone.complete(Unit) }
                spokenDone.await()
            }
        }.onFailure { err ->
            _messages.value = _messages.value + ChatMessage(
                role = MessageRole.ASSISTANT,
                text = "שגיאה: ${err.message}",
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

    fun triggerMorningBriefing() {
        sendMessage("תן לי תדרוך בוקר קצר וממוקד בסגנון ג'ארוויס: מה השעה, מזג האוויר העדכני במיקום שלי, מצב הסוללה, התראות אחרונות ופגישות קרובות.")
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
