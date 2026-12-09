package com.aiassistant.device.tools

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.provider.MediaStore

data class LocalTrack(val id: Long, val title: String, val artist: String, val path: String)

object InternalMusicPlayer {
    private var mediaPlayer: MediaPlayer? = null
    private var playlist: List<LocalTrack> = emptyList()
    private var currentIndex: Int = 0
    var isShuffleOn: Boolean = true
    var isRepeatOne: Boolean = false
    var isPlayingNow: Boolean = false
    var currentTrackTitle: String = "אין שיר מתנגן"
    var currentTrackArtist: String = ""
    val isActiveFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isPlayingFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
    val titleFlow = kotlinx.coroutines.flow.MutableStateFlow("אין שיר מתנגן")

    fun getAllTracks(context: Context): List<LocalTrack> = loadTracks(context)

    fun playSpecificTrack(context: Context, track: LocalTrack, allTracks: List<LocalTrack>): String {
        playlist = if (isShuffleOn) (listOf(track) + allTracks.filter { it.id != track.id }.shuffled()) else allTracks
        currentIndex = playlist.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        return playCurrent(context)
    }

    fun previous(context: Context): String {
        if (playlist.isEmpty()) return playShuffle(context)
        currentIndex = if (currentIndex - 1 < 0) playlist.size - 1 else currentIndex - 1
        return playCurrent(context)
    }

