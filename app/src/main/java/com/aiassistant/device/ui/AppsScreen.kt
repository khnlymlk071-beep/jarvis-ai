package com.aiassistant.device.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shop
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.aiassistant.device.service.AssistantNotificationListenerService
import com.aiassistant.device.tools.InternalMusicPlayer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsScreen(
    viewModel: AssistantViewModel,
    onNavigateToChat: () -> Unit,
    onOpenMapsHub: () -> Unit,
    onOpenFileManager: () -> Unit,
    onOpenMusicPlayer: () -> Unit,
    onOpenNearbyFood: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var musicStatus by remember { mutableStateOf("מוכן לניגון פנימי (0 פרסומות)") }
    var chatTarget by remember { mutableStateOf("") }
    var chatMessage by remember { mutableStateOf("") }
    var chatStatus by remember { mutableStateOf("") }
    var arVisionResult by remember { mutableStateOf("") }
    val appScope = rememberCoroutineScope()
    val arCameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp ->
        if (bmp != null) {
            arVisionResult = "סורק פריים במצלמה חיה..."
            appScope.launch {
                val out = java.io.ByteArrayOutputStream()
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
                val b64 = android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
                val analysis = viewModel.analyzeImageWithGodsEye(b64)
                arVisionResult = analysis
                if (!analysis.startsWith("שגיאה") && !analysis.startsWith("נדרש")) {
                    viewModel.voiceManager.speak(analysis.take(220), instantLocal = true)
                }
            }
        }
    }
    val recentNotifs = remember {
        val arr = AssistantNotificationListenerService.getRecentNotifications(8).optJSONArray("notifications")
        buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val pkg = o.optString("packageName")
                    if (pkg.contains("dynamite") || pkg.contains("musically") || pkg.contains("whatsapp")) {
                        add(o.optString("title") to o.optString("text"))
                    }
                }
            }
        }.distinctBy { it.first }.take(4)
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(title = { Text("מרכז האפליקציות של J.A.R.V.I.S.") })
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
            val silentWatch by AssistantNotificationListenerService.silentWatchFlow.collectAsState()
            if (silentWatch != null) {
                val sw = silentWatch!!
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFF1F162B)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("ULTRON • Silent Watcher", style = MaterialTheme.typography.titleSmall, color = androidx.compose.ui.graphics.Color(0xFFFFD54F))
                            Text(sw.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                        }
                        Spacer(Modifier.width(8.dp))
                        FilledTonalButton(onClick = {
                            viewModel.requestedMapSubTab.value = if (sw.type == "bus") 2 else 0
                            viewModel.requestedMapQuery.value = sw.query
                            AssistantNotificationListenerService.silentWatchFlow.value = null
                            onOpenMapsHub()
                        }) {
                            Text(if (sw.type == "bus") "בדוק קו" else "נווט")
                        }
                        Spacer(Modifier.width(4.dp))
                        FilledTonalButton(onClick = { AssistantNotificationListenerService.silentWatchFlow.value = null }) {
                            Text("×")
                        }
                    }
                }
            }

            // 0. Nearby Food & Kashrut Card (replaces God's Eye UI; security alerts run silently in background)
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFF14241A)),
                modifier = Modifier.fillMaxWidth().clickable { onOpenNearbyFood() }
            ) {
                Row(
                    modifier = Modifier.padding(14.dp).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.LocationOn, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF00E676))
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("אוכל קרוב וכשרות", style = MaterialTheme.typography.titleMedium, color = androidx.compose.ui.graphics.Color(0xFF00E676))
                            Text("חלבי / בשרי / כשרות סביבך + מסלול הליכה, וייז או 3 אוטובוסים", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    FilledTonalButton(onClick = onOpenNearbyFood) { Text("חפש") }
                }
            }

            // 1. Internal Zero-Ad Music Player Card
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("נגן מוזיקה פנימי (ללא פרסומות)", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(musicStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { musicStatus = InternalMusicPlayer.playShuffle(context) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Shuffle, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("ערבוב")
                        }
                        FilledTonalButton(onClick = { musicStatus = InternalMusicPlayer.next(context) }) {
                            Icon(Icons.Default.SkipNext, contentDescription = "הבא")
                        }
                        FilledTonalButton(onClick = { musicStatus = InternalMusicPlayer.pause(context) }) {
                            Icon(Icons.Default.Pause, contentDescription = "השהה")
                        }
                        FilledTonalButton(onClick = { onOpenMusicPlayer() }) {
                            Text("פתח נגן")
                        }
                    }
                }
            }

            // 3. Built-in & External Specialist App Tiles
            Text("אפליקציות וכלים", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                AppTileCard("גוגל החיצוני", "חיפוש מסך מלא", Icons.Default.Search, Modifier.weight(1f)) {
                    viewModel.sendMessage("פתח גוגל")
                }
                AppTileCard("מנהל קבצים", "קטגוריות ואחסון", Icons.Default.Folder, Modifier.weight(1f)) {
                    onOpenFileManager()
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                AppTileCard("מפות ותחבורה 3D", "וייז + אוטובוסים", Icons.Default.LocationOn, Modifier.weight(1f)) {
                    onOpenMapsHub()
                }
                AppTileCard("יוטיוב", "מסך מלא", Icons.Default.SmartDisplay, Modifier.weight(1f)) {
                    viewModel.sendMessage("פתח יוטיוב")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                AppTileCard("טיקטוק", "מסך מלא", Icons.Default.VideoLibrary, Modifier.weight(1f)) {
                    viewModel.sendMessage("פתח טיקטוק")
                }
                AppTileCard("Play Store", "חנות", Icons.Default.Shop, Modifier.weight(1f)) {
                    viewModel.sendMessage("פתח Google Play")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                AppTileCard("רדאר מצלמה (AR)", "תרגום/כשרות/זיהוי", Icons.Default.Search, Modifier.weight(1f)) {
                    arCameraLauncher.launch(null)
                }
                AppTileCard("תסתכל רגע", "ניתוח מסך בלחיצה", Icons.Default.Visibility, Modifier.weight(1f)) {
                    viewModel.sendMessage("תסתכל רגע על המסך שלי (capture_screen_visual / read_screen) ונתח או סכם בקצרה.")
                    onNavigateToChat()
                }
            }
            if (arVisionResult.isNotBlank()) {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Text(arVisionResult, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                AppTileCard("שירים חדשים", "מוזיקה↔יוטיוב", Icons.Default.MusicNote, Modifier.weight(1f)) {
                    viewModel.sendMessage("בדוק שירים חדשים")
                    onNavigateToChat()
                }
                AppTileCard("הגדרות טלפון", "מערכת", Icons.Default.Settings, Modifier.weight(1f)) {
                    viewModel.sendMessage("פתח הגדרות")
                }
            }
        }
    }
}

@Composable
private fun AppTileCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.height(78.dp),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
