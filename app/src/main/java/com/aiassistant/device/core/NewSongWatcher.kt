package com.aiassistant.device.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class SongCheckReport(
    val artistCount: Int,
    val newReleases: List<Pair<String, String>>
)

/**
 * Scans local music artist names from MediaStore and checks YouTube for newly released songs.
 * First run records baseline video IDs so you only get alerted on genuinely NEW uploads!
 */
object NewSongWatcher {
    private const val PREFS_NAME = "jarvis_song_watcher"
    private const val CHANNEL_ID = "jarvis_new_song_ch"
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun getLocalArtists(context: Context): List<String> {
        val artists = LinkedHashSet<String>()
        try {
            val cursor = context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.IS_MUSIC),
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                null
            ) ?: return emptyList()
            cursor.use {
                while (it.moveToNext()) {
                    val name = it.getString(0)?.trim().orEmpty()
                    if (name.length >= 2 &&
                        !name.equals("<unknown>", ignoreCase = true) &&
                        !name.equals("unknown", ignoreCase = true) &&
                        !name.equals("לא ידוע", ignoreCase = true)
                    ) {
                        artists.add(name)
                    }
                }
            }
        } catch (_: Throwable) {}
        return artists.toList().take(25)
    }

    suspend fun checkForNewSongs(context: Context): SongCheckReport = withContext(Dispatchers.IO) {
        val artists = getLocalArtists(context)
        if (artists.isEmpty()) return@withContext SongCheckReport(0, emptyList())

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val releases = mutableListOf<Pair<String, String>>()

        for (artist in artists) {
            val latest = fetchLatestYouTubeVideo(artist) ?: continue
            val (videoId, title) = latest
            val savedId = prefs.getString("last_$artist", null)
            if (savedId == null) {
                // Save initial baseline without spamming old songs
                prefs.edit().putString("last_$artist", videoId).apply()
            } else if (savedId != videoId) {
                prefs.edit().putString("last_$artist", videoId).apply()
                releases.add(artist to title)
                notifyNewSong(context, artist, title, videoId)
            }
        }
        SongCheckReport(artists.size, releases)
    }

    private fun fetchLatestYouTubeVideo(artist: String): Pair<String, String>? {
        return try {
            val q = URLEncoder.encode("$artist שיר חדש official", "UTF-8")
            // sp=CAI%253D sorts YouTube search results by Upload Date (newest first)
            val url = "https://www.youtube.com/results?search_query=$q&sp=CAI%253D"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val html = resp.body?.string().orEmpty()
                val m = Regex("\"videoRenderer\":\\{\"videoId\":\"([a-zA-Z0-9_\\-]{11})\".*?\"title\":\\{\"runs\":\\[\\{\"text\":\"([^\"]+)\"").find(html)
                if (m != null) {
                    val vid = m.groupValues[1]
                    val title = m.groupValues[2]
                        .replace("\\u0026", "&")
                        .replace("\\\"", "\"")
                        .trim()
                    vid to title
                } else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun notifyNewSong(context: Context, artist: String, title: String, videoId: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "שירים חדשים ביוטיוב", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$videoId")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pi = PendingIntent.getActivity(
            context,
            videoId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("🎵 שיר חדש מ-$artist!")
            .setContentText(title)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(videoId.hashCode(), n)
    }
}
