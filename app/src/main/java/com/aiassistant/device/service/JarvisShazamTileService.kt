package com.aiassistant.device.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaMetadata
import android.media.MediaRecorder
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Base64
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aiassistant.device.agent.GeminiApiClient
import com.aiassistant.device.data.PreferencesManager
import com.aiassistant.device.tools.InternalMusicPlayer
import com.aiassistant.device.voice.VoiceManager
import com.aiassistant.device.voice.VoiceProfileManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class JarvisShazamTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var shazamJob: Job? = null
    private var voiceMgr: VoiceManager? = null

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun updateTileUi(active: Boolean, sub: String) {
        mainHandler.post {
            try {
                val tile = qsTile ?: return@post
                tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = sub
                }
                tile.updateTile()
            } catch (_: Throwable) {}
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        val active = shazamJob?.isActive == true
        updateTileUi(active, if (active) "מאזין..." else "כבוי")
    }

    override fun onClick() {
        super.onClick()
        val cur = shazamJob
        if (cur != null && cur.isActive) {
            cur.cancel()
            shazamJob = null
            JarvisBackgroundService.isForegroundMicBusy = false
            updateTileUi(false, "כבוי")
            Toast.makeText(this, "🛑 שזם כובה", Toast.LENGTH_SHORT).show()
            return
        }
        updateTileUi(true, "מאזין...")
        shazamJob = scope.launch {
            try {
                val prefs = PreferencesManager(this@JarvisShazamTileService)
                val key = prefs.getPrimaryApiKey()
                if (key.isBlank()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@JarvisShazamTileService, "חסר מפתח Gemini API בהגדרות", Toast.LENGTH_SHORT).show()
                        updateTileUi(false, "כבוי")
                    }
                    return@launch
                }
                val apiClient = GeminiApiClient()
                val searchTool = JSONArray().put(JSONObject().put("google_search", JSONObject()))
                val botPlaying = InternalMusicPlayer.isPlayingNow

                var knownTitle = ""
                if (botPlaying) {
                    val t = InternalMusicPlayer.currentTrackTitle
                    val a = InternalMusicPlayer.currentTrackArtist
                    knownTitle = listOf(t, a).filter { it.isNotBlank() && it != "אין שיר מתנגן" }.joinToString(" - ")
                }
                if (knownTitle.isBlank()) {
                    try {
                        val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                        val comp = ComponentName(this@JarvisShazamTileService, AssistantNotificationListenerService::class.java)
                        val sessions = msm?.getActiveSessions(comp).orEmpty().filter { it.packageName != packageName }
                        val ctrl = sessions.firstOrNull {
                            val st = it.playbackState?.state
                            st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
                        } ?: sessions.firstOrNull()
                        val meta = ctrl?.metadata
                        val mt = meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
                            .ifBlank { meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE).orEmpty() }.trim()
                        val ma = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
                            .ifBlank { meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty() }.trim()
                        if (mt.isNotBlank()) knownTitle = listOf(mt, ma).filter { it.isNotBlank() }.joinToString(" - ")
                    } catch (_: Throwable) {}
                }

                var song = ""
                if (knownTitle.isBlank()) {
                    try {
                        val recent = AssistantNotificationListenerService.getRecentNotifications(12).optJSONArray("notifications")
                        if (recent != null) {
                            for (i in 0 until recent.length()) {
                                val n = recent.optJSONObject(i) ?: continue
                                val pkg = n.optString("packageName").lowercase()
                                val title = n.optString("title").trim()
                                val text = n.optString("text").trim()
                                if (title.isNotBlank() && (pkg.contains("youtube") || pkg.contains("spotify") || pkg.contains("music") || pkg.contains("chrome") || pkg.contains("shazam") || pkg.contains("soundcloud"))) {
                                    knownTitle = listOf(title, text).filter { it.isNotBlank() }.joinToString(" - ").take(120)
                                    break
                                }
                            }
                        }
                    } catch (_: Throwable) {}
                }
                if (knownTitle.isBlank()) {
                    try {
                        val hint = AssistantAccessibilityService.instance?.extractActiveVideoSongHint().orEmpty()
                        val hl = hint.lowercase()
                        val isGenericHint = hl in setOf("סרטון", "סרטון חדש", "סרטונים", "video", "clip", "reel", "short", "שיר", "סאונד", "sound", "audio", "music")
                        if (hint.length >= 5 && !isGenericHint && !hl.contains("j.a.r.v.i.s") && !hl.contains("פעיל ברקע") && !hl.contains("bluetooth") && !hl.contains("wi-fi")) {
                            knownTitle = hint
                        }
                    } catch (_: Throwable) {}
                }
                var ytUrl = ""
                if (knownTitle.isNotBlank()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@JarvisShazamTileService, "🎵 מאתר ביוטיוב: $knownTitle", Toast.LENGTH_SHORT).show()
                    }
                    val prompt = "השיר שמתנגן כרגע הוא: '$knownTitle'. מצא בגוגל את השם הרשמי של השיר והזמר ואת הקישור המדויק ביוטיוב (YouTube). החזר רק 2 שורות: SONG: שם השיר - שם הזמר | YT_URL: https://www.youtube.com/watch?v=..."
                    val contents = JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt))))
                    val raw = apiClient.generateContent(key, prefs.modelName.ifBlank { "gemini-2.5-flash" }, "אתה מזהה שירים ומאתר קישורי יוטיוב.", contents, searchTool, true).getOrNull()?.text.orEmpty()
                    song = Regex("SONG:\\s*(.+)").find(raw)?.groupValues?.get(1)?.trim().orEmpty().ifBlank { knownTitle }
                    ytUrl = Regex("YT_URL:\\s*(https?://\\S+)").find(raw)?.groupValues?.get(1)?.trim().orEmpty()
                } else {
                    if (ContextCompat.checkSelfPermission(this@JarvisShazamTileService, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@JarvisShazamTileService, "חסרה הרשאת מיקרופון לשזם", Toast.LENGTH_SHORT).show()
                            updateTileUi(false, "כבוי")
                        }
                        return@launch
                    }
                    var internalWav: String? = null
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        if (!ShazamAudioCaptureManager.hasGrant()) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(this@JarvisShazamTileService, "אשר פעם אחת גישה לשמע הפנימי כדי ששזם יזהה מטיקטוק/אוזניות", Toast.LENGTH_LONG).show()
                                updateTileUi(false, "אשר שמע")
                            }
                            ShazamAudioCaptureManager.requestGrant(this@JarvisShazamTileService)
                            return@launch
                        }
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@JarvisShazamTileService, "🎵 שזם מאזין לשמע הפנימי...", Toast.LENGTH_SHORT).show()
                        }
                        internalWav = ShazamAudioCaptureManager.captureInternalAudioWavBase64(this@JarvisShazamTileService, 5500)
                    }
                    if (internalWav == null) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@JarvisShazamTileService, "🎵 שזם מאזין...", Toast.LENGTH_SHORT).show()
                        }
                    }
                    JarvisBackgroundService.isForegroundMicBusy = true
                    VoiceProfileManager.forceReleaseSharedRecorder()
                    val wavB64 = internalWav ?: try {
                        val sr = 16000
                        val durMs = 6000
                        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
                        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
                        if (rec.state != AudioRecord.STATE_INITIALIZED) {
                            try { rec.release() } catch (_: Throwable) {}
                            null
                        } else {
                            val total = (sr * durMs) / 1000
                            val pcm = ShortArray(total)
                            var off = 0
                            rec.startRecording()
                            while (off < total && currentCoroutineContext()[Job]?.isActive == true) {
                                val r = rec.read(pcm, off, minOf(1024, total - off))
                                if (r > 0) off += r else break
                            }
                            try { rec.stop() } catch (_: Throwable) {}
                            try { rec.release() } catch (_: Throwable) {}
                            val bytes = VoiceProfileManager(this@JarvisShazamTileService, prefs).pcmToWavBytes(pcm, sr)
                            Base64.encodeToString(bytes, Base64.NO_WRAP)
                        }
                    } catch (_: Throwable) { null } finally {
                        JarvisBackgroundService.isForegroundMicBusy = false
                    }
                    if (wavB64 == null) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@JarvisShazamTileService, "לא נקלט שמע לזיהוי", Toast.LENGTH_SHORT).show()
                            updateTileUi(false, "כבוי")
                        }
                        return@launch
                    }
                    val parts = JSONArray()
                        .put(JSONObject().put("text", "האזן לקטע האודיו הזה בסגנון Shazam. זהה את שם השיר והזמר וחפש בגוגל קישור יוטיוב מדויק. החזר: SONG: שם השיר - שם הזמר | YT_URL: https://www.youtube.com/watch?v=..."))
                        .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/wav").put("data", wavB64)))
                    val contents = JSONArray().put(JSONObject().put("role", "user").put("parts", parts))
                    val raw = apiClient.generateContent(key, prefs.modelName.ifBlank { "gemini-2.5-flash" }, "אתה תחליף Shazam מתקדם המזהה שירים ומאתר יוטיוב.", contents, searchTool, true).getOrNull()?.text.orEmpty()
                    song = Regex("SONG:\\s*(.+)").find(raw)?.groupValues?.get(1)?.trim().orEmpty()
                    ytUrl = Regex("YT_URL:\\s*(https?://\\S+)").find(raw)?.groupValues?.get(1)?.trim().orEmpty()
                }

                if (song.isBlank()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@JarvisShazamTileService, "שזם לא הצליח לזהות את השיר", Toast.LENGTH_SHORT).show()
                        updateTileUi(false, "כבוי")
                    }
                    return@launch
                }

                val finalYtUrl = ytUrl.ifBlank { "https://www.youtube.com/results?search_query=" + URLEncoder.encode(song, "UTF-8") }
                val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(finalYtUrl)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                val ytPi = PendingIntent.getActivity(this@JarvisShazamTileService, 8812, ytIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val chId = "jarvis_shazam_bg"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    nm.createNotificationChannel(NotificationChannel(chId, "שזם ברקע", NotificationManager.IMPORTANCE_HIGH))
                }
                val notif = NotificationCompat.Builder(this@JarvisShazamTileService, chId)
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle("🎵 זוהה: $song")
                    .setContentText("לפתוח ביוטיוב?")
                    .setContentIntent(ytPi)
                    .addAction(0, "פתח ביוטיוב", ytPi)
                    .setAutoCancel(true)
                    .build()
                nm.notify(8812, notif)

                withContext(Dispatchers.Main) {
                    Toast.makeText(this@JarvisShazamTileService, "🎵 $song — לפתוח ביוטיוב?", Toast.LENGTH_LONG).show()
                    updateTileUi(false, "כבוי")
                }
                if (!botPlaying) {
                    if (voiceMgr == null) voiceMgr = VoiceManager(this@JarvisShazamTileService)
                    voiceMgr?.speak("זיהיתי את השיר $song. רוצה שאפתח אותו ביוטיוב?", instantLocal = true)
                }
            } catch (_: Throwable) {
                JarvisBackgroundService.isForegroundMicBusy = false
                withContext(Dispatchers.Main) { updateTileUi(false, "כבוי") }
            }
        }
    }
}
