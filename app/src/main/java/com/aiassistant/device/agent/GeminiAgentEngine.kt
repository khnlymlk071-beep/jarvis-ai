package com.aiassistant.device.agent

import com.aiassistant.device.data.MemoryManager
import com.aiassistant.device.data.PendingToolConfirmation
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

        val toolDeclarations = toolRegistry.getFunctionDeclarations()
        val enrichedPrompt = "Your name is ${prefs.assistantName}. If the user only calls your name without a request, reply briefly in character (e.g. 'כן אדוני?' / 'לשירותך, בוס.').\n" + systemPrompt + memoryManager.getAllFactsFormatted()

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
                return Result.success(response.text ?: "בוצע.")
            }

            val responseParts = JSONArray()
            val extraImageParts = JSONArray()

            for (call in response.functionCalls) {
                val isSensitive = toolRegistry.isSensitiveTool(call.name)
                val approved = if (requireConfirmationForSensitive && isSensitive) {
                    onConfirmSensitiveTool(
                        PendingToolConfirmation(
                            toolName = call.name,
                            argumentsJson = call.args.toString(2),
                            description = "ג'ארוויס מבקש אישור להפעלת הכלי: ${call.name}"
                        )
                    )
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

                val isError = execResult.json.has("error")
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
