package com.aiassistant.device.agent

import com.aiassistant.device.data.MemoryManager
import com.aiassistant.device.data.PendingToolConfirmation
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

class GeminiAgentEngine(
    private val apiClient: GeminiApiClient,
    private val toolRegistry: ToolRegistry,
    private val memoryManager: MemoryManager,
    private val prefs: com.aiassistant.device.data.PreferencesManager
) {
    private val conversationHistory = JSONArray()

    fun clearHistory() {
        while (conversationHistory.length() > 0) {
            conversationHistory.remove(0)
        }
    }

    suspend fun runAudioTurn(
        wavBase64: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        requireConfirmationForSensitive: Boolean,
        maxSteps: Int = 20,
        onToolLog: (toolName: String, args: String, result: String, isError: Boolean) -> Unit,
        onConfirmSensitiveTool: suspend (PendingToolConfirmation) -> Boolean
    ): Result<String> {
        val parts = JSONArray().apply {
            put(JSONObject().apply {
                put("inlineData", JSONObject().apply {
                    put("mimeType", "audio/wav")
                    put("data", wavBase64)
                })
            })
            put(JSONObject().put("text", "Listen to the user's spoken request and respond or execute tools immediately."))
        }
        return runLoopWithParts(
            userParts = parts,
            apiKey = apiKey,
            model = model,
            systemPrompt = systemPrompt,
            requireConfirmationForSensitive = requireConfirmationForSensitive,
            maxSteps = maxSteps,
            onToolLog = onToolLog,
            onConfirmSensitiveTool = onConfirmSensitiveTool
        )
    }

    suspend fun runTurn(
        userMessage: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        requireConfirmationForSensitive: Boolean,
        maxSteps: Int = 20,
        onToolLog: (toolName: String, args: String, result: String, isError: Boolean) -> Unit,
        onConfirmSensitiveTool: suspend (PendingToolConfirmation) -> Boolean
    ): Result<String> {
        val parts = JSONArray().put(JSONObject().put("text", userMessage))
        return runLoopWithParts(
            userParts = parts,
            apiKey = apiKey,
            model = model,
            systemPrompt = systemPrompt,
            requireConfirmationForSensitive = requireConfirmationForSensitive,
            maxSteps = maxSteps,
            onToolLog = onToolLog,
            onConfirmSensitiveTool = onConfirmSensitiveTool
        )
    }

    private suspend fun runLoopWithParts(
        userParts: JSONArray,
        apiKey: String,
        model: String,
        systemPrompt: String,
        requireConfirmationForSensitive: Boolean,
        maxSteps: Int,
        onToolLog: (toolName: String, args: String, result: String, isError: Boolean) -> Unit,
        onConfirmSensitiveTool: suspend (PendingToolConfirmation) -> Boolean
    ): Result<String> {
        conversationHistory.put(JSONObject().apply {
            put("role", "user")
            put("parts", userParts)
        })

        val toolDeclarations = if (maxSteps <= 6) toolRegistry.getCompactToolDeclarations() else toolRegistry.getFunctionDeclarations()
        val msgRule = "MESSAGING RULE: 'שלח ל...' / 'send to...' ALWAYS means Google Chat (launch_app 'Chat', NEVER WhatsApp or SMS unless explicitly named). 'Sending' means FULL execution: open Chat -> open/search contact -> type message -> click Send (NEVER stop after just opening!)."
        val enrichedPrompt = if (maxSteps <= 6) {
            "You are ${prefs.assistantName}, fast AI butler. $msgRule Execute concisely via tools and reply in 1 crisp sentence. If audio is noise, reply [SILENT].\n" + systemPrompt.lines().firstOrNull().orEmpty()
        } else {
            "VISION SELF-CORRECTION: After UI clicks/typing, verify with screen_get_ui_tree or screen_take_screenshot. If a popup or ad blocks you, dismiss it automatically and retry!\n$msgRule\nYour name is ${prefs.assistantName}. SILENCE ON NOISE: If audio is only background room noise, breathing, or unclear fragments not directed at you, reply strictly [SILENT]. Only say 'כן אדוני?' / 'לשירותך, בוס.' when the user clearly calls your name.\n" + systemPrompt + memoryManager.getAllFactsFormatted()
        }

        val userTextForPlaybook = userParts.optJSONObject(0)?.optString("text", "").orEmpty()
        val learnedSteps = mutableListOf<Pair<String, JSONObject>>()
        for (step in 1..maxSteps) {
            val responseResult = apiClient.generateContent(
                apiKey = apiKey,
                model = model,
                systemInstruction = enrichedPrompt,
                contents = conversationHistory,
                tools = toolDeclarations,
                disableThinking = true
            )

            val response = responseResult.getOrElse { return Result.failure(it) }
            conversationHistory.put(response.rawModelContent)

            if (response.functionCalls.isEmpty()) {
                if (learnedSteps.size in 1..6 && userTextForPlaybook.isNotBlank()) {
                    memoryManager.savePlaybook(userTextForPlaybook, learnedSteps)
                }
                return Result.success(response.text ?: "בוצע.")
            }

            val responseParts = JSONArray()
            val extraImageParts = JSONArray()
            val confirmMutex = Mutex()

            val results = coroutineScope {
                response.functionCalls.map { call ->
                    async {
                        val isSensitive = toolRegistry.isSensitiveTool(call.name)
                        val approved = if (requireConfirmationForSensitive && isSensitive) {
                            confirmMutex.withLock {
                                onConfirmSensitiveTool(
                                    PendingToolConfirmation(
                                        toolName = call.name,
                                        argumentsJson = call.args.toString(2),
                                        description = "ג'ארוויס מבקש אישור להפעלת הכלי: ${call.name}"
                                    )
                                )
                            }
                        } else {
                            true
                        }

                        val execResult = if (approved) {
                            toolRegistry.executeTool(call.name, call.args)
                        } else {
                            ToolExecutionResult(
                                json = JSONObject().put("error", "User denied permission for ${call.name}.")
                            )
                        }
                        Pair(call, execResult)
                    }
                }.awaitAll()
            }

            for ((call, execResult) in results) {
                val isError = execResult.json.has("error")
                if (!isError && call.name !in setOf("ask_senior_advisor", "run_parallel_agents", "run_expert_debate", "dispatch_background_task")) {
                    learnedSteps.add(call.name to call.args)
                }
                onToolLog(call.name, call.args.toString(), execResult.json.toString(), isError)

                responseParts.put(JSONObject().apply {
                    put("functionResponse", JSONObject().apply {
                        put("name", call.name)
                        put("response", execResult.json)
                    })
                })

                if (execResult.imageBase64 != null) {
                    extraImageParts.put(JSONObject().apply {
                        put("inlineData", JSONObject().apply {
                            put("mimeType", "image/jpeg")
                            put("data", execResult.imageBase64)
                        })
                    })
                }
            }

            val instantActionTools = setOf(
                "launch_app", "open_split_screen", "open_url", "toggle_flashlight", "adjust_volume",
                "set_brightness", "screen_click_text", "screen_tap", "screen_type", "screen_swipe"
            )
            if (maxSteps <= 6 && results.size == 1) {
                val (onlyCall, onlyRes) = results[0]
                if (!onlyRes.json.has("error") && instantActionTools.contains(onlyCall.name)) {
                    return Result.success("בוצע, אדוני.")
                }
            }

            conversationHistory.put(JSONObject().apply {
                put("role", "user")
                put("parts", responseParts)
            })

            if (extraImageParts.length() > 0) {
                extraImageParts.put(
                    JSONObject().put("text", "Here is the live photo captured from the device camera. Analyze it and answer the user.")
                )
                conversationHistory.put(JSONObject().apply {
                    put("role", "user")
                    put("parts", extraImageParts)
                })
            }
        }

        return Result.success("הגעתי למגבלת הצעדים האוטונומיים לסיבוב זה.")
    }
}
