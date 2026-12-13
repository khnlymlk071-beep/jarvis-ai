package com.aiassistant.device

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.aiassistant.device.ui.AppsScreen
import com.aiassistant.device.ui.FileManagerScreen
import com.aiassistant.device.ui.GodsEyeScreen
import com.aiassistant.device.ui.MapsTransitScreen
import com.aiassistant.device.ui.MusicPlayerScreen
import com.aiassistant.device.ui.ShazamScreen
import com.aiassistant.device.ui.AssistantViewModel
import com.aiassistant.device.ui.ChatScreen
import com.aiassistant.device.ui.PermissionsScreen
import com.aiassistant.device.ui.SettingsScreen
import com.aiassistant.device.ui.theme.AndroidAIAssistantTheme

class MainActivity : ComponentActivity() {
    companion object {
        @Volatile
        var isAppInForeground: Boolean = false
    }

    override fun onResume() {
        super.onResume()
        isAppInForeground = true
    }

    override fun onPause() {
        super.onPause()
        isAppInForeground = false
    }
    private val viewModel: AssistantViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 901)
            }
        }
        handleAssistIntent(intent)
        setContent {
            AndroidAIAssistantTheme {
                AssistantRoot(viewModel = viewModel)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (com.aiassistant.device.tools.InternalMusicPlayer.isActiveFlow.value) {
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_HEADSETHOOK,
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                android.view.KeyEvent.KEYCODE_MEDIA_NEXT,
                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (com.aiassistant.device.tools.InternalMusicPlayer.handleMediaKey(this, keyCode)) return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAssistIntent(intent)
    }

    private fun handleAssistIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_ASSIST) {
            viewModel.activateFromSystemAssist()
        }
        val openTab = intent?.getIntExtra("open_tab", -1) ?: -1
        if (openTab >= 0) {
            viewModel.requestedTab.value = openTab
        }
        if (intent?.getBooleanExtra("shazam_auto_start", false) == true) {
            viewModel.shazamAutoStart.value = true
        }
    }
}

@Composable
fun AssistantRoot(viewModel: AssistantViewModel) {
    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        bottomBar = {
            androidx.compose.foundation.layout.Column {
                val musicActive by com.aiassistant.device.tools.InternalMusicPlayer.isActiveFlow.collectAsState()
                val musicPlaying by com.aiassistant.device.tools.InternalMusicPlayer.isPlayingFlow.collectAsState()
                val musicTitle by com.aiassistant.device.tools.InternalMusicPlayer.titleFlow.collectAsState()
                if (musicActive) {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    androidx.compose.material3.Surface(
                        color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceVariant,
                        tonalElevation = 6.dp
                    ) {
                        androidx.compose.foundation.layout.Row(
                            modifier = androidx.compose.ui.Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            androidx.compose.material3.Text(
                                text = musicTitle,
                                maxLines = 1,
                                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                                modifier = androidx.compose.ui.Modifier
                                    .weight(1f)
                                    .clickable { selectedTab = 6 }
                            )
                            androidx.compose.material3.IconButton(onClick = { com.aiassistant.device.tools.InternalMusicPlayer.previous(ctx) }) {
                                Text("⏮")
                            }
                            androidx.compose.material3.IconButton(onClick = { com.aiassistant.device.tools.InternalMusicPlayer.seekBackward() }) {
                                Text("⏪")
                            }
                            androidx.compose.material3.IconButton(onClick = {
                                if (musicPlaying) com.aiassistant.device.tools.InternalMusicPlayer.pause(ctx)
                                else com.aiassistant.device.tools.InternalMusicPlayer.resume(ctx)
                            }) {
                                Text(if (musicPlaying) "⏸" else "▶")
                            }
                            androidx.compose.material3.IconButton(onClick = { com.aiassistant.device.tools.InternalMusicPlayer.seekForward() }) {
                                Text("⏩")
                            }
                            androidx.compose.material3.IconButton(onClick = { com.aiassistant.device.tools.InternalMusicPlayer.next(ctx) }) {
                                Text("⏭")
                            }
                            androidx.compose.material3.IconButton(onClick = { com.aiassistant.device.tools.InternalMusicPlayer.stop(ctx) }) {
                                Text("✕")
                            }
                        }
                    }
                }
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.AutoAwesome, contentDescription = "J.A.R.V.I.S.") },
                    label = { Text("J.A.R.V.I.S.") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Apps, contentDescription = "אפליקציות") },
                    label = { Text("אפליקציות") }
                )
                NavigationBarItem(
                    selected = selectedTab == 8,
                    onClick = { selectedTab = 8 },
                    icon = { Icon(Icons.Default.GraphicEq, contentDescription = "שזם") },
                    label = { Text("שזם") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Security, contentDescription = "הרשאות") },
                    label = { Text("הרשאות") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = "הגדרות") },
                    label = { Text("הגדרות") }
                )
            }
            }
        }
    ) { innerPadding ->
        val modifier = Modifier.padding(innerPadding)
        val reqTab by viewModel.requestedTab.collectAsState()
        androidx.compose.runtime.LaunchedEffect(reqTab) {
            if (reqTab != null) {
                selectedTab = reqTab!!
                viewModel.requestedTab.value = null
            }
        }
        when (selectedTab) {
            0 -> ChatScreen(viewModel = viewModel, modifier = modifier)
            1 -> AppsScreen(viewModel = viewModel, onNavigateToChat = { selectedTab = 0 }, onOpenMapsHub = { selectedTab = 4 }, onOpenFileManager = { selectedTab = 5 }, onOpenMusicPlayer = { selectedTab = 6 }, onOpenNearbyFood = { viewModel.requestedMapSubTab.value = 3; selectedTab = 4 }, modifier = modifier)
            2 -> PermissionsScreen(modifier = modifier)
            3 -> SettingsScreen(viewModel = viewModel, modifier = modifier)
            4 -> MapsTransitScreen(viewModel = viewModel, onBack = { selectedTab = 1 }, modifier = modifier)
            5 -> FileManagerScreen(onBack = { selectedTab = 1 }, modifier = modifier)
            6 -> MusicPlayerScreen(onBack = { selectedTab = 1 }, modifier = modifier)
            7 -> MapsTransitScreen(viewModel = viewModel, onBack = { selectedTab = 1 }, modifier = modifier)
            8 -> ShazamScreen(viewModel = viewModel, modifier = modifier)
        }
    }
}
