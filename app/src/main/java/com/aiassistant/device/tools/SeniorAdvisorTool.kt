package com.aiassistant.device.tools

import com.aiassistant.device.agent.GeminiApiClient
import com.aiassistant.device.data.PreferencesManager
import org.json.JSONArray
import org.json.JSONObject

class SeniorAdvisorTool(
    private val apiClient: GeminiApiClient,
    private val prefs: PreferencesManager
) {
    suspend fun consult(question: String, contextInfo: String): JSONObject {
        if (prefs.apiKey.isBlank()) {
            return JSONObject().put("error", "API key is missing.")
        }
        val contents = JSONArray().put(
            JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(
                    JSONObject().put("text", "Context: $contextInfo\n\nQuestion: $question")
                ))
            }
        )
        val result = apiClient.generateContent(
            apiKey = prefs.apiKey,
            model = prefs.seniorAdvisorModel,
            systemInstruction = "You are a senior AI reasoning advisor consulted by J.A.R.V.I.S. Provide a sharp, accurate, actionable answer.",
            contents = contents,
            tools = JSONArray()
        )
        return result.fold(
            onSuccess = { resp -> JSONObject().put("advisorModel", prefs.seniorAdvisorModel).put("advice", resp.text ?: "") },
            onFailure = { err -> JSONObject().put("error", err.message ?: "Advisor consultation failed") }
        )
    }
}
