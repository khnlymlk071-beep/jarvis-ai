package com.aiassistant.device.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: AssistantViewModel, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var assistantName by remember { mutableStateOf(viewModel.prefs.assistantName) }
    var apiKey by remember { mutableStateOf(viewModel.prefs.apiKey) }
    var oauthToken by remember { mutableStateOf(viewModel.prefs.googleOAuthToken) }
    var chatWebhooks by remember { mutableStateOf(viewModel.prefs.chatWebhooks) }
    var targetLinkSite by remember { mutableStateOf(viewModel.prefs.targetLinkSite) }
    var modelName by remember { mutableStateOf(viewModel.prefs.modelName) }
    var seniorModel by remember { mutableStateOf(viewModel.prefs.seniorAdvisorModel) }
    var liveModelName by remember { mutableStateOf(viewModel.prefs.liveModelName) }
    var liveVoiceName by remember { mutableStateOf(viewModel.prefs.liveVoiceName) }
    var useLiveVoice by remember { mutableStateOf(viewModel.prefs.useGeminiLiveVoice) }
    var ecoBattery by remember { mutableStateOf(viewModel.prefs.ecoBatteryMode) }
    var systemPrompt by remember { mutableStateOf(viewModel.prefs.systemPrompt) }
    var runScreenOff by remember { mutableStateOf(viewModel.prefs.runWhenScreenOff) }
    var floatingHud by remember { mutableStateOf(viewModel.prefs.floatingHudEnabled) }
    var morningBrief by remember { mutableStateOf(viewModel.prefs.morningBriefingEnabled) }
    var proactiveMode by remember { mutableStateOf(viewModel.prefs.proactiveInitiativeEnabled) }
    var autoReplyChat by remember { mutableStateOf(viewModel.prefs.autoReplyGoogleChatEnabled) }
    var confirmSensitive by remember { mutableStateOf(viewModel.prefs.requireConfirmationForSensitiveTools) }
    var autoSpeak by remember { mutableStateOf(viewModel.prefs.autoSpeakResponses) }
    var enforceVoiceprint by remember { mutableStateOf(viewModel.prefs.enforceSpeakerVerification) }
    var elevenKey by remember { mutableStateOf(viewModel.prefs.elevenLabsApiKey) }
    var elevenVoiceId by remember { mutableStateOf(viewModel.prefs.elevenLabsVoiceId) }
    var voicePitchStr by remember { mutableStateOf(viewModel.prefs.voicePitch.toString()) }
    var voiceStatus by remember {
        mutableStateOf(
            if (viewModel.voiceProfile.hasEnrolledVoice()) "טביעת קול רשומה במערכת" else "לא הוקלטה טביעת קול"
        )
    }
    var savedBanner by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(title = { Text("הגדרות J.A.R.V.I.S.") })

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            OutlinedTextField(
                value = assistantName,
                onValueChange = { assistantName = it },
                label = { Text("שם העוזר (למשל ג'ארוויס / אלפרד / מקס)") },
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("Gemini API Key (אפשר כמה מפתחות מופרדים בפסיק)") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = oauthToken,
                onValueChange = { oauthToken = it },
                label = { Text("Google OAuth Token (לחיבור Gmail / Drive / Tasks / Contacts)") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = chatWebhooks,
                onValueChange = { chatWebhooks = it },
                label = { Text("צ'אט שקט ברקע (שם=Webhook URL, שורה לכל חבר)") },
                placeholder = { Text("רז חדד=https://chat.googleapis.com/v1/spaces/...") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = targetLinkSite,
                onValueChange = { targetLinkSite = it },
                label = { Text("שם אתר/חיפוש בגוגל להדבקת קישור מיוטיוב") },
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = modelName,
                onValueChange = { modelName = it },
                label = { Text("מודל שיחה ומשימות מהיר (gemini-3.5-flash-lite)") },
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = liveModelName,
                onValueChange = { liveModelName = it },
                label = { Text("מודל Gemini Live לשיחה קולית בזמן אמת (gemini-3.8-live)") },
                modifier = Modifier.fillMaxWidth()
            )

            Text("קול גברי של Gemini Live:")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("Gacrux", "Enceladus", "Algieba", "Schedar", "Orus").forEach { v ->
                    FilterChip(
                        selected = liveVoiceName == v,
                        onClick = { liveVoiceName = v },
                        label = { Text(v) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("שיחה רציפה דרך Gemini Live (מהיר + קול טבעי)")
                Switch(checked = useLiveVoice, onCheckedChange = { useLiveVoice = it })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("מצב חיסכון חכם בסוללה (שידור קול רק בדיבור + כיבוי בשקט)")
                Switch(checked = ecoBattery, onCheckedChange = { ecoBattery = it })
            }

            OutlinedTextField(
                value = voicePitchStr,
                onValueChange = { voicePitchStr = it },
                label = { Text("גובה קול מקומי (Pitch: 0.85 רגוע ועמוק)") },
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = elevenKey,
                onValueChange = { elevenKey = it },
                label = { Text("ElevenLabs API Key (אופציונלי - לקול נוירלי טבעי)") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = elevenVoiceId,
                onValueChange = { elevenVoiceId = it },
                label = { Text("ElevenLabs Voice ID (אופציונלי)") },
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = seniorModel,
                onValueChange = { seniorModel = it },
                label = { Text("מודל יועץ בכיר להתייעצות (למשל gemini-3.8-flash)") },
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("חלון HUD צף מעל כל אפליקציה")
                Switch(checked = floatingHud, onCheckedChange = {
                    floatingHud = it
                    viewModel.setFloatingHud(it)
                })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("מענה אוטומטי ב-Google Chat כשאני לא זמין")
                Switch(checked = autoReplyChat, onCheckedChange = {
                    autoReplyChat = it
                    viewModel.prefs.autoReplyGoogleChatEnabled = it
                })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("יוזמה עצמאית מלאה (לומד סגנון ומציע/פועל לבד)")
                Switch(checked = proactiveMode, onCheckedChange = {
                    proactiveMode = it
                    viewModel.prefs.proactiveInitiativeEnabled = it
                })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("תדריך בוקר אוטומטי בניתוק מטען")
                Switch(checked = morningBrief, onCheckedChange = {
                    morningBrief = it
                    viewModel.prefs.morningBriefingEnabled = it
                })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("האזן ופעל גם כשהמסך כבוי / נעול (Foreground Service)")
                Switch(checked = runScreenOff, onCheckedChange = {
                    runScreenOff = it
                    viewModel.setScreenOffBackgroundService(it)
                })
            }

            OutlinedButton(
                onClick = {
                    voiceStatus = "מקליט 3.5 שניות — דבר עכשיו..."
                    scope.launch {
                        val res = viewModel.voiceProfile.enrollOwnerVoice()
                        voiceStatus = res.getOrElse { "שגיאה: ${it.message}" }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("הקלט טביעת קול אישית (3.5 שניות)")
            }
            Text(voiceStatus)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("הגב לעצמך בלבד (זיהוי טביעת קול אישית)")
                Switch(checked = enforceVoiceprint, onCheckedChange = { enforceVoiceprint = it })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("בקש אישור לפני פעולות רגישות (שיחות / SMS / Shell / APK / אימייל)")
                Switch(checked = confirmSensitive, onCheckedChange = { confirmSensitive = it })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("הקרא תשובות בקול (TTS)")
                Switch(checked = autoSpeak, onCheckedChange = { autoSpeak = it })
            }

            OutlinedTextField(
                value = systemPrompt,
                onValueChange = { systemPrompt = it },
                label = { Text("הנחיית מערכת (System Prompt)") },
                minLines = 4,
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = {
                    viewModel.prefs.assistantName = assistantName
                    viewModel.prefs.apiKey = apiKey
                    viewModel.prefs.googleOAuthToken = oauthToken
                    viewModel.prefs.chatWebhooks = chatWebhooks
                    viewModel.prefs.targetLinkSite = targetLinkSite
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) { viewModel.voiceManager.preWarmCommonPhrases() }
                    viewModel.prefs.modelName = modelName
                    viewModel.prefs.seniorAdvisorModel = seniorModel
                    viewModel.prefs.liveModelName = liveModelName
                    viewModel.prefs.liveVoiceName = liveVoiceName
                    viewModel.prefs.useGeminiLiveVoice = useLiveVoice
                    viewModel.prefs.ecoBatteryMode = ecoBattery
                    viewModel.prefs.systemPrompt = systemPrompt
                    viewModel.prefs.requireConfirmationForSensitiveTools = confirmSensitive
                    viewModel.prefs.autoSpeakResponses = autoSpeak
                    viewModel.prefs.enforceSpeakerVerification = enforceVoiceprint
                    viewModel.prefs.voicePitch = voicePitchStr.toFloatOrNull() ?: 0.86f
                    viewModel.prefs.elevenLabsApiKey = elevenKey
                    viewModel.prefs.elevenLabsVoiceId = elevenVoiceId
                    viewModel.setScreenOffBackgroundService(runScreenOff)
                    viewModel.prefs.backupToStorage()
                    savedBanner = true
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("שמור הגדרות")
            }

            if (savedBanner) {
                Text("ההגדרות נשמרו בהצלחה.")
            }
        }
    }
}
