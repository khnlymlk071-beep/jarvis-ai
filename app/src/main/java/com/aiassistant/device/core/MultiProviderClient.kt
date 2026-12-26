package com.aiassistant.device.core

import com.aiassistant.device.data.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Smart Multi-Provider Free-Tier AI Client:
 * - Trims API keys cleanly.
 * - Uses current live free-tier models (Groq gpt-oss-120b / gpt-oss-20b, Gemini 2.5 Flash / Lite, OpenRouter :free).
 * - Reports exact HTTP status/reason if every attempt fails so issues are never hidden.
 */
object MultiProviderClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private val OPENROUTER_FREE_MODELS = listOf(
        "meta-llama/llama-3.3-70b-instruct:free",
        "deepseek/deepseek-r1-0528:free",
        "google/gemma-3-27b-it:free",
        "mistralai/mistral-small-3.1-24b-instruct:free"
    )

    private val GROQ_FREE_MODELS = listOf(
        "openai/gpt-oss-120b",
        "openai/gpt-oss-20b"
    )

    private val GEMINI_FREE_MODELS = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash"
    )

    private data class CallResult(val text: String? = null, val error: String? = null)

    suspend fun ask(cfg: AppConfig, userPrompt: String): String = withContext(Dispatchers.IO) {
        val trimmed = userPrompt.trim()
        val low = trimmed.lowercase()
        if (low.startsWith("מועצה:") || low.startsWith("council:")) {
            val q = trimmed.substringAfter(":").trim()
            if (q.isNotBlank()) return@withContext askCouncil(cfg, q)
        }

        val gemKey = cfg.geminiApiKey.trim()
        val groqKey = cfg.groqApiKey.trim()
        val orKey = cfg.openrouterApiKey.trim()
        val oaKey = cfg.openaiApiKey.trim()

        val attempts = mutableListOf<Pair<String, () -> CallResult>>()
        fun addGroq() {
            if (groqKey.isNotBlank()) {
                for (m in GROQ_FREE_MODELS) {
                    attempts.add("Groq/$m" to {
                        callOpenAiCompat("https://api.groq.com/openai/v1/chat/completions", groqKey, m, cfg.systemPrompt, trimmed)
                    })
                }
            }
        }
        fun addGemini() {
            if (gemKey.isNotBlank()) {
                val list = (GEMINI_FREE_MODELS + listOf(cfg.textModel.trim())).filter { it.isNotBlank() && it.contains("gemini") && !it.startsWith("gemini-2.") }.distinct()
                for (m in list) {
                    attempts.add("Gemini/$m" to {
                        callGemini(gemKey, m, cfg.systemPrompt, trimmed)
                    })
                }
            }
        }
        fun addOpenRouter() {
            if (orKey.isNotBlank()) {
                for (m in OPENROUTER_FREE_MODELS) {
                    attempts.add("OpenRouter/${m.substringAfter("/")}" to {
                        callOpenAiCompat("https://openrouter.ai/api/v1/chat/completions", orKey, m, cfg.systemPrompt, trimmed)
                    })
                }
            }
        }
        fun addOpenAi() {
            if (oaKey.isNotBlank()) {
                val m = cfg.textModel.trim().ifBlank { "gpt-4o-mini" }
                attempts.add("OpenAI/$m" to {
                    callOpenAiCompat("https://api.openai.com/v1/chat/completions", oaKey, m, cfg.systemPrompt, trimmed)
                })
            }
        }

        when (cfg.textProvider.uppercase()) {
            "GROQ" -> { addGroq(); addGemini(); addOpenRouter(); addOpenAi() }
            "OPENROUTER" -> { addOpenRouter(); addGroq(); addGemini(); addOpenAi() }
            "OPENAI" -> { addOpenAi(); addGroq(); addGemini(); addOpenRouter() }
            else -> { addGemini(); addGroq(); addOpenRouter(); addOpenAi() }
        }

        if (attempts.isEmpty()) return@withContext "חסר מפתח API בהגדרות (ג׳מיני / Groq / OpenRouter)."

        val errors = mutableListOf<String>()
        for ((label, runner) in attempts) {
            val res = try { runner() } catch (t: Throwable) { CallResult(error = t.message ?: "שגיאת רשת") }
            if (!res.text.isNullOrBlank()) {
                return@withContext res.text
            }
            res.error?.let { errors.add("$label: $it") }
        }
        val detail = errors.take(3).joinToString("\n")
        "הבקשה נכשלה בכל הספקים:\n$detail"
    }

    private suspend fun askCouncil(cfg: AppConfig, question: String): String = coroutineScope {
        val gemKey = cfg.geminiApiKey.trim()
        val groqKey = cfg.groqApiKey.trim()
        val orKey = cfg.openrouterApiKey.trim()

        val jobs = mutableListOf<kotlinx.coroutines.Deferred<Pair<String, String>?>>()
        if (gemKey.isNotBlank()) {
            jobs.add(async(Dispatchers.IO) {
                val ans = try { callGemini(gemKey, "gemini-3.5-flash-lite", cfg.systemPrompt, question).text } catch (_: Throwable) { null }
                if (!ans.isNullOrBlank()) "Gemini" to ans else null
            })
        }
        if (groqKey.isNotBlank()) {
            jobs.add(async(Dispatchers.IO) {
                val ans = try { callOpenAiCompat("https://api.groq.com/openai/v1/chat/completions", groqKey, "openai/gpt-oss-120b", cfg.systemPrompt, question).text } catch (_: Throwable) { null }
                if (!ans.isNullOrBlank()) "Groq (GPT-OSS 120B)" to ans else null
            })
        }
        if (orKey.isNotBlank()) {
            jobs.add(async(Dispatchers.IO) {
                val ans = try { callOpenAiCompat("https://openrouter.ai/api/v1/chat/completions", orKey, "deepseek/deepseek-r1-0528:free", cfg.systemPrompt, question).text } catch (_: Throwable) { null }
                if (!ans.isNullOrBlank()) "DeepSeek R1" to ans else null
            })
        }
        if (jobs.isEmpty()) return@coroutineScope "למצב מועצה צריך לפחות מפתח API אחד (ג׳מיני / Groq / OpenRouter)."
        val results = jobs.awaitAll().filterNotNull()
        if (results.isEmpty()) return@coroutineScope "לא התקבלו תשובות מהמועצה כרגע. בדוק את המפתחות בהגדרות."
        results.joinToString("\n\n") { (name, text) -> "[$name]\n$text" }
    }

    private fun extractErrorSnippet(code: Int, raw: String): String {
        val msg = try {
            JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
        } catch (_: Throwable) { "" }
        val clean = msg.ifBlank { raw.take(120) }.replace("\n", " ").trim()
        return if (clean.isNotBlank()) "HTTP $code — $clean" else "HTTP $code"
    }

    private fun callGemini(apiKey: String, model: String, systemPrompt: String, userPrompt: String): CallResult {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        val bodyObj = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                )
            )
        val req = Request.Builder().url(url).post(bodyObj.toString().toRequestBody(jsonType)).build()
        return client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return@use CallResult(error = extractErrorSnippet(resp.code, raw))
            }
            val parts = JSONObject(raw)
                .optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
            val sb = StringBuilder()
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    sb.append(parts.optJSONObject(i)?.optString("text").orEmpty())
                }
            }
            val txt = sb.toString().trim()
            if (txt.isNotBlank()) CallResult(text = txt) else CallResult(error = "תשובה ריקה")
        }
    }

    private fun callOpenAiCompat(
        endpoint: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String
    ): CallResult {
        val bodyObj = JSONObject()
            .put("model", model)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemPrompt))
                    .put(JSONObject().put("role", "user").put("content", userPrompt))
            )
        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .post(bodyObj.toString().toRequestBody(jsonType))
            .build()
        return client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return@use CallResult(error = extractErrorSnippet(resp.code, raw))
            }
            val txt = JSONObject(raw)
                .optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content").orEmpty()
                .trim()
            if (txt.isNotBlank()) CallResult(text = txt) else CallResult(error = "תשובה ריקה")
        }
    }
}
