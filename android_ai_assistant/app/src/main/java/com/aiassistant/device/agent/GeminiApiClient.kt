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
    private val keyCursor = java.util.concurrent.atomic.AtomicInteger(0)
    private val client = OkHttpClient.Builder()
        .connectionPool(okhttp3.ConnectionPool(5, 5, TimeUnit.MINUTES))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    fun preWarm() {
        try {
            val req = Request.Builder().url("https://generativelanguage.googleapis.com/").head().build()
            client.newCall(req).execute().close()
        } catch (_: Throwable) {}
    }

    suspend fun generateContent(
        apiKey: String,
        model: String,
        systemInstruction: String,
        contents: JSONArray,
        tools: JSONArray,
        disableThinking: Boolean = false
    ): Result<GeminiResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val keyPool = apiKey.split(",", "\n", ";").map { it.trim() }.filter { it.isNotBlank() }.ifEmpty { listOf(apiKey.trim()) }
            val startIdx = kotlin.math.abs(keyCursor.getAndIncrement()) % keyPool.size
            fun urlForKey(k: String) =
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$k"

            fun buildBody(withNoThinking: Boolean): JSONObject = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
                })
                put("contents", contents)
                if (tools.length() > 0) {
                    put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools)))
                }
                if (withNoThinking) {
                    put("generationConfig", JSONObject().apply {
                        put("thinkingConfig", JSONObject().apply {
                            put("thinkingBudget", 0)
                        })
                    })
                }
            }

            var reqBody = buildBody(disableThinking)
            var rawBody = ""
            var success = false
            var code = 0

            val freeModels = listOf(model, "gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-4-hydrogen", "gemini-3.6-flash").distinct().filter { it != "gemini-3.8-flash" }
            outer@ for (activeModel in freeModels) {
                val modelUrlBase = "https://generativelanguage.googleapis.com/v1beta/models/$activeModel:generateContent?key="
                for (attempt in 0 until keyPool.size) {
                    val activeKey = keyPool[(startIdx + attempt) % keyPool.size]
                    var request = Request.Builder()
                        .url("$modelUrlBase$activeKey")
                        .post(reqBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .build()

                    client.newCall(request).execute().use { response ->
                        code = response.code
                        rawBody = response.body?.string().orEmpty()
                        success = response.isSuccessful
                    }

                    if (!success && disableThinking && code == 400) {
                        reqBody = buildBody(false)
                        request = Request.Builder()
                            .url("$modelUrlBase$activeKey")
                            .post(reqBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                            .build()
                        client.newCall(request).execute().use { response ->
                            code = response.code
                            rawBody = response.body?.string().orEmpty()
                            success = response.isSuccessful
                        }
                    }

                    if (success) break@outer
                    if (code != 429 && code != 404 && code != 500 && code != 502 && code != 503 && code != 504) break@outer
                }
            }

            if (!success) {
                error("Gemini API error ($code): $rawBody")
            }

            run {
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
