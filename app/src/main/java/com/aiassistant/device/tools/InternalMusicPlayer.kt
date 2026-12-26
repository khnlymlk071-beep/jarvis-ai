package com.aiassistant.device.tools

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.provider.MediaStore

data class LocalTrack(val id: Long, val title: String, val artist: String, val path: String)

object InternalMusicPlayer {
    private var mediaPlayer: MediaPlayer? = null
    private var mediaSession: android.media.session.MediaSession? = null
    private var lastHeadsetTapMs: Long = 0L
    private var headsetTapCount: Int = 0
    private val headsetHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var headsetRunnable: Runnable? = null
    private var playlist: List<LocalTrack> = emptyList()
    private var currentIndex: Int = 0
    var isShuffleOn: Boolean = true
    var isRepeatOne: Boolean = false
    var isPlayingNow: Boolean = false
    private var musicFocusRequest: android.media.AudioFocusRequest? = null
    private val focusListener = android.media.AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                try { mediaPlayer?.setVolume(0.25f, 0.25f) } catch (_: Throwable) {}
            }
            android.media.AudioManager.AUDIOFOCUS_GAIN -> {
                try { mediaPlayer?.setVolume(1.0f, 1.0f) } catch (_: Throwable) {}
            }
            android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                try {
                    if (mediaPlayer?.isPlaying == true) {
                        mediaPlayer?.pause()
                        isPlayingNow = false
                        isPlayingFlow.value = false
                    }
                } catch (_: Throwable) {}
            }
        }
    }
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
                updateMediaSessionState(context, android.media.session.PlaybackState.STATE_STOPPED)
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

    private fun ensureMediaSession(context: Context) {
        if (mediaSession != null) return
        val appCtx = context.applicationContext
        val mbIntent = android.content.Intent(android.content.Intent.ACTION_MEDIA_BUTTON).apply {
            component = android.content.ComponentName(appCtx, MusicNotificationReceiver::class.java)
        }
        val mbFlags = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_MUTABLE
        } else {
            android.app.PendingIntent.FLAG_UPDATE_CURRENT
        }
        val mbPi = android.app.PendingIntent.getBroadcast(appCtx, 705, mbIntent, mbFlags)
        mediaSession = android.media.session.MediaSession(appCtx, "JarvisMusicSession").apply {
            @Suppress("DEPRECATION")
            setFlags(
                android.media.session.MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                android.media.session.MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setMediaButtonReceiver(mbPi)
            setPlaybackToLocal(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            setCallback(object : android.media.session.MediaSession.Callback() {
                override fun onPlay() {
                    if (!isPlayingNow) resume(appCtx)
                }
                override fun onPause() {
                    if (isPlayingNow) pause(appCtx)
                }
                override fun onStop() { stop(appCtx) }
                override fun onSkipToNext() { next(appCtx) }
                override fun onSkipToPrevious() { previous(appCtx) }
                override fun onMediaButtonEvent(mediaButtonIntent: android.content.Intent): Boolean {
                    val ev = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonIntent.getParcelableExtra(android.content.Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(android.content.Intent.EXTRA_KEY_EVENT)
                    } ?: return super.onMediaButtonEvent(mediaButtonIntent)
                    if (ev.action != android.view.KeyEvent.ACTION_DOWN) return true
                    if (handleMediaKey(appCtx, ev.keyCode)) return true
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
            isActive = true
        }
    }

    internal fun handleMediaKey(context: Context, keyCode: Int): Boolean {
        val appCtx = context.applicationContext
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> { next(appCtx); return true }
            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { previous(appCtx); return true }
            android.view.KeyEvent.KEYCODE_MEDIA_STOP -> { stop(appCtx); return true }
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (!isPlayingNow) resume(appCtx)
                return true
            }
            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (isPlayingNow) pause(appCtx)
                return true
            }
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            android.view.KeyEvent.KEYCODE_HEADSETHOOK -> {
                val now = System.currentTimeMillis()
                if (now - lastHeadsetTapMs < 420L) headsetTapCount++ else headsetTapCount = 1
                lastHeadsetTapMs = now
                headsetRunnable?.let { headsetHandler.removeCallbacks(it) }
                val r = Runnable {
                    when (headsetTapCount) {
                        1 -> if (isPlayingNow) pause(appCtx) else resume(appCtx)
                        2 -> next(appCtx)
                        else -> previous(appCtx)
                    }
                    headsetTapCount = 0
                }
                headsetRunnable = r
                headsetHandler.postDelayed(r, 320L)
                return true
            }
        }
        return false
    }

    private fun updateMediaSessionState(context: Context, state: Int) {
        try {
            if (state == android.media.session.PlaybackState.STATE_PLAYING) {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                try {
                    if (am.mode != android.media.AudioManager.MODE_NORMAL) {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) am.clearCommunicationDevice()
                        else {
                            @Suppress("DEPRECATION")
                            am.stopBluetoothSco()
                        }
                        am.mode = android.media.AudioManager.MODE_NORMAL
                    }
                } catch (_: Throwable) {}
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    val req = musicFocusRequest ?: android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build()
                        )
                        .setOnAudioFocusChangeListener(focusListener)
                        .build().also { musicFocusRequest = it }
                    am.requestAudioFocus(req)
                } else {
                    @Suppress("DEPRECATION")
                    am.requestAudioFocus(focusListener, android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.AUDIOFOCUS_GAIN)
                }
            }
            ensureMediaSession(context)
            val actions = android.media.session.PlaybackState.ACTION_PLAY or
                android.media.session.PlaybackState.ACTION_PAUSE or
                android.media.session.PlaybackState.ACTION_PLAY_PAUSE or
                android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT or
                android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                android.media.session.PlaybackState.ACTION_STOP
            mediaSession?.setPlaybackState(
                android.media.session.PlaybackState.Builder()
                    .setActions(actions)
                    .setState(state, mediaPlayer?.currentPosition?.toLong() ?: 0L, 1.0f)
                    .build()
            )
            mediaSession?.setMetadata(
                android.media.MediaMetadata.Builder()
                    .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, currentTrackTitle)
                    .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, currentTrackArtist.ifBlank { "J.A.R.V.I.S." })
                    .build()
            )
            mediaSession?.isActive = (state != android.media.session.PlaybackState.STATE_STOPPED)
        } catch (_: Throwable) {}
    }

    fun updateMediaNotification(context: Context) {
        updateMediaSessionState(
            context,
            if (isPlayingNow) android.media.session.PlaybackState.STATE_PLAYING else android.media.session.PlaybackState.STATE_PAUSED
        )
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            val chId = "jarvis_music_player"
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val ch = android.app.NotificationChannel(chId, "נגן המוזיקה של J.A.R.V.I.S.", android.app.NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(ch)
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
            val mediaStyle = android.app.Notification.MediaStyle()
                .setShowActionsInCompactView(0, 1, 2)
            mediaSession?.sessionToken?.let { mediaStyle.setMediaSession(it) }
            val notif = android.app.Notification.Builder(context, chId)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(currentTrackTitle)
                .setContentText(currentTrackArtist.ifBlank { "J.A.R.V.I.S. Music" })
                .setVisibility(android.app.Notification.VISIBILITY_PUBLIC)
                .setStyle(mediaStyle)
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
        val appCtx = context.applicationContext
        val track = playlist.getOrNull(currentIndex) ?: return "לא נמצא שיר."
        return try {
            try { mediaPlayer?.stop() } catch (_: Throwable) {}
            try { mediaPlayer?.release() } catch (_: Throwable) {}
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                try {
                    setWakeMode(appCtx, android.os.PowerManager.PARTIAL_WAKE_LOCK)
                } catch (_: Throwable) {}
                try {
                    setDataSource(track.path)
                } catch (_: Throwable) {
                    val contentUri = if (track.id > 0) {
                        android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, track.id)
                    } else {
                        Uri.fromFile(java.io.File(track.path))
                    }
                    setDataSource(appCtx, contentUri)
                }
                setOnErrorListener { _, _, _ ->
                    true
                }
                setOnCompletionListener {
                    if (playlist.isNotEmpty()) {
                        if (!isRepeatOne) {
                            currentIndex = (currentIndex + 1) % playlist.size
                        }
                        playCurrent(appCtx)
                    }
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
            android.content.Intent.ACTION_MEDIA_BUTTON -> {
                val ev = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(android.content.Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(android.content.Intent.EXTRA_KEY_EVENT)
                }
                if (ev != null && ev.action == android.view.KeyEvent.ACTION_DOWN) {
                    InternalMusicPlayer.handleMediaKey(context, ev.keyCode)
                }
            }
            "JARVIS_MUSIC_PREV" -> InternalMusicPlayer.previous(context)
            "JARVIS_MUSIC_NEXT" -> InternalMusicPlayer.next(context)
            "JARVIS_MUSIC_PAUSE" -> InternalMusicPlayer.pause(context)
            "JARVIS_MUSIC_RESUME" -> InternalMusicPlayer.resume(context)
            "JARVIS_MUSIC_STOP" -> InternalMusicPlayer.stop(context)
        }
    }
}