    private fun loadTracks(context: Context): List<LocalTrack> {
        val list = mutableListOf<LocalTrack>()
        try {
            val proj = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DATA
            )
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                proj,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                null
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val dataCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                while (c.moveToNext()) {
                    val path = c.getString(dataCol).orEmpty()
                    if (path.isNotBlank()) {
                        list.add(
                            LocalTrack(
                                id = c.getLong(idCol),
                                title = c.getString(titleCol).orEmpty().ifBlank { "שיר" },
                                artist = c.getString(artistCol).orEmpty().replace("<unknown>", "").trim(),
                                path = path
                            )
                        )
                    }
                }
            }
        } catch (_: Throwable) {}
        val seenPaths = list.map { it.path }.toHashSet()
        val extraDirs = listOf(
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MUSIC)
        )
        var synthId = -1L
        for (dir in extraDirs) {
            try {
                dir?.listFiles()?.forEach { f ->
                    val low = f.name.lowercase()
                    if (f.isFile && f.absolutePath !in seenPaths && (low.endsWith(".mp3") || low.endsWith(".m4a") || low.endsWith(".wav") || low.endsWith(".ogg") || low.endsWith(".flac"))) {
                        seenPaths.add(f.absolutePath)
                        val base = f.name.substringBeforeLast(".")
                        val artist = if (base.contains(" - ")) base.substringBefore(" - ").trim() else ""
                        val title = if (base.contains(" - ")) base.substringAfter(" - ").trim() else base
                        list.add(LocalTrack(synthId--, title, artist, f.absolutePath))
                    }
                }
            } catch (_: Throwable) {}
        }
        return list
    }

    fun playShuffle(context: Context, query: String = ""): String {
        val all = loadTracks(context)
        if (all.isEmpty()) return "לא נמצאו שירים מקומיים במכשיר (בדוק הרשאת אודיו/קבצים)."
        val filtered = if (query.isNotBlank()) {
            all.filter { it.title.contains(query, true) || it.artist.contains(query, true) }
        } else emptyList()
        playlist = (if (filtered.isNotEmpty()) filtered else all).shuffled()
        currentIndex = 0
        return playCurrent(context)
    }

    fun next(context: Context): String {
        if (playlist.isEmpty()) return playShuffle(context)
        currentIndex = (currentIndex + 1) % playlist.size
        return playCurrent(context)
    }

    fun pause(context: Context? = null): String {
        return try {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
                isPlayingNow = false
                isPlayingFlow.value = false
                if (context != null) updateMediaNotification(context)
                "המוזיקה הושהתה, אדוני."
            } else {
                "אין מוזיקה מתנגנת כרגע."
            }
        } catch (_: Throwable) { "שגיאה בעצירת המוזיקה." }
    }

    fun resume(context: Context? = null): String {
        return try {
            val mp = mediaPlayer ?: return "אין שיר מושהה."
            mp.start()
            isPlayingNow = true
            isPlayingFlow.value = true
            isActiveFlow.value = true
            if (context != null) updateMediaNotification(context)
            "ממשיך לנגן, אדוני."
        } catch (_: Throwable) { "אין שיר מושהה." }
    }

    fun stop(context: Context? = null): String {
        return try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
            mediaPlayer = null
            isPlayingNow = false
            isPlayingFlow.value = false
            isActiveFlow.value = false
            currentTrackTitle = "אין שיר מתנגן"
            titleFlow.value = currentTrackTitle
            if (context != null) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                nm.cancel(7700)
            }
            "המוזיקה כובתה לגמרי, אדוני."
        } catch (_: Throwable) {
            mediaPlayer = null
            isPlayingNow = false
            isPlayingFlow.value = false
            isActiveFlow.value = false
            "המוזיקה כובתה, אדוני."
        }
    }

    fun seekForward(ms: Int = 10_000): String {
        return try {
            val mp = mediaPlayer ?: return "אין שיר פעיל."
            val target = (mp.currentPosition + ms).coerceAtMost(mp.duration.coerceAtLeast(0))
            mp.seekTo(target)
            "העברתי קדימה ב-${ms / 1000} שניות, אדוני."
        } catch (_: Throwable) { "לא ניתן להעביר קדימה כרגע." }
    }

    fun seekBackward(ms: Int = 10_000): String {
        return try {
            val mp = mediaPlayer ?: return "אין שיר פעיל."
            val target = (mp.currentPosition - ms).coerceAtLeast(0)
            mp.seekTo(target)
            "החזרתי אחורה ב-${ms / 1000} שניות, אדוני."
        } catch (_: Throwable) { "לא ניתן להחזיר אחורה כרגע." }
    }

    fun updateMediaNotification(context: Context) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            val chId = "jarvis_music_player"
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    android.app.NotificationChannel(chId, "נגן המוזיקה של J.A.R.V.I.S.", android.app.NotificationManager.IMPORTANCE_LOW)
                )
            }
            fun actionPi(act: String, code: Int): android.app.PendingIntent {
                val i = android.content.Intent(context, MusicNotificationReceiver::class.java).setAction(act)
                return android.app.PendingIntent.getBroadcast(
                    context, code, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
            }
            val toggleAct = if (isPlayingNow) "JARVIS_MUSIC_PAUSE" else "JARVIS_MUSIC_RESUME"
            val toggleLbl = if (isPlayingNow) "השהה" else "המשך"
            val notif = android.app.Notification.Builder(context, chId)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(currentTrackTitle)
                .setContentText(currentTrackArtist.ifBlank { "J.A.R.V.I.S. Music" })
                .addAction(android.app.Notification.Action.Builder(null, "קודם", actionPi("JARVIS_MUSIC_PREV", 701)).build())
                .addAction(android.app.Notification.Action.Builder(null, toggleLbl, actionPi(toggleAct, 702)).build())
                .addAction(android.app.Notification.Action.Builder(null, "הבא", actionPi("JARVIS_MUSIC_NEXT", 703)).build())
                .addAction(android.app.Notification.Action.Builder(null, "כבה", actionPi("JARVIS_MUSIC_STOP", 704)).build())
                .setOngoing(isPlayingNow)
                .build()
            nm.notify(7700, notif)
        } catch (_: Throwable) {}
    }

    private fun playCurrent(context: Context): String {
        val track = playlist.getOrNull(currentIndex) ?: return "לא נמצא שיר."
        return try {
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                setDataSource(context, Uri.parse("file://${track.path}"))
                setOnCompletionListener {
                    if (!isRepeatOne) {
                        currentIndex = (currentIndex + 1) % playlist.size
                    }
                    playCurrent(context)
                }
                prepare()
                start()
            }
            isPlayingNow = true
            currentTrackTitle = track.title
            currentTrackArtist = track.artist
            isActiveFlow.value = true
            isPlayingFlow.value = true
            titleFlow.value = track.title
            updateMediaNotification(context)
            val byArtist = if (track.artist.isNotBlank()) " של ${track.artist}" else ""
            "מנגן בערבוב פנימי (בלי פרסומות): ${track.title}$byArtist"
        } catch (e: Throwable) {
            "שגיאה בהפעלת השיר: ${e.message}"
        }
    }
}

class MusicNotificationReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent?) {
        when (intent?.action) {
            "JARVIS_MUSIC_PREV" -> InternalMusicPlayer.previous(context)
            "JARVIS_MUSIC_NEXT" -> InternalMusicPlayer.next(context)
            "JARVIS_MUSIC_PAUSE" -> InternalMusicPlayer.pause(context)
            "JARVIS_MUSIC_RESUME" -> InternalMusicPlayer.resume(context)
            "JARVIS_MUSIC_STOP" -> InternalMusicPlayer.stop(context)
        }
    }
}
