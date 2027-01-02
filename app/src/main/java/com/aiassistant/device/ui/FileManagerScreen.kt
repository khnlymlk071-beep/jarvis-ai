package com.aiassistant.device.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aiassistant.device.core.FileCategory
import com.aiassistant.device.core.JarvisFileEngine
import com.aiassistant.device.core.JarvisFileItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun FileManagerScreen(
    cyan: Color,
    gold: Color,
    glassBg: Color,
    glassBorder: Color,
    initialCategory: FileCategory = FileCategory.ALL,
    initialQuery: String = ""
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var hasAccess by remember { mutableStateOf(JarvisFileEngine.hasFullStorageAccess()) }
    var selectedCat by remember { mutableStateOf(initialCategory) }
    var query by remember { mutableStateOf(initialQuery) }
    var currentDir by remember { mutableStateOf(JarvisFileEngine.getRootDir()) }
    var browsingFolder by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var items by remember { mutableStateOf<List<JarvisFileItem>>(emptyList()) }
    var previewItem by remember { mutableStateOf<JarvisFileItem?>(null) }
    var confirmDelete by remember { mutableStateOf<JarvisFileItem?>(null) }
    var statusText by remember { mutableStateOf("") }

    val stats = remember(hasAccess, items.size) { JarvisFileEngine.getStorageStats() }

    fun reload() {
        hasAccess = JarvisFileEngine.hasFullStorageAccess()
        if (!hasAccess) {
            items = emptyList()
            return
        }
        loading = true
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                if (browsingFolder && query.isBlank()) {
                    JarvisFileEngine.listDirectory(currentDir)
                } else {
                    JarvisFileEngine.searchFiles(query = query, category = selectedCat)
                }
            }
            items = found
            loading = false
        }
    }

    LaunchedEffect(selectedCat, query, currentDir, browsingFolder) {
        reload()
    }

    LaunchedEffect(initialCategory, initialQuery) {
        if (initialQuery.isNotBlank() || initialCategory != FileCategory.ALL) {
            selectedCat = initialCategory
            query = initialQuery
            browsingFolder = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Holographic Storage Dashboard Card
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xAA0A2034), Color(0xBB05101D))
                        )
                    )
                    .border(
                        1.dp,
                        Brush.linearGradient(listOf(cyan.copy(alpha = 0.7f), gold.copy(alpha = 0.55f))),
                        RoundedCornerShape(18.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "מנהל קבצים • ליבת ג׳רוויס",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "תפוס: ${JarvisFileEngine.formatSize(stats.usedBytes)} מתוך ${JarvisFileEngine.formatSize(stats.totalBytes)}",
                        color = Color(0xFFB6D2EE),
                        fontSize = 11.sp
                    )
                    Text(
                        text = "פנוי: ${JarvisFileEngine.formatSize(stats.freeBytes)}",
                        color = gold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Box(modifier = Modifier.size(54.dp), contentAlignment = Alignment.Center) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val stroke = 5.dp.toPx()
                        val pad = stroke / 2f
                        drawArc(
                            color = Color(0x334DD0E1),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(pad, pad),
                            size = Size(size.width - stroke, size.height - stroke),
                            style = Stroke(stroke, cap = StrokeCap.Round)
                        )
                        drawArc(
                            brush = Brush.sweepGradient(listOf(cyan, gold, cyan)),
                            startAngle = -90f,
                            sweepAngle = stats.usedFraction * 360f,
                            useCenter = false,
                            topLeft = Offset(pad, pad),
                            size = Size(size.width - stroke, size.height - stroke),
                            style = Stroke(stroke, cap = StrokeCap.Round)
                        )
                    }
                    Text(
                        text = "${(stats.usedFraction * 100).toInt()}%",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (!hasAccess) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(glassBg)
                        .border(1.dp, gold.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "נדרשת גישה לקבצים כדי שג׳רוויס ימצא ויציג תמונות וקבצים בלי לפתוח אפליקציה חיצונית.",
                        color = Color.White,
                        fontSize = 13.sp
                    )
                    Button(
                        onClick = { JarvisFileEngine.openStorageAccessSettings(ctx) },
                        colors = ButtonDefaults.buttonColors(containerColor = gold),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("אפשר גישה לכל הקבצים", color = Color(0xFF061322), fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = { reload() },
                        colors = ButtonDefaults.buttonColors(containerColor = cyan),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("בדוק שוב", color = Color(0xFF061322), fontWeight = FontWeight.Bold)
                    }
                }
                return@Column
            }

            // Live search input
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    if (it.isNotBlank()) browsingFolder = false
                },
                placeholder = { Text("חפש תמונה, שיר, מסמך או תיקייה...", color = Color(0x88B6D2EE), fontSize = 12.sp) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = cyan,
                    unfocusedBorderColor = glassBorder,
                    focusedContainerColor = Color(0x88071625),
                    unfocusedContainerColor = Color(0x66071625)
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            )

            // Category glass pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                FileCategory.values().forEach { cat ->
                    val active = selectedCat == cat && !browsingFolder
                    Text(
                        text = cat.labelHe,
                        color = if (active) Color(0xFF061322) else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (active) Brush.horizontalGradient(listOf(cyan, gold))
                                else Brush.horizontalGradient(listOf(Color(0x990A2034), Color(0x99071422)))
                            )
                            .border(
                                1.dp,
                                if (active) Color.Transparent else glassBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable {
                                selectedCat = cat
                                if (cat == FileCategory.FOLDERS) {
                                    currentDir = JarvisFileEngine.getRootDir()
                                    browsingFolder = true
                                } else {
                                    browsingFolder = false
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            // Folder breadcrumb bar
            if (browsingFolder && query.isBlank()) {
                val rootPath = JarvisFileEngine.getRootDir().absolutePath
                val rel = currentDir.absolutePath.removePrefix(rootPath).ifBlank { "/" }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0x77091B2C))
                        .border(0.8.dp, glassBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = rel,
                        color = cyan,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (currentDir.absolutePath != rootPath) {
                        Text(
                            text = "למעלה",
                            color = gold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clickable {
                                    val parent = currentDir.parentFile
                                    if (parent != null && parent.absolutePath.startsWith(rootPath)) {
                                        currentDir = parent
                                    }
                                }
                                .padding(horizontal = 6.dp)
                        )
                    }
                }
            }

            if (statusText.isNotBlank()) {
                Text(statusText, color = Color(0xFF34D399), fontSize = 11.sp)
            }

            // Results list
            if (loading) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("סורק קבצים...", color = cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            } else if (items.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("לא נמצאו קבצים תואמים.", color = Color(0xFFB6D2EE), fontSize = 13.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(items, key = { it.path }) { item ->
                        FileRowCard(
                            item = item,
                            cyan = cyan,
                            gold = gold,
                            glassBorder = glassBorder,
                            onClick = {
                                if (item.isDirectory) {
                                    currentDir = File(item.path)
                                    browsingFolder = true
                                } else {
                                    previewItem = item
                                }
                            },
                            onDelete = { confirmDelete = item }
                        )
                    }
                    item { Spacer(modifier = Modifier.height(6.dp)) }
                }
            }
        }

        // Full-screen in-app glass preview modal (no external app needed!)
        val prev = previewItem
        if (prev != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xE802070E))
                    .clickable { previewItem = null }
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xEE081726))
                        .border(1.2.dp, Brush.linearGradient(listOf(cyan, gold)), RoundedCornerShape(22.dp))
                        .clickable { /* keep open */ }
                        .padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = prev.name,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "סגור",
                            color = gold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x44000000))
                                .clickable { previewItem = null }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }

                    if (prev.category == FileCategory.IMAGES) {
                        val bmp = remember(prev.path) { decodeSampledBitmap(prev.path, 900) }
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = prev.name,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(310.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF010408))
                            )
                        } else {
                            Text("לא ניתן לפענח את התמונה.", color = Color(0xFFFF8A80), fontSize = 12.sp)
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0x8804101C))
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "סוג: ${prev.category.labelHe}\nגודל: ${JarvisFileEngine.formatSize(prev.sizeBytes)}\nתאריך: ${JarvisFileEngine.formatDate(prev.lastModifiedMs)}",
                                color = Color(0xFFD6EAFF),
                                fontSize = 12.sp
                            )
                        }
                    }

                    Text(
                        text = prev.path,
                        color = Color(0x88B6D2EE),
                        fontSize = 10.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                confirmDelete = prev
                                previewItem = null
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF991B1B)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("מחק קובץ", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Delete confirmation dialog
        val del = confirmDelete
        if (del != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xCC010408)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.86f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xF50B1C2E))
                        .border(1.dp, gold, RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("למחוק את ״${del.name}״?", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                val ok = JarvisFileEngine.deleteFile(del.path)
                                statusText = if (ok) "נמחק: ${del.name}" else "שגיאה במחיקת ${del.name}"
                                confirmDelete = null
                                reload()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("מחק", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { confirmDelete = null },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E3A5F)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("ביטול", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FileRowCard(
    item: JarvisFileItem,
    cyan: Color,
    gold: Color,
    glassBorder: Color,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val thumb = remember(item.path) {
        if (!item.isDirectory && item.category == FileCategory.IMAGES) {
            decodeSampledBitmap(item.path, 128)
        } else null
    }
    val badgeColor = when (item.category) {
        FileCategory.IMAGES -> cyan
        FileCategory.VIDEOS -> Color(0xFFA78BFA)
        FileCategory.AUDIO -> Color(0xFF34D399)
        FileCategory.APK -> gold
        FileCategory.FOLDERS -> gold
        else -> Color(0xFF7DD3FC)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(15.dp))
            .background(Color(0x99071728))
            .border(0.9.dp, glassBorder, RoundedCornerShape(15.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb.asImageBitmap(),
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, cyan.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(badgeColor.copy(alpha = 0.16f))
                    .border(1.dp, badgeColor.copy(alpha = 0.65f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                val shortTag = when {
                    item.isDirectory -> "תיק"
                    item.category == FileCategory.AUDIO -> "שמע"
                    item.category == FileCategory.VIDEOS -> "ויד"
                    item.category == FileCategory.APK -> "APK"
                    item.category == FileCategory.DOCS -> "מסמ"
                    else -> "קובץ"
                }
                Text(shortTag, color = badgeColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                color = Color.White,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val meta = if (item.isDirectory) {
                "תיקייה • ${JarvisFileEngine.formatDate(item.lastModifiedMs)}"
            } else {
                "${JarvisFileEngine.formatSize(item.sizeBytes)} • ${JarvisFileEngine.formatDate(item.lastModifiedMs)}"
            }
            Text(
                text = meta,
                color = Color(0xFFB6D2EE),
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (!item.isDirectory) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color(0x33FF5252))
                    .clickable { onDelete() },
                contentAlignment = Alignment.Center
            ) {
                Text("×", color = Color(0xFFFF8A80), fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun decodeSampledBitmap(path: String, reqSize: Int): Bitmap? {
    return try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        var inSample = 1
        while (opts.outHeight / inSample > reqSize * 2 || opts.outWidth / inSample > reqSize * 2) {
            inSample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = inSample }
        BitmapFactory.decodeFile(path, decodeOpts)
    } catch (_: Throwable) {
        null
    }
}
