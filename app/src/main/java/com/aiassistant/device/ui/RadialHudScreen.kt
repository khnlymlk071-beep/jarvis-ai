package com.aiassistant.device.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.aiassistant.device.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aiassistant.device.core.DiagnosticsHelper
import com.aiassistant.device.core.GeminiLiveService
import com.aiassistant.device.core.LiveArrival
import com.aiassistant.device.core.LiveState
import com.aiassistant.device.core.ExternalActionBrain
import com.aiassistant.device.core.JarvisFileEngine
import com.aiassistant.device.core.FileCategory
import com.aiassistant.device.core.LocalRouter
import com.aiassistant.device.core.MultiProviderClient
import com.aiassistant.device.core.NearbyStop
import com.aiassistant.device.core.NearbyFoodClient
import com.aiassistant.device.core.NewSongWatcher
import com.aiassistant.device.core.TransitClient
import com.aiassistant.device.data.AppConfig
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.aiassistant.device.service.JarvisAccessibilityService
import com.aiassistant.device.service.JarvisNotificationListener
import com.aiassistant.device.service.JarvisOverlayService
import com.aiassistant.device.service.JarvisWakeWordService
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

private enum class HudPanel { HOME, BUS, CMD, FOOD, FILES, SETTINGS }

private data class StopWithArrivals(
    val stop: NearbyStop,
    val arrivals: List<LiveArrival>
)

private data class GraphNode(val x: Float, val y: Float, val colorIdx: Int, val r: Float)

