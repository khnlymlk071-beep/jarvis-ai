package com.aiassistant.device.tools

import com.aiassistant.device.data.PreferencesManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class WebKnowledgeTool(private val prefs: PreferencesManager) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun searchWebWithGrounding(query: String): JSONObject = withContext(Dispatchers.IO) {
        if (prefs.apiKey.isBlank()) {
            return@withContext JSONObject().put("error", "API key missing.")
        }
        try {
            val url =
                "https://generativelanguage.googleapis.com/v1beta/models/${prefs.modelName}:generateContent?key=${prefs.apiKey}"

            val bodyJson = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", query)))
                }))
                put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            }

            val request = Request.Builder()
                .url(url)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext JSONObject().put("error", "Search failed (${response.code}): $raw")
                }
                val json = JSONObject(raw)
                val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
                val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
                val answer = buildString {
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val t = parts.getJSONObject(i).optString("text")
                            if (t.isNotBlank()) appendLine(t)
                        }
                    }
                }.trim()

                val sources = JSONArray()
                val chunks = candidate?.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
                if (chunks != null) {
                    for (i in 0 until chunks.length().coerceAtMost(6)) {
                        val web = chunks.getJSONObject(i).optJSONObject("web")
                        if (web != null) {
                            sources.put(JSONObject().apply {
                                put("title", web.optString("title"))
                                put("url", web.optString("uri"))
                            })
                        }
                    }
                }

                JSONObject().apply {
                    put("query", query)
                    put("answer", answer)
                    put("sources", sources)
                }
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Web search failed")
        }
    }

    suspend fun fetchWebpageText(url: String): JSONObject = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext JSONObject().put("error", "HTTP ${response.code} fetching $url")
                }
                val html = response.body?.string().orEmpty()
                val cleanText = html
                    .replace(Regex("<script[^>]*>[\\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("<style[^>]*>[\\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\\s+"), " ")
                    .trim()
                    .take(8000)

                JSONObject().put("url", url).put("content", cleanText)
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Fetch failed")
        }
    }
}
