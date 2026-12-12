package com.aiassistant.device.ui

import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.core.content.FileProvider
import com.aiassistant.device.tools.InternalMusicPlayer
import java.io.File

data class FmItem(val name: String, val path: String, val sizeBytes: Long, val isDir: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileManagerScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var currentTitle by remember { mutableStateOf("מנהל קבצים") }
    var searchQuery by remember { mutableStateOf("") }
    var activeCategory by remember { mutableStateOf<String?>(null) }
    var currentDir by remember { mutableStateOf<File?>(null) }
    var statusMsg by remember { mutableStateOf("") }

    val storageStats = remember { getInternalStorageStats() }
    val extStorageRoot = remember { findExternalSdRoot(context) }

    val items: List<FmItem> = remember(activeCategory, currentDir, searchQuery) {
        when {
            currentDir != null -> listDirectoryItems(currentDir!!, searchQuery)
            activeCategory == "downloads" -> listDirectoryItems(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), searchQuery)
            activeCategory == "documents" -> queryMediaOrDocs(context, "documents", searchQuery)
            activeCategory == "audio" -> queryMediaOrDocs(context, "audio", searchQuery)
            activeCategory == "images" -> queryMediaOrDocs(context, "images", searchQuery)
            activeCategory == "videos" -> queryMediaOrDocs(context, "videos", searchQuery)
            activeCategory == "apks" -> queryMediaOrDocs(context, "apks", searchQuery)
            searchQuery.isNotBlank() -> listDirectoryItems(Environment.getExternalStorageDirectory(), searchQuery)
            else -> emptyList()
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(currentTitle) },
                navigationIcon = {
                    IconButton(onClick = {
                        when {
                            currentDir != null && currentDir != Environment.getExternalStorageDirectory() && currentDir?.parentFile != null -> {
                                currentDir = currentDir?.parentFile
                                currentTitle = currentDir?.name ?: "אחסון"
                            }
                            activeCategory != null || currentDir != null -> {
                                activeCategory = null
                                currentDir = null
                                currentTitle = "מנהל קבצים"
                                statusMsg = ""
                            }
                            else -> onBack()
                        }
                    }) {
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
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("חפש קובץ, שיר, תמונה או APK...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            if (activeCategory == null && currentDir == null && searchQuery.isBlank()) {
                // Storage Progress Bar Card
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("אחסון פנימי: ${storageStats.first} / ${storageStats.second} בשימוש", style = MaterialTheme.typography.titleSmall)
                        LinearProgressIndicator(
                            progress = { storageStats.third },
                            modifier = Modifier.fillMaxWidth().height(8.dp)
                        )
                    }
                }

                // 8 Categories Grid
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    FmCategoryCard("הורדות", Icons.Default.Download, Modifier.weight(1f)) {
                        activeCategory = "downloads"; currentTitle = "הורדות"
                    }
                    FmCategoryCard("מסמכים", Icons.Default.Description, Modifier.weight(1f)) {
                        activeCategory = "documents"; currentTitle = "מסמכים"
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    FmCategoryCard("שירים", Icons.Default.MusicNote, Modifier.weight(1f)) {
                        activeCategory = "audio"; currentTitle = "שירים"
                    }
                    FmCategoryCard("תמונות", Icons.Default.Image, Modifier.weight(1f)) {
                        activeCategory = "images"; currentTitle = "תמונות"
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    FmCategoryCard("סרטונים", Icons.Default.Movie, Modifier.weight(1f)) {
                        activeCategory = "videos"; currentTitle = "סרטונים"
                    }
                    FmCategoryCard("אפליקציות (APK)", Icons.Default.Android, Modifier.weight(1f)) {
                        activeCategory = "apks"; currentTitle = "קבצי APK"
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    FmCategoryCard("אחסון פנימי", Icons.Default.PhoneAndroid, Modifier.weight(1f)) {
                        currentDir = Environment.getExternalStorageDirectory(); currentTitle = "אחסון פנימי"
                    }
                    FmCategoryCard(if (extStorageRoot != null) "אחסון חיצוני" else "חיצוני (לא מחובר)", Icons.Default.SdStorage, Modifier.weight(1f)) {
                        if (extStorageRoot != null) {
                            currentDir = extStorageRoot; currentTitle = "אחסון חיצוני"
                        } else {
                            statusMsg = "לא זוהה כרטיס זיכרון חיצוני מחובר."
                        }
                    }
                }
            } else {
                if (statusMsg.isNotBlank()) {
                    Text(statusMsg, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                }
                if (items.isEmpty()) {
                    Text("לא נמצאו קבצים בקטגוריה זו.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    items.forEach { item ->
                        Card(
                            onClick = {
                                if (item.isDir) {
                                    currentDir = File(item.path)
                                    currentTitle = item.name
                                } else if (activeCategory == "audio" || item.name.endsWith(".mp3", true) || item.name.endsWith(".wav", true) || item.name.endsWith(".m4a", true)) {
                                    statusMsg = InternalMusicPlayer.playShuffle(context, item.name.substringBeforeLast("."))
                                } else {
                                    openFileExternally(context, File(item.path))
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    if (item.isDir) Icons.Default.Folder else Icons.Default.Description,
                                    contentDescription = null,
                                    tint = if (item.isDir) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.name, maxLines = 1, style = MaterialTheme.typography.titleSmall)
                                    if (!item.isDir) {
                                        Text(formatSize(item.sizeBytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (statusMsg.isNotBlank() && activeCategory == null && currentDir == null) {
                Text(statusMsg, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun FmCategoryCard(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.height(74.dp),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleSmall)
        }
    }
}

private fun getInternalStorageStats(): Triple<String, String, Float> {
    return try {
        val stat = StatFs(Environment.getExternalStorageDirectory().path)
        val total = stat.totalBytes.toDouble()
        val free = stat.availableBytes.toDouble()
        val used = total - free
        val usedGb = "%.1f GB".format(used / (1024.0 * 1024.0 * 1024.0))
        val totalGb = "%.1f GB".format(total / (1024.0 * 1024.0 * 1024.0))
        val ratio = (used / total).toFloat().coerceIn(0f, 1f)
        Triple(usedGb, totalGb, ratio)
    } catch (_: Throwable) {
        Triple("0 GB", "0 GB", 0f)
    }
}

private fun findExternalSdRoot(context: Context): File? {
    val dirs = context.getExternalFilesDirs(null)
    if (dirs.size > 1 && dirs[1] != null) {
        val p = dirs[1].absolutePath
        val idx = p.indexOf("/Android/")
        if (idx > 0) return File(p.substring(0, idx))
    }
    return null
}

private fun listDirectoryItems(dir: File, query: String): List<FmItem> {
    if (!dir.exists() || !dir.isDirectory) return emptyList()
    val files = dir.listFiles() ?: return emptyList()
    return files
        .filter { query.isBlank() || it.name.contains(query, ignoreCase = true) }
        .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
        .take(80)
        .map { FmItem(it.name, it.absolutePath, if (it.isFile) it.length() else 0L, it.isDirectory) }
}

private fun queryMediaOrDocs(context: Context, kind: String, query: String): List<FmItem> {
    val out = mutableListOf<FmItem>()
    try {
        val uri = when (kind) {
            "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            "images" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            "videos" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Files.getContentUri("external")
        }
        val proj = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE)
        context.contentResolver.query(uri, proj, null, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
            val nCol = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val pCol = c.getColumnIndex(MediaStore.MediaColumns.DATA)
            val sCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
            while (c.moveToNext() && out.size < 80) {
                val path = if (pCol >= 0) c.getString(pCol).orEmpty() else ""
                val name = (if (nCol >= 0) c.getString(nCol) else null) ?: File(path).name
                val size = if (sCol >= 0) c.getLong(sCol) else 0L
                if (path.isBlank()) continue
                if (query.isNotBlank() && !name.contains(query, true)) continue
                val low = name.lowercase()
                val match = when (kind) {
                    "documents" -> low.endsWith(".pdf") || low.endsWith(".doc") || low.endsWith(".docx") || low.endsWith(".txt") || low.endsWith(".xlsx") || low.endsWith(".zip")
                    "apks" -> low.endsWith(".apk")
                    else -> true
                }
                if (match) out.add(FmItem(name, path, size, false))
            }
        }
    } catch (_: Throwable) {}
    return out
}

private fun formatSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    }
}

private fun openFileExternally(context: Context, file: File) {
    try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = context.contentResolver.getType(uri) ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Throwable) {}
}
