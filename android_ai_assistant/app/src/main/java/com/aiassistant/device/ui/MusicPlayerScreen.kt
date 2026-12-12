package com.aiassistant.device.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.async
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aiassistant.device.tools.InternalMusicPlayer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicPlayerScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val allTracks = remember { InternalMusicPlayer.getAllTracks(context) }
    var searchQuery by remember { mutableStateOf("") }
    var nowTitle by remember { mutableStateOf(InternalMusicPlayer.currentTrackTitle) }
    var nowArtist by remember { mutableStateOf(InternalMusicPlayer.currentTrackArtist) }
    var isPlaying by remember { mutableStateOf(InternalMusicPlayer.isPlayingNow) }
    var shuffleOn by remember { mutableStateOf(InternalMusicPlayer.isShuffleOn) }
    var repeatOne by remember { mutableStateOf(InternalMusicPlayer.isRepeatOne) }

    fun syncPlayerUi() {
        nowTitle = InternalMusicPlayer.currentTrackTitle
        nowArtist = InternalMusicPlayer.currentTrackArtist
        isPlaying = InternalMusicPlayer.isPlayingNow
        shuffleOn = InternalMusicPlayer.isShuffleOn
        repeatOne = InternalMusicPlayer.isRepeatOne
    }

    val filteredTracks = remember(searchQuery, allTracks) {
        if (searchQuery.isBlank()) allTracks.take(60)
        else allTracks.filter { it.title.contains(searchQuery, true) || it.artist.contains(searchQuery, true) }.take(60)
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text("נגן המוזיקה של J.A.R.V.I.S.") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "חזרה")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Now Playing Card
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(72.dp)
                    ) {
                        Icon(
                            Icons.Default.MusicNote,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(18.dp)
                        )
                    }
                    Text(nowTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                    if (nowArtist.isNotBlank()) {
                        Text(nowArtist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            InternalMusicPlayer.isShuffleOn = !InternalMusicPlayer.isShuffleOn
                            syncPlayerUi()
                        }) {
                            Icon(
                                Icons.Default.Shuffle,
                                contentDescription = "ערבוב",
                                tint = if (shuffleOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalIconButton(onClick = {
                            InternalMusicPlayer.previous(context)
                            syncPlayerUi()
                        }) {
                            Icon(Icons.Default.SkipPrevious, contentDescription = "קודם")
                        }
                        FilledIconButton(
                            onClick = {
                                if (isPlaying) InternalMusicPlayer.pause(context)
                                else if (InternalMusicPlayer.currentTrackTitle == "אין שיר מתנגן") InternalMusicPlayer.playShuffle(context)
                                else InternalMusicPlayer.resume(context)
                                syncPlayerUi()
                            },
                            modifier = Modifier.size(54.dp)
                        ) {
                            Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "נגן/השהה")
                        }
                        FilledTonalIconButton(onClick = {
                            InternalMusicPlayer.next(context)
                            syncPlayerUi()
                        }) {
                            Icon(Icons.Default.SkipNext, contentDescription = "הבא")
                        }
                        IconButton(onClick = {
                            InternalMusicPlayer.isRepeatOne = !InternalMusicPlayer.isRepeatOne
                            syncPlayerUi()
                        }) {
                            Icon(
                                if (repeatOne) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                contentDescription = "חזור",
                                tint = if (repeatOne) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Button(
                        onClick = {
                            InternalMusicPlayer.isShuffleOn = true
                            InternalMusicPlayer.playShuffle(context, searchQuery)
                            syncPlayerUi()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Shuffle, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("ערבב ונגן את כל השירים (${allTracks.size})")
                    }
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("חפש שיר או זמר...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            filteredTracks.forEach { track ->
                Card(
                    onClick = {
                        InternalMusicPlayer.playSpecificTrack(context, track, allTracks)
                        syncPlayerUi()
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(track.title, maxLines = 1, style = MaterialTheme.typography.titleSmall)
                            if (track.artist.isNotBlank()) {
                                Text(track.artist, maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
