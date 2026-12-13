package com.aiassistant.device.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aiassistant.device.data.ChatMessage
import com.aiassistant.device.data.MessageRole

@Composable
fun JarvisHolographicCore(
    isListening: Boolean,
    isRunning: Boolean,
    handsFree: Boolean,
    onCoreClick: () -> Unit,
    onPredictiveClick: (String) -> Unit = {},
    humorPct: Int = 75
) {
    val inf = androidx.compose.animation.core.rememberInfiniteTransition(label = "jarvis_hud")
    val rotOuter by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(
                durationMillis = if (isListening || isRunning) 3200 else 12000,
                easing = androidx.compose.animation.core.LinearEasing
            )
        ),
        label = "rotOuter"
    )
    val rotInner by inf.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(
                durationMillis = if (isListening || isRunning) 2400 else 8000,
                easing = androidx.compose.animation.core.LinearEasing
            )
        ),
        label = "rotInner"
    )
    val pulse by inf.animateFloat(
        initialValue = 0.78f,
        targetValue = 1.0f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(if (isListening) 550 else 1400),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val wave by inf.animateFloat(
        initialValue = 0f,
        targetValue = 6.28318f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(900, easing = androidx.compose.animation.core.LinearEasing)
        ),
        label = "wave"
    )

    val ctx = androidx.compose.ui.platform.LocalContext.current
    var batteryPct by remember { mutableStateOf(100) }
    var isCharging by remember { mutableStateOf(false) }
    var isOnline by remember { mutableStateOf(true) }
    var timeStr by remember { mutableStateOf("") }
    var bootPhase by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(1400L)
        bootPhase = false
    }
    LaunchedEffect(Unit) {
        while (true) {
            try {
                val bm = ctx.getSystemService(android.content.Context.BATTERY_SERVICE) as android.os.BatteryManager
                batteryPct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
                isCharging = bm.isCharging
                val cm = ctx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                isOnline = caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                timeStr = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
            } catch (_: Throwable) {}
            kotlinx.coroutines.delay(10_000L)
        }
    }

    val isHotrod = remember(isRunning, isListening, timeStr) {
        try { com.aiassistant.device.data.PreferencesManager(ctx).hotrodTheme } catch (_: Throwable) { false }
    }
    val accActive = remember(timeStr, isRunning) {
        com.aiassistant.device.service.AssistantAccessibilityService.instance != null
    }
    val isAlertState = (batteryPct in 1..15 && !isCharging) || !isOnline
    val cyan = when {
        isAlertState -> androidx.compose.ui.graphics.Color(0xFFFF9800)
        isHotrod -> androidx.compose.ui.graphics.Color(0xFFFFD54F)
        else -> androidx.compose.ui.graphics.Color(0xFF00E5FF)
    }
    val electric = when {
        isAlertState -> androidx.compose.ui.graphics.Color(0xFFFF5722)
        isHotrod -> androidx.compose.ui.graphics.Color(0xFFFF3D00)
        else -> androidx.compose.ui.graphics.Color(0xFF2979FF)
    }
    val statusText = when {
        bootPhase -> "מכייל מערכת HUD... אונליין, אדוני"
        isListening -> "מאזין לקולך..."
        isRunning -> "מעבד פקודה..."
        !isOnline -> "אזהרת מערכת // אין חיבור רשת"
        batteryPct in 1..15 && !isCharging -> "אזהרת אנרגיה // סוללה ${batteryPct}%"
        handsFree -> "מצב מעבדה // שיחה רציפה פעילה"
        else -> "J.A.R.V.I.S. // מערכת מוכנה"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(
                    listOf(
                        androidx.compose.ui.graphics.Color(0xFF050D1F),
                        androidx.compose.ui.graphics.Color(0xFF091B3A),
                        androidx.compose.ui.graphics.Color(0xFF050D1F)
                    )
                ),
                androidx.compose.foundation.shape.RoundedCornerShape(18.dp)
            )
            .border(
                1.dp,
                cyan.copy(alpha = if (isListening || isRunning) 0.85f else 0.35f),
                androidx.compose.foundation.shape.RoundedCornerShape(18.dp)
            )
            .clickable { onCoreClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        androidx.compose.foundation.Canvas(modifier = Modifier.size(92.dp)) {
            val c = center
            val rOuter = size.minDimension * 0.46f
            val rMid = size.minDimension * 0.35f
            val rInner = size.minDimension * 0.25f
            val rCore = size.minDimension * 0.16f * pulse

            drawCircle(
                brush = androidx.compose.ui.graphics.Brush.radialGradient(
                    colors = listOf(cyan.copy(alpha = 0.65f * pulse), electric.copy(alpha = 0.24f), androidx.compose.ui.graphics.Color.Transparent),
                    center = c,
                    radius = size.minDimension * 0.58f
                ),
                radius = size.minDimension * 0.58f,
                center = c
            )

            val outerSize = androidx.compose.ui.geometry.Size(rOuter * 2, rOuter * 2)
            val outerTopLeft = androidx.compose.ui.geometry.Offset(c.x - rOuter, c.y - rOuter)
            for (seg in 0 until 6) {
                drawArc(
                    color = cyan.copy(alpha = 0.95f),
                    startAngle = rotOuter + seg * 60f,
                    sweepAngle = 38f,
                    useCenter = false,
                    topLeft = outerTopLeft,
                    size = outerSize,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 4.0f)
                )
            }

            val midSize = androidx.compose.ui.geometry.Size(rMid * 2, rMid * 2)
            val midTopLeft = androidx.compose.ui.geometry.Offset(c.x - rMid, c.y - rMid)
            for (seg in 0 until 8) {
                drawArc(
                    color = electric.copy(alpha = 0.95f),
                    startAngle = rotInner + seg * 45f,
                    sweepAngle = 24f,
                    useCenter = false,
                    topLeft = midTopLeft,
                    size = midSize,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.0f)
                )
            }

            val innerSize = androidx.compose.ui.geometry.Size(rInner * 2, rInner * 2)
            val innerTopLeft = androidx.compose.ui.geometry.Offset(c.x - rInner, c.y - rInner)
            for (seg in 0 until 3) {
                drawArc(
                    color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.75f),
                    startAngle = rotOuter * 1.5f + seg * 120f,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = innerTopLeft,
                    size = innerSize,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.0f)
                )
            }

            drawCircle(
                color = cyan.copy(alpha = 0.95f),
                radius = rCore,
                center = c
            )
            drawCircle(
                color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.95f),
                radius = rCore * 0.52f,
                center = c
            )
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = "BAT ${batteryPct}%${if (isCharging) "+" else ""} | ${if (isOnline) "NET" else "OFF"} | ${if (accActive) "ACC" else "NO-ACC"} | $timeStr",
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                style = MaterialTheme.typography.labelSmall,
                color = cyan.copy(alpha = 0.8f)
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.titleSmall,
                color = cyan,
                fontWeight = FontWeight.Bold
            )
            val hourNow = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            val (predLabel, predCmd) = when (hourNow) {
                in 6..10 -> "⚡ חזוי: פרוטוקול יציאה" to "פרוטוקול יציאה"
                in 11..17 -> "⚡ חזוי: התראות דחופות" to "סרוק התראות דחופות"
                else -> "⚡ חזוי: דוח מערכת" to "דוח נזקים"
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                androidx.compose.material3.Surface(
                    color = cyan.copy(alpha = 0.10f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.clickable { onPredictiveClick("בדיקת מערכת") }
                ) {
                    Text(
                        text = "🛡️ סריקה • HMR $humorPct%",
                        style = MaterialTheme.typography.labelSmall,
                        color = cyan,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
                androidx.compose.material3.Surface(
                    color = cyan.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.clickable { onPredictiveClick(predCmd) }
                ) {
                    Text(
                        text = predLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = cyan,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxWidth().height(16.dp)) {
                val bars = 18
                val step = size.width / bars
                for (i in 0 until bars) {
                    val amp = if (isListening || isRunning) {
                        0.25f + 0.75f * kotlin.math.abs(kotlin.math.sin(wave + i * 0.55f)).toFloat()
                    } else {
                        0.18f + 0.16f * kotlin.math.abs(kotlin.math.sin(wave * 0.5f + i * 0.4f)).toFloat()
                    }
                    val bh = size.height * amp
                    drawLine(
                        color = if (i % 2 == 0) cyan.copy(alpha = 0.85f) else electric.copy(alpha = 0.75f),
                        start = androidx.compose.ui.geometry.Offset(i * step + step * 0.3f, (size.height - bh) / 2f),
                        end = androidx.compose.ui.geometry.Offset(i * step + step * 0.3f, (size.height + bh) / 2f),
                        strokeWidth = 3f
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(viewModel: AssistantViewModel, modifier: Modifier = Modifier) {
    val messages by viewModel.messages.collectAsState()
    val isRunning by viewModel.isRunning.collectAsState()
    val liveStatus by viewModel.liveStatus.collectAsState()
    val isListening by viewModel.isListening.collectAsState()
    val handsFree by viewModel.handsFreeMode.collectAsState()
    val chatMode by viewModel.chatMode.collectAsState()
    val pendingConfirmation by viewModel.pendingConfirmation.collectAsState()
    val dictation by viewModel.dictationText.collectAsState()
    var inputText by remember { mutableStateOf("") }
    var showHistoryDialog by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(dictation) {
        if (dictation.isNotEmpty()) inputText = dictation
    }

    pendingConfirmation?.let { pending ->
        AlertDialog(
            onDismissRequest = { viewModel.resolveConfirmation(false) },
            title = { Text("אישור פעולת מכשיר") },
            text = {
                Column {
                    Text(pending.description, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        pending.argumentsJson,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.resolveConfirmation(true) }) {
                    Text("אשר ביצוע")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.resolveConfirmation(false) }) {
                    Text("דחה")
                }
            }
        )
    }

    if (showHistoryDialog) {
        val sessions = viewModel.getRecentChatSessions()
        AlertDialog(
            onDismissRequest = { showHistoryDialog = false },
            title = { Text("שיחות אחרונות") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        viewModel.startNewChat()
                        showHistoryDialog = false
                    }) {
                        Text("+ התחל שיחה חדשה", color = MaterialTheme.colorScheme.primary)
                    }
                    if (sessions.isEmpty()) {
                        Text("אין עדיין שיחות שמורות.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        sessions.take(10).forEach { (sid, stitle, stime) ->
                            TextButton(onClick = {
                                viewModel.loadChatSession(sid)
                                showHistoryDialog = false
                            }) {
                                Text("$stitle ($stime)", maxLines = 1)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHistoryDialog = false }) { Text("סגור") }
            }
        )
    }

    Column(modifier = modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF030814))) {
        TopAppBar(
            title = {
                Column {
                    Text(viewModel.prefs.assistantName)
                    if (isListening) {
                        Text(
                            text = "מאזין לקולך...",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            actions = {
                Text(
                    "v71",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 12.dp)
                )
            }
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = chatMode == 0,
                onClick = { viewModel.setChatMode(0) },
                label = { Text("מהיר") }
            )
            FilterChip(
                selected = chatMode == 1,
                onClick = { viewModel.setChatMode(1) },
                label = { Text("חשיבה / משימה") }
            )
            FilterChip(
                selected = chatMode == 2 || handsFree,
                onClick = { viewModel.setChatMode(if (chatMode == 2) 0 else 2) },
                label = { Text("מעבדה (רציף)") }
            )
            FilterChip(
                selected = false,
                onClick = { viewModel.triggerMorningBriefing() },
                label = { Text("תדרוך") }
            )
        }
        if (!liveStatus.isNullOrBlank()) {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(liveStatus.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        JarvisHolographicCore(
            isListening = isListening,
            isRunning = isRunning,
            handsFree = handsFree,
            onCoreClick = {
                if (isListening) viewModel.stopGeneration() else viewModel.startVoiceInputOnce()
            },
            onPredictiveClick = { cmd -> viewModel.sendMessage(cmd) },
            humorPct = viewModel.prefs.humorLevel
        )

        if (isRunning) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = androidx.compose.ui.graphics.Color(0xFF00E5FF)
            )
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                MessageBubble(msg)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { viewModel.startVoiceInputOnce() }) {
                Icon(
                    Icons.Default.Mic,
                    contentDescription = "קלט קולי",
                    tint = if (isListening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }

            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("דבר או כתוב ל-J.A.R.V.I.S...") },
                maxLines = 4
            )

            if (isRunning || handsFree) {
                IconButton(onClick = { viewModel.stopGeneration() }) {
                    Icon(Icons.Default.Stop, contentDescription = "עצור")
                }
            }
            if (!isRunning) {
                IconButton(onClick = {
                    if (inputText.isNotBlank()) {
                        viewModel.sendMessage(inputText)
                        inputText = ""
                    }
                }) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "שלח")
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(msg: ChatMessage) {
    when (msg.role) {
        MessageRole.TOOL_LOG -> {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (msg.isError)
                        MaterialTheme.colorScheme.errorContainer
                    else
                        MaterialTheme.colorScheme.surfaceVariant
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                        Text(
                            text = "כלי: ${msg.toolName}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = msg.text.take(400),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        MessageRole.USER -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.widthIn(max = 300.dp)
                ) {
                    Text(
                        text = msg.text,
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }

        MessageRole.ASSISTANT -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (msg.isError)
                        MaterialTheme.colorScheme.errorContainer
                    else
                        MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.widthIn(max = 320.dp)
                ) {
                    Text(
                        text = msg.text,
                        modifier = Modifier.padding(12.dp),
                        color = if (msg.isError)
                            MaterialTheme.colorScheme.onErrorContainer
                        else
                            MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }
    }
}
