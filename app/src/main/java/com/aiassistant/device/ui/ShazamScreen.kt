package com.aiassistant.device.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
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
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.aiassistant.device.service.JarvisBackgroundService
import com.aiassistant.device.voice.VoiceProfileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShazamScreen(
    viewModel: AssistantViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val autoStart by viewModel.shazamAutoStart.collectAsState()

    var isListening by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("לחץ על הכפתור כדי להקשיב ולזהות שיר מהסביבה") }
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

    fun startRecognize() {
        if (isListening) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            statusText = "חסרה הרשאת מיקרופון — אשר בהרשאות."
            return
        }
        scope.launch {
            isListening = true
            identifiedTitle = ""
            statusText = "מאזין למוזיקה (6 שניות)..."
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
            if (wavB64 == null) {
                isListening = false
                statusText = "לא הצלחתי להקליט אודיו מהמיקרופון."
                return@launch
            }
            statusText = "מזהה שיר ומאתר ביוטיוב..."
            val (fullText, songQuery, ytUrl) = viewModel.identifySongWithShazam(wavB64)
            isListening = false
            statusText = fullText
            identifiedTitle = songQuery
            identifiedYtUrl = ytUrl
            if (songQuery.isNotBlank()) {
                history = (listOf(songQuery to ytUrl) + history).distinctBy { it.first }.take(8)
                viewModel.voiceManager.speak("זיהיתי: $songQuery", instantLocal = true)
            }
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
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier.size(210.dp),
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
                        .size(148.dp)
                        .clip(CircleShape)
                        .background(Brush.radialGradient(listOf(cyan, shazamBlue)))
                        .clickable { startRecognize() },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.GraphicEq, contentDescription = "זהה שיר", tint = Color.White, modifier = Modifier.size(54.dp))
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (isListening) "מקשיב..." else "לחץ לזיהוי",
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
