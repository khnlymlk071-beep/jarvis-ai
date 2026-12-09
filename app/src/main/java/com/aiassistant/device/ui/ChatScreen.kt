package com.aiassistant.device.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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

    Column(modifier = modifier.fillMaxSize()) {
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
                FilterChip(
                    selected = false,
                    onClick = { viewModel.triggerAgentCouncilNow() },
                    label = { Text("ישיבה") },
                    modifier = Modifier.padding(end = 4.dp)
                )
                FilterChip(
                    selected = false,
                    onClick = { viewModel.triggerMorningBriefing() },
                    label = { Text("תדרוך") },
                    modifier = Modifier.padding(end = 4.dp)
                )
                FilterChip(
                    selected = handsFree,
                    onClick = { viewModel.toggleHandsFreeMode() },
                    label = { Text(if (handsFree) "שיחה רציפה פעילה" else "שיחה רציפה") },
                    leadingIcon = { Icon(Icons.Default.GraphicEq, contentDescription = null) },
                    modifier = Modifier.padding(end = 4.dp)
                )
                IconButton(onClick = { showHistoryDialog = true }) {
                    Icon(Icons.Default.History, contentDescription = "שיחות אחרונות")
                }
                IconButton(onClick = { viewModel.startNewChat() }) {
                    Icon(Icons.Default.AddComment, contentDescription = "שיחה חדשה")
                }
            }
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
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
                label = { Text("לייב") }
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
        if (isRunning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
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
