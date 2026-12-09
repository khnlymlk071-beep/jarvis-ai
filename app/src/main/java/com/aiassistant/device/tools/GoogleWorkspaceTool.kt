package com.aiassistant.device.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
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

class GoogleWorkspaceTool(
    private val context: Context,
    private val prefs: PreferencesManager
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private fun requireToken(): String? = prefs.googleOAuthToken.takeIf { it.isNotBlank() }

    suspend fun searchGmail(query: String, maxResults: Int): JSONObject = withContext(Dispatchers.IO) {
        val token = requireToken()
            ?: return@withContext JSONObject().put("error", "Missing Google OAuth Token in Settings.")
        try {
            val url = "https://gmail.googleapis.com/gmail/v1/users/me/messages?q=${Uri.encode(query)}&maxResults=${maxResults.coerceIn(1, 15)}"
            val req = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            val listJson = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext JSONObject().put("error", "Gmail error (${resp.code}): ${resp.body?.string()}")
                JSONObject(resp.body?.string().orEmpty())
            }
            val msgs = listJson.optJSONArray("messages") ?: return@withContext JSONObject().put("messages", JSONArray())
            val out = JSONArray()
            for (i in 0 until msgs.length().coerceAtMost(8)) {
                val id = msgs.getJSONObject(i).getString("id")
                val msgUrl = "https://gmail.googleapis.com/gmail/v1/users/me/messages/$id?format=metadata&metadataHeaders=From&metadataHeaders=Subject&metadataHeaders=Date"
                val msgReq = Request.Builder().url(msgUrl).header("Authorization", "Bearer $token").build()
                client.newCall(msgReq).execute().use { r ->
                    if (r.isSuccessful) {
                        val m = JSONObject(r.body?.string().orEmpty())
                        out.put(JSONObject().apply {
                            put("id", id)
                            put("snippet", m.optString("snippet"))
                            put("headers", m.optJSONObject("payload")?.optJSONArray("headers"))
                        })
                    }
                }
            }
            JSONObject().put("messages", out)
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Gmail search failed")
        }
    }

    suspend fun readFullEmail(messageId: String): JSONObject = withContext(Dispatchers.IO) {
        val token = requireToken()
            ?: return@withContext JSONObject().put("error", "Missing Google OAuth Token in Settings.")
        try {
            val url = "https://gmail.googleapis.com/gmail/v1/users/me/messages/$messageId?format=full"
            val req = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext JSONObject().put("error", "Gmail read error (${resp.code})")
                JSONObject(resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Gmail read failed")
        }
    }

    suspend fun sendGmail(to: String, subject: String, body: String): JSONObject = withContext(Dispatchers.IO) {
        val token = requireToken()
            ?: return@withContext JSONObject().put("error", "Missing Google OAuth Token in Settings.")
        try {
            val rawEmail = "To: $to\r\nSubject: $subject\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n$body"
            val encoded = Base64.encodeToString(rawEmail.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP)
            val payload = JSONObject().put("raw", encoded).toString()
            val req = Request.Builder()
                .url("https://gmail.googleapis.com/gmail/v1/users/me/messages/send")
                .header("Authorization", "Bearer $token")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext JSONObject().put("error", "Gmail send failed (${resp.code})")
                JSONObject().put("status", "email_sent").put("to", to)
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Gmail send failed")
        }
    }

    suspend fun searchDriveFiles(query: String): JSONObject = withContext(Dispatchers.IO) {
        val token = requireToken()
            ?: return@withContext JSONObject().put("error", "Missing Google OAuth Token in Settings.")
        try {
            val q = if (query.isBlank()) "trashed = false" else "name contains '${query.replace("'", "")}' and trashed = false"
            val url = "https://www.googleapis.com/drive/v3/files?q=${Uri.encode(q)}&pageSize=15&fields=files(id,name,mimeType,webViewLink)"
            val req = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext JSONObject().put("error", "Drive error (${resp.code})")
                JSONObject(resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Drive search failed")
        }
    }

    suspend fun listCloudCalendarEvents(maxResults: Int = 8): JSONObject = withContext(Dispatchers.IO) {
        val token = requireToken()
            ?: return@withContext JSONObject().put("error", "Missing Google OAuth Token in Settings.")
        try {
            val nowIso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }.format(java.util.Date())
            val url = "https://www.googleapis.com/calendar/v3/calendars/primary/events?timeMin=${Uri.encode(nowIso)}&singleEvents=true&orderBy=startTime&maxResults=${maxResults.coerceIn(1, 15)}"
            val req = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext JSONObject().put("error", "Calendar error (${resp.code})")
                val items = JSONObject(resp.body?.string().orEmpty()).optJSONArray("items") ?: JSONArray()
                val out = JSONArray()
                for (i in 0 until items.length()) {
                    val ev = items.getJSONObject(i)
                    val startObj = ev.optJSONObject("start")
                    val whenStr = startObj?.optString("dateTime").orEmpty().ifBlank { startObj?.optString("date").orEmpty() }
                    out.put(JSONObject().put("summary", ev.optString("summary", "(ללא כותרת)")).put("start", whenStr))
                }
                JSONObject().put("events", out)
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Calendar fetch failed")
        }
    }

    suspend fun searchGoogleContacts(query: String): JSONObject = withContext(Dispatchers.IO) {
        val token = requireToken()
            ?: return@withContext JSONObject().put("error", "Missing Google OAuth Token in Settings.")
        try {
            val url = "https://people.googleapis.com/v1/people:searchContacts?query=${Uri.encode(query)}&readMask=names,emailAddresses,phoneNumbers"
            val req = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext JSONObject().put("error", "People API error (${resp.code})")
                JSONObject(resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Google Contacts search failed")
        }
    }

    suspend fun listGoogleTasks(): JSONObject = withContext(Dispatchers.IO) {
        val token = requireToken()
            ?: return@withContext JSONObject().put("error", "Missing Google OAuth Token in Settings.")
        try {
            val req = Request.Builder()
                .url("https://tasks.googleapis.com/tasks/v1/lists/@default/tasks?showCompleted=false")
                .header("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext JSONObject().put("error", "Tasks error (${resp.code})")
                JSONObject(resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Tasks list failed")
        }
    }

    suspend fun createGoogleTask(title: String, notes: String): JSONObject = withContext(Dispatchers.IO) {
        val token = requireToken()
            ?: return@withContext JSONObject().put("error", "Missing Google OAuth Token in Settings.")
        try {
            val payload = JSONObject().put("title", title).put("notes", notes).toString()
            val req = Request.Builder()
                .url("https://tasks.googleapis.com/tasks/v1/lists/@default/tasks")
                .header("Authorization", "Bearer $token")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext JSONObject().put("error", "Task create error (${resp.code})")
                JSONObject().put("status", "task_created").put("title", title)
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Task create failed")
        }
    }

    fun playYouTube(query: String): JSONObject {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return JSONObject().put("status", "opened_youtube").put("query", query)
    }

    fun navigateMaps(destination: String): JSONObject {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(destination)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return JSONObject().put("status", "navigation_started").put("destination", destination)
    }
}
