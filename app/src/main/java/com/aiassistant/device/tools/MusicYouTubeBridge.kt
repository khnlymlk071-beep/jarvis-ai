package com.aiassistant.device.tools

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.aiassistant.device.data.MemoryManager
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class MusicYouTubeBridge(private val context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_music_youtube", Context.MODE_PRIVATE)
    private val memory = MemoryManager(context)
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    fun syncAndCheck(forceCheck: Boolean = false): List<String> {
        val newlyAddedArtists = scanLocalArtists()
        val allArtists = getSavedArtists()
        if (allArtists.isEmpty()) return emptyList()

        val lastCheck = prefs.getLong("last_yt_check_ms", 0L)
        val now = System.currentTimeMillis()
        if (!forceCheck && newlyAddedArtists.isEmpty() && (now - lastCheck) < 4 * 3600_000L) {
            return emptyList()
        }
        prefs.edit().putLong("last_yt_check_ms", now).apply()

        val targets = if (newlyAddedArtists.isNotEmpty() && !forceCheck) newlyAddedArtists else allArtists.take(15)
        val releases = mutableListOf<String>()
        for (artist in targets) {
            val found = checkLatestForArtist(artist)
            if (found != null) releases.add(found)
        }
        return releases
    }

    fun scanLocalArtists(): List<String> {
        val discovered = linkedSetOf<String>()
        try {
            val tracks = InternalMusicPlayer.getAllTracks(context)
            for (t in tracks) {
                val a = t.artist.trim()
                if (a.length in 2..45 && !a.equals("<unknown>", true) && !a.equals("unknown", true)) {
                    discovered.add(a)
                } else {
                    val title = t.title.trim()
                    for (sep in listOf(" - ", " – ", " | ")) {
                        if (title.contains(sep)) {
                            val cand = title.substringBefore(sep).trim()
                            if (cand.length in 2..40) discovered.add(cand)
                            break
                        }
                    }
                }
            }
        } catch (_: Throwable) {}

        val existing = getSavedArtists().toMutableSet()
        val newlyAdded = discovered.filter { it !in existing }
        if (discovered.isNotEmpty()) {
            val merged = (existing + discovered).toList()
            prefs.edit().putString("artists_csv", merged.joinToString("||")).apply()
            memory.saveFact("music_artists_watchlist", "זמרים מנגן המוזיקה למעקב ביוטיוב: ${merged.take(40).joinToString(", ")}")
        }
        return newlyAdded
    }

    fun getSavedArtists(): List<String> {
        val raw = prefs.getString("artists_csv", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split("||").map { it.trim() }.filter { it.isNotBlank() }.distinct()
    }

    fun checkArtistOrAllVoice(artistQuery: String = ""): String {
        scanLocalArtists()
        val targets = if (artistQuery.isNotBlank()) {
            listOf(artistQuery.trim())
        } else {
            getSavedArtists().take(12)
        }
        if (targets.isEmpty()) {
            return "עדיין לא מצאתי זמרים שמורים במכשיר, אדוני. אפשר לשאול ישירות על זמר מסוים."
        }
        val hits = mutableListOf<String>()
        for (artist in targets) {
            val found = checkLatestForArtist(artist, notifyEvenFirstTime = true)
            if (found != null) hits.add(found)
        }
        return if (hits.isNotEmpty()) {
            hits.take(4).joinToString(". ")
        } else if (artistQuery.isNotBlank()) {
            "לא מצאתי שיר חדש של $artistQuery מהחודש האחרון, אדוני."
        } else {
            "בדקתי את ${targets.size} הזמרים שלך ולא נמצאו שירים חדשים מהחודש האחרון, אדוני."
        }
    }

    private fun checkLatestForArtist(artist: String, notifyEvenFirstTime: Boolean = false): String? {
        // 1. Primary: iTunes Search API (structured JSON with exact releaseDate)
        try {
            val q = URLEncoder.encode(artist, "UTF-8")
            val apiUrl = "https://itunes.apple.com/search?term=$q&entity=song&limit=10&country=IL"
            val body = client.newCall(Request.Builder().url(apiUrl).header("User-Agent", "JarvisAI/1.0").build()).execute().use { r ->
                if (r.isSuccessful) r.body?.string().orEmpty() else ""
            }
            if (body.trim().startsWith("{")) {
                val results = org.json.JSONObject(body).optJSONArray("results")
                if (results != null && results.length() > 0) {
                    val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
                        timeZone = java.util.TimeZone.getTimeZone("UTC")
                    }
                    val cutoff = System.currentTimeMillis() - 30L * 24 * 3600_000L
                    var newestTitle = ""
                    var newestDateMs = 0L
                    var newestArtist = artist
                    for (i in 0 until results.length()) {
                        val item = results.optJSONObject(i) ?: continue
                        val aName = item.optString("artistName", "").trim()
                        val tName = item.optString("trackName", "").trim()
                        val relStr = item.optString("releaseDate", "").trim()
                        if (tName.isBlank() || relStr.isBlank()) continue
                        if (!aName.contains(artist, ignoreCase = true) && !artist.contains(aName, ignoreCase = true)) continue
                        val dMs = try { sdf.parse(relStr)?.time ?: 0L } catch (_: Throwable) { 0L }
                        if (dMs > newestDateMs) {
                            newestDateMs = dMs
                            newestTitle = tName
                            newestArtist = aName
                        }
                    }
                    if (newestTitle.isNotBlank() && newestDateMs >= cutoff) {
                        val releaseKey = "seen_rel_${artist.lowercase().hashCode()}_${newestTitle.hashCode()}"
                        val alreadyNotified = prefs.getBoolean(releaseKey, false)
                        if (!alreadyNotified || notifyEvenFirstTime) {
                            prefs.edit().putBoolean(releaseKey, true).apply()
                            val msg = "$newestArtist הוציא שיר חדש: $newestTitle"
                            val ytSearchUrl = "https://www.youtube.com/results?search_query=" + URLEncoder.encode("$newestArtist $newestTitle", "UTF-8")
                            memory.saveFact("yt_new_song_${System.currentTimeMillis()}", "$msg ($ytSearchUrl)")
                            if (!alreadyNotified) notifyNewSongSearch(newestArtist, newestTitle, ytSearchUrl)
                            return msg
                        }
                    }
                }
            }
        } catch (_: Throwable) {}

        // 2. Secondary: YouTube Desktop HTML recent search
        return try {
            val q = URLEncoder.encode("$artist שיר חדש", "UTF-8")
            val url = "https://www.youtube.com/results?search_query=$q&sp=CAI%253D"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                .header("Accept-Language", "he-IL,he;q=0.9,en;q=0.8")
                .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+667")
                .build()
            val html = client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
            if (html.isBlank()) return null

            val vidMatch = rxVideoId.find(html) ?: return null
            val videoId = vidMatch.groupValues[1]
            val snippetStart = vidMatch.range.first
            val slice = html.substring(snippetStart, kotlin.math.min(html.length, snippetStart + 1500))
            val titleMatch = rxTitleRuns.find(slice)
            val title = titleMatch?.groupValues?.get(1)?.replace("\u0026", "&") ?: "שיר חדש"

            val baselineKey = "seen_artist_" + artist.lowercase().hashCode()
            val lastSeenId = prefs.getString(baselineKey, null)
            if (lastSeenId == null && !notifyEvenFirstTime) {
                prefs.edit().putString(baselineKey, videoId).apply()
                return null
            }
            if (lastSeenId != videoId || notifyEvenFirstTime) {
                prefs.edit().putString(baselineKey, videoId).apply()
                val msg = "$artist הוציא שיר חדש ביוטיוב: $title"
                memory.saveFact("yt_new_song_${System.currentTimeMillis()}", "$msg (https://www.youtube.com/watch?v=$videoId)")
                notifyNewSong(artist, title, videoId)
                return msg
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun notifyNewSongSearch(artist: String, title: String, openUrl: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channelId = "jarvis_music_releases"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(channelId, "עדכוני שירים חדשים ביוטיוב", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse(openUrl))
            val pi = PendingIntent.getActivity(
                context,
                title.hashCode(),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = Notification.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("שיר חדש מ-$artist!")
                .setContentText(title)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(title.hashCode(), notif)
        } catch (_: Throwable) {}
    }

    private fun notifyNewSong(artist: String, title: String, videoId: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channelId = "jarvis_music_releases"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(channelId, "עדכוני שירים חדשים ביוטיוב", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$videoId"))
            val pi = PendingIntent.getActivity(
                context,
                videoId.hashCode(),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = Notification.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("שיר חדש מ-$artist ביוטיוב!")
                .setContentText(title)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(videoId.hashCode(), notif)
        } catch (_: Throwable) {}
    }

    companion object {
        private val rxVideoId: Regex = Regex("\"videoId\":\"([A-Za-z0-9_-]{11})\"")
        private val rxTitleRuns: Regex = Regex("\"title\":\\{\"runs\":\\[\\{\"text\":\"([^\"]+)\"")
    }
}