@Composable
fun RadialHudScreen(onAirToggle: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val cfg = remember { AppConfig(ctx) }

    val liveState by GeminiLiveService.state.collectAsState()
    val transcript by GeminiLiveService.transcript.collectAsState()
    val errorMsg by GeminiLiveService.errorMsg.collectAsState()

    var panel by remember { mutableStateOf(HudPanel.HOME) }
    var statusBanner by remember { mutableStateOf("") }
    val mapsVm = remember { AssistantViewModel(ctx) }
    val openFoodReq by NearbyFoodClient.openFoodPanelRequest.collectAsState()
    val openFileReq by JarvisFileEngine.openFilePanelRequest.collectAsState()
    val reqFileCat by JarvisFileEngine.requestedCategory.collectAsState()
    val reqFileQuery by JarvisFileEngine.requestedSearchQuery.collectAsState()
    LaunchedEffect(openFileReq) {
        if (openFileReq) {
            panel = HudPanel.FILES
            JarvisFileEngine.openFilePanelRequest.value = false
        }
    }
    LaunchedEffect(openFoodReq) {
        if (openFoodReq) {
            panel = HudPanel.FOOD
            NearbyFoodClient.openFoodPanelRequest.value = false
        }
    }

    val cyan = Color(0xFF22D3EE)
    val emerald = Color(0xFF34D399)
    val gold = Color(0xFFFFB74D)
    val glassBg = Color(0x700B1C2E)
    val glassBorder = Color(0x664DD0E1)

    val activeAccent = when (liveState) {
        LiveState.CONNECTING -> gold
        LiveState.LISTENING -> cyan
        LiveState.SPEAKING -> emerald
        LiveState.ERROR -> Color(0xFFFB7185)
        LiveState.IDLE -> cyan
    }

    // Deterministic glowing constellation nodes (matches design #2 background)
    val nodes = remember {
        listOf(
            GraphNode(0.10f, 0.14f, 0, 3.2f), GraphNode(0.28f, 0.08f, 1, 2.5f),
            GraphNode(0.76f, 0.10f, 1, 3.0f), GraphNode(0.90f, 0.18f, 2, 2.8f),
            GraphNode(0.84f, 0.28f, 0, 2.2f), GraphNode(0.14f, 0.26f, 2, 2.6f),
            GraphNode(0.06f, 0.42f, 1, 2.4f), GraphNode(0.94f, 0.44f, 0, 2.7f),
            GraphNode(0.16f, 0.64f, 1, 3.0f), GraphNode(0.32f, 0.72f, 0, 2.6f),
            GraphNode(0.70f, 0.68f, 2, 2.9f), GraphNode(0.88f, 0.62f, 1, 3.2f),
            GraphNode(0.22f, 0.84f, 0, 2.2f), GraphNode(0.56f, 0.80f, 1, 2.4f),
            GraphNode(0.82f, 0.82f, 0, 2.6f), GraphNode(0.46f, 0.12f, 2, 2.0f),
            GraphNode(0.60f, 0.76f, 0, 2.1f), GraphNode(0.12f, 0.76f, 2, 2.3f)
        )
    }

    val inf = rememberInfiniteTransition(label = "reactor")
    val spinSlow by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(26000, easing = LinearEasing)), label = "s1")
    val spinFast by inf.animateFloat(360f, 0f, infiniteRepeatable(tween(if (liveState == LiveState.IDLE) 16000 else 6500, easing = LinearEasing)), label = "s2")
    val pulse by inf.animateFloat(
        initialValue = 0.86f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(if (liveState == LiveState.IDLE) 2000 else 600, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse"
    )
    val wavePhase by inf.animateFloat(0f, 6.28318f, infiniteRepeatable(tween(if (liveState == LiveState.IDLE) 3600 else 1200, easing = LinearEasing)), label = "wave")

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF02060B))
        ) {
            // Photorealistic neural constellation galaxy background
            Image(
                painter = painterResource(id = R.drawable.jarvis_bg_constellation),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            // Subtle dark vignette for crisp RTL legibility
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color(0x55010408),
                                Color(0x22010408),
                                Color(0x66010408)
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Ultra-clean minimal header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "ג׳רוויס",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (panel != HudPanel.HOME) {
                        Text(
                            text = "חזרה",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(glassBg)
                                .border(1.dp, glassBorder, RoundedCornerShape(16.dp))
                                .clickable { panel = HudPanel.HOME }
                                .padding(horizontal = 14.dp, vertical = 5.dp)
                        )
                    } else {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GlassPillButton(
                                text = "קבצים",
                                accent = cyan,
                                secondary = gold,
                                height = 34.dp,
                                horizontalPad = 10.dp,
                                fontSize = 11.5f,
                                onClick = { panel = HudPanel.FILES },
                                icon = { FolderOutlineIcon(cyan, gold) }
                            )
                            GlassPillButton(
                                text = "אוכל קרוב",
                                accent = gold,
                                secondary = cyan,
                                height = 34.dp,
                                horizontalPad = 12.dp,
                                fontSize = 12f,
                                onClick = { panel = HudPanel.FOOD },
                                icon = { FoodOutlineIcon(cyan, gold) }
                            )
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color(0x881A3650), Color(0xAA071320), Color(0xCC030912))
                                        )
                                    )
                                    .border(
                                        1.1.dp,
                                        Brush.linearGradient(listOf(gold.copy(alpha = 0.85f), cyan.copy(alpha = 0.7f))),
                                        CircleShape
                                    )
                                    .clickable { panel = HudPanel.SETTINGS },
                                contentAlignment = Alignment.Center
                            ) {
                                GearOutlineIcon(gold, cyan)
                            }
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (panel) {
                        HudPanel.HOME -> {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                Spacer(modifier = Modifier.height(6.dp))

                                // Colossal Photorealistic Rotating Sapphire-Cyan & Molten-Gold Arc Reactor Core
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(320.dp)
                                        .clickable { GeminiLiveService.toggle(ctx) }
                                ) {
                                    // Subtle breathing outer energy aura matching live state
                                    Canvas(modifier = Modifier.fillMaxSize()) {
                                        val c = Offset(size.width / 2f, size.height / 2f)
                                        val r = size.minDimension / 2f
                                        drawCircle(
                                            brush = Brush.radialGradient(
                                                listOf(
                                                    activeAccent.copy(alpha = (if (liveState == LiveState.ERROR) 0.42f else 0.28f) * pulse),
                                                    gold.copy(alpha = 0.12f * pulse),
                                                    Color.Transparent
                                                ),
                                                center = c,
                                                radius = r
                                            ),
                                            radius = r,
                                            center = c
                                        )
                                    }

                                    // Real photorealistic 3D glass prism reactor spinning live
                                    Image(
                                        painter = painterResource(id = R.drawable.jarvis_reactor_core),
                                        contentDescription = "ג׳רוויס",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .size(310.dp)
                                            .graphicsLayer {
                                                rotationZ = spinSlow
                                                val s = if (liveState == LiveState.SPEAKING) 1.0f + (pulse - 0.86f) * 0.28f else 0.96f + (pulse - 0.86f) * 0.14f
                                                scaleX = s
                                                scaleY = s
                                            }
                                    )

                                    val stateLabel = when (liveState) {
                                        LiveState.CONNECTING -> "מתחבר..."
                                        LiveState.LISTENING -> "מקשיב"
                                        LiveState.SPEAKING -> "מדבר"
                                        LiveState.ERROR -> "נסה שוב"
                                        LiveState.IDLE -> ""
                                    }
                                    if (stateLabel.isNotBlank()) {
                                        Text(
                                            text = stateLabel,
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(Color(0x8802060B))
                                                .border(1.dp, activeAccent.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                        )
                                    }
                                }

                                // Show live transcript / error only when present
                                val liveText = when {
                                    errorMsg.isNotBlank() -> errorMsg
                                    transcript.isNotBlank() -> transcript
                                    statusBanner.isNotBlank() -> statusBanner
                                    else -> ""
                                }
                                if (liveText.isNotBlank()) {
                                    Text(
                                        text = liveText,
                                        color = Color(0xFFEAF3FF),
                                        fontSize = 13.sp,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 8.dp)
                                    )
                                }

                                // ONLY the two requested 3D frosted-glass capsule buttons (mockup style)
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
                                ) {
                                    GlassPillButton(
                                        text = "מפות ואוטובוסים",
                                        accent = cyan,
                                        secondary = gold,
                                        height = 54.dp,
                                        horizontalPad = 14.dp,
                                        fontSize = 13.5f,
                                        modifier = Modifier.weight(1f),
                                        onClick = { panel = HudPanel.BUS },
                                        icon = { BusOutlineIcon(cyan, gold) }
                                    )

                                    GlassPillButton(
                                        text = "פקודה או שאלה",
                                        accent = gold,
                                        secondary = cyan,
                                        height = 54.dp,
                                        horizontalPad = 14.dp,
                                        fontSize = 13.5f,
                                        modifier = Modifier.weight(1f),
                                        onClick = { panel = HudPanel.CMD },
                                        icon = { ChatOutlineIcon(cyan, gold) }
                                    )
                                }
                            }
                        }
                        HudPanel.BUS -> {
                            MapsTransitScreen(viewModel = mapsVm, onBack = { panel = HudPanel.HOME })
                        }
                        HudPanel.FOOD -> {
                            NearbyFoodPanel(
                                cyan = cyan,
                                gold = gold,
                                glassBg = glassBg,
                                glassBorder = glassBorder,
                                onNavigateInApp = { subTab, query ->
                                    mapsVm.requestedMapSubTab.value = subTab
                                    if (query.isNotBlank()) {
                                        mapsVm.requestedMapQuery.value = query
                                    }
                                    panel = HudPanel.BUS
                                }
                            )
                        }
                        HudPanel.FILES -> FileManagerScreen(
                            cyan = cyan,
                            gold = gold,
                            glassBg = glassBg,
                            glassBorder = glassBorder,
                            initialCategory = reqFileCat,
                            initialQuery = reqFileQuery
                        )
                        HudPanel.CMD -> CommandPanel(cfg, cyan, gold, glassBg, glassBorder) { reply -> statusBanner = reply }
                        HudPanel.SETTINGS -> SettingsPanel(cfg, cyan, gold, glassBg, onAirToggle)
                    }
                }

                // Bottom ultra-fine multi-layered harmonic voice waveform (tap to toggle live voice)
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clickable { GeminiLiveService.toggle(ctx) }
                ) {
                    val midY = size.height / 2f
                    val ampScale = if (liveState == LiveState.IDLE) 0.6f else 1.05f
                    val layers = listOf(
                        Triple(activeAccent.copy(alpha = 0.95f), 1.6f, 20f to 1.0f),
                        Triple(gold.copy(alpha = 0.88f), 1.3f, 15f to -1.2f),
                        Triple(emerald.copy(alpha = 0.55f), 1.0f, 24f to 0.7f),
                        Triple(cyan.copy(alpha = 0.42f), 0.9f, 11f to -0.8f)
                    )
                    val steps = 110
                    for ((col, strokeDp, freqPair) in layers) {
                        val (freq, dir) = freqPair
                        val path = Path()
                        for (i in 0..steps) {
                            val t = i.toFloat() / steps
                            val x = t * size.width
                            val env = sin(t * Math.PI).toFloat()
                            val envPow = env * env
                            val y = midY + sin(t * freq + wavePhase * dir).toFloat() * (size.height * 0.40f) * envPow * ampScale
                            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, color = col, style = Stroke(strokeDp.dp.toPx(), cap = StrokeCap.Round))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BusPanel(cyan: Color, gold: Color, glassBg: Color, glassBorder: Color) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var header by remember { mutableStateOf("מאתר תחנות קרובות וקווים בזמן אמת...") }
    var items by remember { mutableStateOf<List<StopWithArrivals>>(emptyList()) }

    fun loadAll() {
        loading = true
        header = "בודק מיקום ותחנות קרובות..."
        scope.launch {
            val loc = DiagnosticsHelper.getBestLastLocation(ctx)
            if (loc == null) {
                header = "אין נעילת GPS. הפעל מיקום במכשיר ונסה שוב."
                loading = false
                return@launch
            }
            val info = String.format(Locale.US, "±%d מ׳", loc.accuracy.toInt())
            val found = TransitClient.fetchNearbyStops(loc.latitude, loc.longitude)
            if (found.isEmpty()) {
                items = emptyList()
                header = "לא נמצאו תחנות פעילות באזור (דיוק $info)."
                loading = false
                return@launch
            }
            header = "טוען מספרי קווים וזמני הגעה (${found.size} תחנות • דיוק $info)..."
            val enriched = coroutineScope {
                found.map { st ->
                    async {
                        val arr = TransitClient.fetchLiveArrivals(st.code)
                        StopWithArrivals(st, arr)
                    }
                }.awaitAll()
            }
            items = enriched
            header = "נמצאו ${enriched.size} תחנות קרובות (דיוק $info)"
            loading = false
        }
    }

    LaunchedEffect(Unit) { loadAll() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 12.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Button(
            onClick = { if (!loading) loadAll() },
            colors = ButtonDefaults.buttonColors(containerColor = gold),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (loading) "מרענן קווים..." else "🔄 רענן תחנות ומספרי קווים",
                color = Color(0xFF0A1018),
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
        }

        Text(header, color = Color(0xFFB6D2EE), fontSize = 12.sp)

        items.forEachIndexed { idx, entry ->
            val st = entry.stop
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(glassBg, RoundedCornerShape(14.dp))
                    .border(1.dp, glassBorder, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${idx + 1}. ${st.name}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${st.distMeters} מ׳",
                        color = gold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text("תחנה ${st.code}", color = Color(0xFF9FB8D6), fontSize = 11.sp)

                if (entry.arrivals.isEmpty()) {
                    Text("אין כרגע אוטובוסים בזמן אמת לתחנה זו", color = Color(0xFF9FB8D6), fontSize = 12.sp)
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        entry.arrivals.take(8).forEach { a ->
                            val etaTxt = if (a.etaMinutes == 0) "עכשיו" else "${a.etaMinutes} דק׳"
                            Row(
                                modifier = Modifier
                                    .background(Color(0x99061322), RoundedCornerShape(10.dp))
                                    .border(1.dp, cyan.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("קו ${a.line}", color = cyan, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Text(etaTxt, color = Color.White, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandPanel(cfg: AppConfig, cyan: Color, gold: Color, glassBg: Color, glassBorder: Color, onResult: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("דוגמאות: ״תשאל את רז מתי הוא מגיע״ • ״תגיד לרז שאני בדרך״ • ״שלח לרז לילה טוב״ • ״מה שלחו לי״") }
    var busy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 12.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("ספק פעיל: ${cfg.textProvider} (${cfg.textModel})", color = gold, fontSize = 12.sp)
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("פקודה או שאלה") },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = cyan,
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White
            ),
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            onClick = {
                val cmd = input.trim()
                if (cmd.isBlank()) return@Button
                input = ""
                busy = true
                scope.launch {
                    val handled = ExternalActionBrain.tryHandle(ctx, cmd)
                    if (handled != null) {
                        output = handled
                        onResult(handled.take(140))
                        busy = false
                        return@launch
                    }
                    val ans = MultiProviderClient.ask(cfg, cmd)
                    output = ans
                    onResult(ans.take(120))
                    busy = false
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = cyan),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (busy) "חושב..." else "שלח", color = Color(0xFF061322), fontWeight = FontWeight.Bold)
        }
        Text(
            text = output,
            color = Color.White,
            fontSize = 14.sp,
            modifier = Modifier
                .fillMaxWidth()
                .background(glassBg, RoundedCornerShape(14.dp))
                .border(1.dp, glassBorder, RoundedCornerShape(14.dp))
                .padding(14.dp)
        )
    }
}

@Composable
private fun SettingsPanel(cfg: AppConfig, cyan: Color, gold: Color, glassBg: Color, onAirToggle: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    var gemKey by remember { mutableStateOf(cfg.geminiApiKey) }
    var liveModel by remember { mutableStateOf(cfg.liveModel) }
    var liveVoice by remember { mutableStateOf(cfg.liveVoice) }
    var provider by remember { mutableStateOf(cfg.textProvider) }
    var textModel by remember { mutableStateOf(cfg.textModel) }
    var groqKey by remember { mutableStateOf(cfg.groqApiKey) }
    var openaiKey by remember { mutableStateOf(cfg.openaiApiKey) }
    var orKey by remember { mutableStateOf(cfg.openrouterApiKey) }
    var preferSpk by remember { mutableStateOf(cfg.preferSpeaker) }
    var airOn by remember { mutableStateOf(cfg.airGesturesEnabled) }
    var autoReply by remember { mutableStateOf(cfg.autoReplyFriendsEnabled) }
    var ownerName by remember { mutableStateOf(cfg.ownerName) }
    var ownerEmail by remember { mutableStateOf(cfg.ownerEmail) }
    var songMsg by remember { mutableStateOf("") }
    val wakeStatus by JarvisWakeWordService.status.collectAsState()
    var wakeOn by remember { mutableStateOf(cfg.wakeWordEnabled) }
    val setScope = rememberCoroutineScope()
    var saved by remember { mutableStateOf("") }
    val notifReady = remember { mutableStateOf(JarvisNotificationListener.isEnabled(ctx)) }

    val providerLabels = listOf(
        "GEMINI" to "ג׳מיני",
        "GROQ" to "גרוק",
        "OPENROUTER" to "אופן-ראוטר",
        "OPENAI" to "צ׳אט-GPT"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 12.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val wakeStatus by JarvisWakeWordService.status.collectAsState()
        var wakeOn by remember { mutableStateOf(cfg.wakeWordEnabled) }
        Text("הגדרות ג׳רוויס 2.3", color = gold, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text("סטטוס האזנה רציפה: $wakeStatus", color = cyan, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("האזנה קולית קבועה (״ג׳רוויס״)", color = Color.White, fontSize = 12.sp)
            Switch(checked = wakeOn, onCheckedChange = {
                wakeOn = it
                cfg.wakeWordEnabled = it
                if (it) JarvisWakeWordService.start(ctx) else JarvisWakeWordService.stop(ctx)
            })
        }
        Button(
            onClick = {
                try {
                    val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${ctx.packageName}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(i)
                } catch (_: Throwable) {}
            },
            colors = ButtonDefaults.buttonColors(containerColor = gold),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("אפשר ריצה חופשית ברקע (ללא חיסכון סוללה)", color = Color(0xFF0A1018), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
        Button(
            onClick = {
                JarvisNotificationListener.openSettings(ctx)
                notifReady.value = JarvisNotificationListener.isEnabled(ctx)
            },
            colors = ButtonDefaults.buttonColors(containerColor = if (notifReady.value) Color(0xFF34D399) else cyan),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (notifReady.value) "✓ מענה שקט להתראות פעיל" else "הפעל מענה שקט להתראות (וואטסאפ / צ׳אט)",
                color = Color(0xFF061322),
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
        }
        OutlinedTextField(value = gemKey, onValueChange = { gemKey = it }, label = { Text("מפתח ג׳מיני (לשיחה חיה)") }, singleLine = true, colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = liveModel, onValueChange = { liveModel = it }, label = { Text("מודל קול חי") }, singleLine = true, colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = liveVoice, onValueChange = { liveVoice = it }, label = { Text("קול (Puck / Charon / Kore / Fenrir)") }, singleLine = true, colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())

        Text("ספק ראשי לתשובות טקסט:", color = Color(0xFFB6D2EE), fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            providerLabels.forEach { (code, label) ->
                val sel = provider == code
                Text(
                    text = label,
                    color = if (sel) Color(0xFF061322) else Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (sel) cyan else glassBg)
                        .clickable { provider = code }
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }
        }
        OutlinedTextField(value = textModel, onValueChange = { textModel = it }, label = { Text("שם מודל טקסט") }, singleLine = true, colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = groqKey, onValueChange = { groqKey = it }, label = { Text("מפתח Groq (חינמי, מהיר)") }, singleLine = true, colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = orKey, onValueChange = { orKey = it }, label = { Text("מפתח OpenRouter (חינמי)") }, singleLine = true, colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = openaiKey, onValueChange = { openaiKey = it }, label = { Text("מפתח OpenAI (אופציונלי)") }, singleLine = true, colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("העדף רמקול פנימי (כשהאוזניות כבויות)", color = Color.White, fontSize = 12.sp)
            Switch(checked = preferSpk, onCheckedChange = { preferSpk = it })
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("מחוות אוויר (חיישן קרבה)", color = Color.White, fontSize = 12.sp)
            Switch(checked = airOn, onCheckedChange = { airOn = it })
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("מענה אוטומטי לשאלות חברים בצ׳אט", color = Color.White, fontSize = 12.sp)
            Switch(checked = autoReply, onCheckedChange = { autoReply = it })
        }
        OutlinedTextField(value = ownerName, onValueChange = { ownerName = it }, label = { Text("השם שלך (למענה אוטומטי)") }, singleLine = true, colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = ownerEmail, onValueChange = { ownerEmail = it }, label = { Text("המייל שלך (כששואלים מה המייל)") }, singleLine = true, colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())
        Button(
            onClick = {
                songMsg = "סורק זמרים במכשיר ובודק ביוטיוב..."
                setScope.launch {
                    val rep = NewSongWatcher.checkForNewSongs(ctx)
                    songMsg = if (rep.artistCount == 0) {
                        "לא נמצאו שמות זמרים בקבצי המוזיקה במכשיר."
                    } else if (rep.newReleases.isEmpty()) {
                        "נסרקו ${rep.artistCount} זמרים — אין כרגע שיר חדש."
                    } else {
                        "נמצאו ${rep.newReleases.size} שירים חדשים: " + rep.newReleases.joinToString(", ") { "${it.first} — ${it.second}" }
                    }
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = cyan),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("🎵 בדוק שירים חדשים לזמרים שלי ביוטיוב", color = Color(0xFF061322), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
        if (songMsg.isNotBlank()) {
            Text(songMsg, color = Color(0xFFEAF3FF), fontSize = 12.sp)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("האזנה רציפה (״היי ג׳רוויס״)", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text("מצב: $wakeStatus", color = cyan, fontSize = 11.sp)
            }
            Switch(
                checked = wakeOn,
                onCheckedChange = { v ->
                    wakeOn = v
                    cfg.wakeWordEnabled = v
                    if (v) JarvisWakeWordService.start(ctx) else JarvisWakeWordService.stop(ctx)
                }
            )
        }
        Button(
            onClick = { JarvisAccessibilityService.openSettings(ctx) },
            colors = ButtonDefaults.buttonColors(containerColor = if (JarvisAccessibilityService.isEnabled(ctx)) Color(0xFF34D399) else cyan),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            val accOk = JarvisAccessibilityService.isEnabled(ctx)
            Text(
                if (accOk) "✓ שליטה באפליקציות (נגישות) פעילה" else "אפשר שליטה באפליקציות (נגישות — יוטיוב / ג׳מיני / טיקטוק)",
                color = Color(0xFF061322),
                fontWeight = FontWeight.Bold,
                fontSize = 11.5.sp
            )
        }
        Button(
            onClick = { JarvisFileEngine.openStorageAccessSettings(ctx) },
            colors = ButtonDefaults.buttonColors(containerColor = if (JarvisFileEngine.hasFullStorageAccess()) Color(0xFF34D399) else gold.copy(alpha = 0.85f)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            val fileOk = JarvisFileEngine.hasFullStorageAccess()
            Text(
                if (fileOk) "✓ גישה מלאה לקבצים (מנהל קבצים פנימי) פעילה" else "אפשר גישה לקבצים (למנהל הקבצים הפנימי)",
                color = Color(0xFF061322),
                fontWeight = FontWeight.Bold,
                fontSize = 11.5.sp
            )
        }
        Button(
            onClick = { JarvisOverlayService.openOverlayPermissionSettings(ctx) },
            colors = ButtonDefaults.buttonColors(containerColor = gold.copy(alpha = 0.85f)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            val ok = JarvisOverlayService.canDraw(ctx)
            Text(
                if (ok) "🗺 מפה צפה מעל אפליקציות: מאושר ✓" else "🗺 אפשר מפה צפה מעל אפליקציות",
                color = Color(0xFF061322),
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
        }
        Button(
            onClick = {
                cfg.geminiApiKey = gemKey
                cfg.liveModel = liveModel
                cfg.liveVoice = liveVoice
                cfg.textProvider = provider
                cfg.textModel = textModel
                cfg.groqApiKey = groqKey
                cfg.openaiApiKey = openaiKey
                cfg.openrouterApiKey = orKey
                cfg.preferSpeaker = preferSpk
                cfg.airGesturesEnabled = airOn
                cfg.autoReplyFriendsEnabled = autoReply
                cfg.ownerName = ownerName
                cfg.ownerEmail = ownerEmail
                onAirToggle(airOn)
                saved = "נשמר בהצלחה!"
            },
            colors = ButtonDefaults.buttonColors(containerColor = gold),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("שמור הגדרות", color = Color(0xFF0A1018), fontWeight = FontWeight.Bold)
        }
        if (saved.isNotBlank()) {
            Text(saved, color = Color(0xFF34D399), fontSize = 12.sp)
        }
    }
}


@Composable
private fun GlassPillButton(
    text: String,
    accent: Color,
    secondary: Color,
    height: androidx.compose.ui.unit.Dp,
    horizontalPad: androidx.compose.ui.unit.Dp,
    fontSize: Float,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    icon: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color(0x99204462),
                        Color(0xBB091928),
                        Color(0xDD040B14)
                    )
                )
            )
            .border(
                width = 1.2.dp,
                brush = Brush.linearGradient(
                    listOf(
                        accent.copy(alpha = 0.85f),
                        Color.White.copy(alpha = 0.35f),
                        secondary.copy(alpha = 0.8f)
                    )
                ),
                shape = shape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        // Inner glossy top glass reflection arc
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(height * 0.44f)
                .align(Alignment.TopCenter)
                .padding(horizontal = 10.dp, vertical = 2.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.16f), Color.Transparent)
                    )
                )
        )
        Row(
            modifier = Modifier.padding(horizontal = horizontalPad),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            icon()
            Text(
                text = text,
                color = Color(0xFFF3F8FF),
                fontSize = fontSize.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun BusOutlineIcon(cyan: Color, gold: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val grad = Brush.linearGradient(listOf(cyan, gold))
        val st = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
        drawRoundRect(
            brush = grad,
            topLeft = Offset(w * 0.08f, h * 0.22f),
            size = Size(w * 0.84f, h * 0.50f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            style = st
        )
        drawLine(grad, Offset(w * 0.14f, h * 0.46f), Offset(w * 0.86f, h * 0.46f), strokeWidth = 1.3.dp.toPx())
        drawCircle(cyan, radius = 2.1.dp.toPx(), center = Offset(w * 0.28f, h * 0.74f), style = st)
        drawCircle(gold, radius = 2.1.dp.toPx(), center = Offset(w * 0.72f, h * 0.74f), style = st)
    }
}

@Composable
private fun ChatOutlineIcon(cyan: Color, gold: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val st = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
        drawOval(
            color = cyan,
            topLeft = Offset(w * 0.08f, h * 0.16f),
            size = Size(w * 0.62f, h * 0.48f),
            style = st
        )
        drawOval(
            color = gold,
            topLeft = Offset(w * 0.34f, h * 0.36f),
            size = Size(w * 0.58f, h * 0.46f),
            style = st
        )
        drawCircle(cyan, radius = 1.1.dp.toPx(), center = Offset(w * 0.28f, h * 0.40f))
        drawCircle(cyan, radius = 1.1.dp.toPx(), center = Offset(w * 0.42f, h * 0.40f))
        drawCircle(gold, radius = 1.1.dp.toPx(), center = Offset(w * 0.58f, h * 0.59f))
    }
}

@Composable
private fun FoodOutlineIcon(cyan: Color, gold: Color) {
    Canvas(modifier = Modifier.size(16.dp)) {
        val w = size.width
        val h = size.height
        val st = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round)
        drawArc(
            color = gold,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.12f, h * 0.18f),
            size = Size(w * 0.76f, h * 0.52f),
            style = st
        )
        drawLine(cyan, Offset(w * 0.10f, h * 0.54f), Offset(w * 0.90f, h * 0.54f), strokeWidth = 1.4.dp.toPx(), cap = StrokeCap.Round)
        drawLine(gold, Offset(w * 0.16f, h * 0.74f), Offset(w * 0.84f, h * 0.74f), strokeWidth = 1.4.dp.toPx(), cap = StrokeCap.Round)
    }
}

@Composable
private fun GearOutlineIcon(gold: Color, cyan: Color) {
    Canvas(modifier = Modifier.size(19.dp)) {
        val c = Offset(size.width / 2f, size.height / 2f)
        val rOuter = size.minDimension * 0.44f
        val rInner = size.minDimension * 0.30f
        val st = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
        for (i in 0 until 8) {
            val ang = Math.toRadians(i * 45.0)
            drawLine(
                color = if (i % 2 == 0) gold else cyan,
                start = Offset(c.x + (rInner * cos(ang)).toFloat(), c.y + (rInner * sin(ang)).toFloat()),
                end = Offset(c.x + (rOuter * cos(ang)).toFloat(), c.y + (rOuter * sin(ang)).toFloat()),
                strokeWidth = 2.1.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
        drawCircle(Brush.linearGradient(listOf(gold, cyan)), radius = rInner, center = c, style = st)
        drawCircle(Color.White.copy(alpha = 0.85f), radius = size.minDimension * 0.11f, center = c, style = Stroke(1.3.dp.toPx()))
    }
}

@Composable
private fun FolderOutlineIcon(cyan: Color, gold: Color) {
    Canvas(modifier = Modifier.size(16.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
        val path = Path().apply {
            moveTo(w * 0.12f, h * 0.28f)
            lineTo(w * 0.42f, h * 0.28f)
            lineTo(w * 0.52f, h * 0.40f)
            lineTo(w * 0.88f, h * 0.40f)
            lineTo(w * 0.88f, h * 0.80f)
            lineTo(w * 0.12f, h * 0.80f)
            close()
        }
        drawPath(path, brush = Brush.linearGradient(listOf(cyan, gold)), style = stroke)
    }
}
