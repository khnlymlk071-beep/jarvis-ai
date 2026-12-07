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
            val projection = arrayOf(
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DISPLAY_NAME
            )
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val nameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    var artist = if (artistCol >= 0) cursor.getString(artistCol).orEmpty().trim() else ""
                    if (artist.isBlank() || artist.equals("<unknown>", true) || artist.equals("unknown", true)) {
                        val fname = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                        if (fname.contains(" - ")) {
                            artist = fname.substringBefore(" - ").trim()
                        }
                    }
                    if (artist.length in 2..45 && !artist.equals("<unknown>", true) && !artist.equals("unknown", true)) {
                        discovered.add(artist)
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

    private fun checkLatestForArtist(artist: String): String? {
        return try {
            val q = URLEncoder.encode("$artist שיר חדש", "UTF-8")
            val url = "https://www.youtube.com/results?search_query=$q&sp=CAI%253D"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                .header("Accept-Language", "he-IL,he;q=0.9,en;q=0.8")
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
            if (lastSeenId == null) {
                prefs.edit().putString(baselineKey, videoId).apply()
                return null
            }
            if (lastSeenId != videoId) {
                prefs.edit().putString(baselineKey, videoId).apply()
                val msg = "$artist הוציא שיר/סרטון חדש ביוטיוב: $title"
                memory.saveFact("yt_new_song_${System.currentTimeMillis()}", "$msg (https://www.youtube.com/watch?v=$videoId)")
                notifyNewSong(artist, title, videoId)
                return msg
            }
            null
        } catch (_: Throwable) {
            null
        }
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
