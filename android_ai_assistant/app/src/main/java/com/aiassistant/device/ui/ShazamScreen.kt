package com.aiassistant.device.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.aiassistant.device.service.JarvisBackgroundService
import com.aiassistant.device.service.ShazamPlaybackCaptureService
import com.aiassistant.device.voice.VoiceProfileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShazamScreen(
    viewModel: AssistantViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val autoStart by viewModel.shazamAutoStart.collectAsState()

    val hasHeadphones = remember {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            }
        } catch (_: Throwable) { false }
    }

    var captureInternalAudio by remember { mutableStateOf(hasHeadphones && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) }
    var isListening by remember { mutableStateOf(false) }
    var statusText by remember {
        mutableStateOf(
            if (captureInternalAudio) "מצב אוזנייה פעיל — לחץ לזיהוי השיר שמתנגן בתוך האוזנייה"
            else "לחץ על הכפתור כדי להקשיב ולזהות שיר"
        )
    }
    var identifiedTitle by remember { mutableStateOf("") }
    var identifiedYtUrl by remember { mutableStateOf("") }
    var history by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }

    fun openInYouTube(song: String, url: String) {
        val targetUrl = url.ifBlank {
            "https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(song, "UTF-8")
        }
        try {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(targetUrl)).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {}
    }

    val inf = rememberInfiniteTransition(label = "shazam_pulse")
    val pulse by inf.animateFloat(
        initialValue = 0.2f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(950, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse"
    )

    var wasInternalPlayingBeforeShazam by remember { mutableStateOf(false) }

    suspend fun finishIdentify(wavB64: String?, failMsg: String) {
        if (wasInternalPlayingBeforeShazam && !com.aiassistant.device.tools.InternalMusicPlayer.isPlayingNow) {
            com.aiassistant.device.tools.InternalMusicPlayer.resume(context)
        }
        if (wavB64 == null) {
            isListening = false
            statusText = failMsg
            return
        }
        statusText = "מזהה שיר ומאתר ביוטיוב..."
        val (fullText, songQuery, ytUrl) = viewModel.identifySongWithShazam(wavB64)
        isListening = false
        statusText = fullText
        identifiedTitle = songQuery
        identifiedYtUrl = ytUrl
        if (songQuery.isNotBlank()) {
            history = (listOf(songQuery to ytUrl) + history).distinctBy { it.first }.take(8)
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val musicActive = com.aiassistant.device.tools.InternalMusicPlayer.isPlayingNow || (am?.isMusicActive == true)
            if (!musicActive) {
                viewModel.voiceManager.speak("זיהיתי: $songQuery", instantLocal = true)
            }
        }
    }

    var micFallbackAction: (() -> Unit)? = null
    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val data = res.data
        if (res.resultCode == Activity.RESULT_OK && data != null) {
            scope.launch {
                isListening = true
                identifiedTitle = ""
                statusText = "מאזין לשמע פנימי באוזנייה (6 שניות)..."
                val wavB64 = withContext(Dispatchers.IO) {
                    ShazamPlaybackCaptureService.captureInternalAudioWavBase64(
                        context = context,
                        resultCode = res.resultCode,
                        data = data,
                        durationMs = 7000
                    )
                }
                if (wavB64 == null) {
                    isListening = false
                    micFallbackAction?.invoke()
                } else {
                    finishIdentify(wavB64, "לא הצלחתי לקלוט שמע פנימי.")
                }
            }
        } else {
            isListening = false
            statusText = "אישור לכידת שמע פנימי בוטל."
        }
    }

    fun startMicRecognize() {
        if (isListening) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            statusText = "חסרה הרשאת מיקרופון — אשר בהרשאות."
            return
        }
        scope.launch {
            isListening = true
            identifiedTitle = ""
            statusText = "מאזין מהמיקרופון (6 שניות)..."
            val wavB64 = withContext(Dispatchers.IO) {
                JarvisBackgroundService.isForegroundMicBusy = true
                VoiceProfileManager.forceReleaseSharedRecorder()
                try {
                    val sampleRate = 16000
                    val durationMs = 6000
                    val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf.coerceAtLeast(4096))
                    if (rec.state != AudioRecord.STATE_INITIALIZED) {
                        try { rec.release() } catch (_: Throwable) {}
                        return@withContext null
                    }
                    val totalSamples = (sampleRate * durationMs) / 1000
                    val pcm = ShortArray(totalSamples)
                    var offset = 0
                    rec.startRecording()
                    while (offset < totalSamples) {
                        val read = rec.read(pcm, offset, minOf(1024, totalSamples - offset))
                        if (read > 0) offset += read else break
                    }
                    try { rec.stop() } catch (_: Throwable) {}
                    try { rec.release() } catch (_: Throwable) {}
                    val bytes = VoiceProfileManager(context, viewModel.prefs).pcmToWavBytes(pcm)
                    Base64.encodeToString(bytes, Base64.NO_WRAP)
                } catch (_: Throwable) {
                    null
                } finally {
                    JarvisBackgroundService.isForegroundMicBusy = false
                }
            }
            finishIdentify(wavB64, "לא הצלחתי להקליט אודיו מהמיקרופון.")
        }
    }

    micFallbackAction = { startMicRecognize() }

    fun startRecognize() {
        if (isListening) return
        val internalPlaying = com.aiassistant.device.tools.InternalMusicPlayer.isPlayingNow
        wasInternalPlayingBeforeShazam = internalPlaying
        if (internalPlaying) {
            val title = com.aiassistant.device.tools.InternalMusicPlayer.currentTrackTitle
            val artist = com.aiassistant.device.tools.InternalMusicPlayer.currentTrackArtist
            val q = listOf(title, artist).filter { it.isNotBlank() && it != "אין שיר מתנגן" }.joinToString(" - ")
            if (q.isNotBlank()) {
                scope.launch {
                    isListening = true
                    statusText = "מזהה שיר מתנגן ברקע בלי לעצור את המוזיקה..."
                    val (fullText, songQuery, ytUrl) = viewModel.lookupSongWithShazam(q)
                    isListening = false
                    statusText = fullText
                    identifiedTitle = songQuery.ifBlank { q }
                    identifiedYtUrl = ytUrl
                    if (identifiedTitle.isNotBlank()) {
                        history = (listOf(identifiedTitle to identifiedYtUrl) + history).distinctBy { it.first }.take(8)
                    }
                }
                return
            }
        }
        try {
            val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? android.media.session.MediaSessionManager
            val comp = android.content.ComponentName(context, com.aiassistant.device.service.AssistantNotificationListenerService::class.java)
            val controllers = msm?.getActiveSessions(comp).orEmpty()
            val playingCtrl = controllers.firstOrNull {
                it.packageName != context.packageName &&
                    it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING
            }
            val meta = playingCtrl?.metadata
            val mTitle = meta?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE).orEmpty().trim()
            val mArtist = meta?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST).orEmpty().trim()
            if (mTitle.isNotBlank()) {
                val q = listOf(mTitle, mArtist).filter { it.isNotBlank() }.joinToString(" - ")
                scope.launch {
                    isListening = true
                    statusText = "מזהה שיר מהאוזנייה בלי לעצור את הנגן..."
                    val (fullText, songQuery, ytUrl) = viewModel.lookupSongWithShazam(q)
                    isListening = false
                    statusText = fullText
                    identifiedTitle = songQuery.ifBlank { q }
                    identifiedYtUrl = ytUrl
                    if (identifiedTitle.isNotBlank()) {
                        history = (listOf(identifiedTitle to identifiedYtUrl) + history).distinctBy { it.first }.take(8)
                    }
                }
                return
            }
        } catch (_: Throwable) {}
        if (captureInternalAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                statusText = "חסרה הרשאת מיקרופון/שמע — אשר בהרשאות."
                return
            }
            try {
                val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                projectionLauncher.launch(mpm.createScreenCaptureIntent())
            } catch (_: Throwable) {
                startMicRecognize()
            }
        } else {
            startMicRecognize()
        }
    }

    LaunchedEffect(autoStart) {
        if (autoStart) {
            viewModel.shazamAutoStart.value = false
            startRecognize()
        }
    }

    val shazamBlue = Color(0xFF0088FF)
    val cyan = Color(0xFF00E5FF)

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = cyan)
                        Spacer(Modifier.width(8.dp))
                        Text("שזם • זיהוי שירים", fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
            ) {
                FilterChip(
                    selected = captureInternalAudio,
                    onClick = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) captureInternalAudio = true },
                    label = { Text("אוזנייה / שמע פנימי") },
                    leadingIcon = { Icon(Icons.Default.Headphones, null, modifier = Modifier.size(16.dp)) }
                )
                FilterChip(
                    selected = !captureInternalAudio,
                    onClick = { captureInternalAudio = false },
                    label = { Text("מיקרופון / סביבה") },
                    leadingIcon = { Icon(Icons.Default.Mic, null, modifier = Modifier.size(16.dp)) }
                )
            }

            Box(
                modifier = Modifier.size(200.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isListening) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val r = size.minDimension / 2f
                        drawCircle(cyan.copy(alpha = 0.35f * pulse), radius = r * (0.75f + 0.25f * pulse), style = Stroke(5f))
                        drawCircle(shazamBlue.copy(alpha = 0.5f * (1f - pulse)), radius = r * (0.65f + 0.3f * (1f - pulse)), style = Stroke(4f))
                    }
                }
                Box(
                    modifier = Modifier
                        .size(144.dp)
                        .clip(CircleShape)
                        .background(Brush.radialGradient(listOf(cyan, shazamBlue)))
                        .clickable { startRecognize() },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            if (captureInternalAudio) Icons.Default.Headphones else Icons.Default.GraphicEq,
                            contentDescription = "זהה שיר",
                            tint = Color.White,
                            modifier = Modifier.size(50.dp)
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (isListening) "מקשיב..." else if (captureInternalAudio) "זהה מהאוזנייה" else "לחץ לזיהוי",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(statusText, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Start)
                    if (identifiedTitle.isNotBlank()) {
                        Text("זוהה: $identifiedTitle", style = MaterialTheme.typography.titleMedium, color = cyan, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { openInYouTube(identifiedTitle, identifiedYtUrl) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.PlayArrow, null)
                                Spacer(Modifier.width(4.dp))
                                Text("פתח ביוטיוב")
                            }
                            FilledTonalButton(
                                onClick = { viewModel.sendMessage("נגן את $identifiedTitle") },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("נגן בג'רוויס")
                            }
                        }
                    }
                }
            }

            if (history.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("זיהויים אחרונים", style = MaterialTheme.typography.titleSmall, color = cyan)
                    history.forEach { (item, url) ->
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0E1A2B)),
                            modifier = Modifier.fillMaxWidth().clickable { openInYouTube(item, url) }
                        ) {
                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Default.MusicNote, null, tint = cyan)
                                    Spacer(Modifier.width(8.dp))
                                    Text(item, style = MaterialTheme.typography.bodyMedium)
                                }
                                Text("יוטיוב ↗", color = cyan, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
