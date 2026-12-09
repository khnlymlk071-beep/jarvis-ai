package com.aiassistant.device.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.aiassistant.device.service.AssistantAccessibilityService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var refreshKey by remember { mutableIntStateOf(0) }

    val runtimePermissions = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.CALL_PHONE)
        add(Manifest.permission.READ_CALL_LOG)
        add(Manifest.permission.READ_CONTACTS)
        add(Manifest.permission.READ_CALENDAR)
        add(Manifest.permission.WRITE_CALENDAR)
        add(Manifest.permission.READ_SMS)
        add(Manifest.permission.SEND_SMS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    val multiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshKey++
    }

    val accessibilityEnabled = AssistantAccessibilityService.instance != null
    val notificationListenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(context)
        .contains(context.packageName)
    val allFilesGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else true
    val writeSettingsGranted = Settings.System.canWrite(context)
    val installPackagesGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.packageManager.canRequestPackageInstalls()
    } else true
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val batteryIgnored = pm.isIgnoringBatteryOptimizations(context.packageName)
    val overlayGranted = Settings.canDrawOverlays(context)

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(title = { Text("הרשאות, רקע ועוזר ברירת מחדל") })

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                PermissionCard(
                    title = "הגדר כעוזר ברירת מחדל של המכשיר",
                    granted = false,
                    actionLabel = "פתח הגדרות",
                    onAction = {
                        context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                    }
                )
            }

            item {
                PermissionCard(
                    title = "חלון HUD צף מעל כל אפליקציה",
                    granted = overlayGranted,
                    onAction = {
                        val uri = Uri.parse("package:${context.packageName}")
                        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
                    }
                )
            }

            item {
                PermissionCard(
                    title = "פטור מאופטימיזציית סוללה (כדי שיעבוד כשהמסך כבוי)",
                    granted = batteryIgnored,
                    onAction = {
                        val intent = Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${context.packageName}")
                        )
                        context.startActivity(intent)
                    }
                )
            }

            item(key = refreshKey) {
                PermissionCard(
                    title = "הרשאות ליבה (מיקרופון, מצלמה, מיקום, שיחות, יומן שיחות, אנשי קשר, יומן, SMS, התראות)",
                    granted = runtimePermissions.all {
                        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
                    },
                    onAction = { multiLauncher.launch(runtimePermissions) }
                )
            }

            item {
                PermissionCard(
                    title = "שירות נגישות (שליטה במסך, לחיצות, גלילה והקלדה)",
                    granted = accessibilityEnabled,
                    onAction = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                )
            }

            item {
                PermissionCard(
                    title = "גישה להתראות נכנסות (WhatsApp, מיילים, התראות)",
                    granted = notificationListenerEnabled,
                    onAction = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                )
            }

            item {
                PermissionCard(
                    title = "התקנת אפליקציות (APK)",
                    granted = installPackagesGranted,
                    onAction = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            val uri = Uri.parse("package:${context.packageName}")
                            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, uri))
                        }
                    }
                )
            }

            item {
                PermissionCard(
                    title = "גישה מלאה לקבצים ותיקיות",
                    granted = allFilesGranted,
                    onAction = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val uri = Uri.parse("package:${context.packageName}")
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri)
                            )
                        }
                    }
                )
            }

            item {
                PermissionCard(
                    title = "שינוי הגדרות מערכת (בהירות מסך)",
                    granted = writeSettingsGranted,
                    onAction = {
                        val uri = Uri.parse("package:${context.packageName}")
                        context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, uri))
                    }
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(
    title: String,
    granted: Boolean,
    actionLabel: String? = null,
    onAction: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (actionLabel == null) {
                    Text(
                        text = if (granted) "מאושר" else "דורש הפעלה",
                        color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            Button(onClick = onAction) {
                Text(actionLabel ?: if (granted) "בדוק" else "אשר")
            }
        }
    }
}
