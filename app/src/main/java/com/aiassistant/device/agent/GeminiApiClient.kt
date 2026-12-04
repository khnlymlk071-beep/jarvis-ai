package com.aiassistant.device.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class GeminiFunctionCall(
    val name: String,
    val args: JSONObject
)

data class GeminiResponse(
    val rawModelContent: JSONObject,
    val text: String?,
    val functionCalls: List<GeminiFunctionCall>
)

class GeminiApiClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun generateContent(
        apiKey: String,
        model: String,
        systemInstruction: String,
        contents: JSONArray,
        tools: JSONArray
    ): Result<GeminiResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val url =
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"

            val bodyJson = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
                })
                put("contents", contents)
                if (tools.length() > 0) {
                    put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools)))
                }
            }

            val request = Request.Builder()
                .url(url)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    error("Gemini API error (${response.code}): $rawBody")
                }

                val json = JSONObject(rawBody)
                val candidates = json.optJSONArray("candidates")
                    ?: error("No candidates returned: $rawBody")
                if (candidates.length() == 0) {
                    error("Empty candidates returned: $rawBody")
                }

                val content = candidates.getJSONObject(0).getJSONObject("content")
                val parts = content.optJSONArray("parts") ?: JSONArray()

                val textBuilder = StringBuilder()
                val functionCalls = mutableListOf<GeminiFunctionCall>()

                for (i in 0 until parts.length()) {
                    val part = parts.getJSONObject(i)
                    if (part.has("text")) {
                        if (textBuilder.isNotEmpty()) textBuilder.append("\n")
                        textBuilder.append(part.getString("text"))
                    }
                    if (part.has("functionCall")) {
                        val fc = part.getJSONObject("functionCall")
                        functionCalls.add(
                            GeminiFunctionCall(
                                name = fc.getString("name"),
                                args = fc.optJSONObject("args") ?: JSONObject()
                            )
                        )
                    }
                }

                GeminiResponse(
                    rawModelContent = content,
                    text = textBuilder.toString().takeIf { it.isNotBlank() },
                    functionCalls = functionCalls
                )
            }
        }
    }
}
