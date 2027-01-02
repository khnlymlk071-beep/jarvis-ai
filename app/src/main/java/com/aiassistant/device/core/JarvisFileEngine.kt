package com.aiassistant.device.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FileCategory(val labelHe: String) {
    ALL("הכל"),
    IMAGES("תמונות"),
    VIDEOS("סרטונים"),
    AUDIO("שמע"),
    DOCS("מסמכים"),
    DOWNLOADS("הורדות"),
    APK("APK"),
    FOLDERS("תיקיות")
}

data class JarvisFileItem(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val category: FileCategory
)

data class StorageStats(
    val usedBytes: Long,
    val totalBytes: Long,
    val freeBytes: Long
) {
    val usedFraction: Float
        get() = if (totalBytes <= 0L) 0f else (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

/**
 * Built-in high-speed file indexing, search, and storage stats engine for J.A.R.V.I.S.
 * Works completely inside J.A.R.V.I.S. without launching an external Files/Gallery app.
 */
object JarvisFileEngine {
    val openFilePanelRequest = MutableStateFlow(false)
    val requestedCategory = MutableStateFlow(FileCategory.ALL)
    val requestedSearchQuery = MutableStateFlow("")

    private val imgExt = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")
    private val vidExt = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp")
    private val audExt = setOf("mp3", "m4a", "wav", "ogg", "flac", "aac", "opus")
    private val docExt = setOf("pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "json", "zip")

    fun hasFullStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    fun openStorageAccessSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(intent)
                return
            } catch (_: Throwable) {}
            try {
                val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            } catch (_: Throwable) {}
        }
    }

    fun getRootDir(): File = Environment.getExternalStorageDirectory()

    fun getStorageStats(): StorageStats {
        return try {
            val stat = StatFs(getRootDir().path)
            val total = stat.totalBytes
            val free = stat.availableBytes
            val used = (total - free).coerceAtLeast(0L)
            StorageStats(used, total, free)
        } catch (_: Throwable) {
            StorageStats(0L, 1L, 0L)
        }
    }

    fun listDirectory(dir: File): List<JarvisFileItem> {
        val children = try {
            dir.listFiles() ?: emptyArray()
        } catch (_: Throwable) {
            emptyArray()
        }
        return children
            .filter { !it.name.startsWith(".") }
            .map { toItem(it) }
            .sortedWith(compareBy<JarvisFileItem> { !it.isDirectory }.thenByDescending { it.lastModifiedMs })
    }

    fun searchFiles(query: String, category: FileCategory = FileCategory.ALL, maxResults: Int = 180): List<JarvisFileItem> {
        val root = getRootDir()
        val cleanQ = query.trim().lowercase(Locale.getDefault())
        val searchRoots: List<File> = when (category) {
            FileCategory.DOWNLOADS -> listOf(File(root, "Download"))
            FileCategory.IMAGES -> listOf(File(root, "DCIM"), File(root, "Pictures"), File(root, "Download"))
            FileCategory.VIDEOS -> listOf(File(root, "DCIM"), File(root, "Movies"), File(root, "Download"))
            FileCategory.AUDIO -> listOf(File(root, "Music"), File(root, "Recordings"), File(root, "Download"), File(root, "Notifications"))
            FileCategory.DOCS -> listOf(File(root, "Documents"), File(root, "Download"))
            FileCategory.APK -> listOf(File(root, "Download"), root)
            FileCategory.FOLDERS -> listOf(root)
            FileCategory.ALL -> listOf(root)
        }

        val results = ArrayList<JarvisFileItem>()
        val visited = HashSet<String>()

        fun walk(dir: File, depth: Int) {
            if (results.size >= maxResults || depth > 5) return
            if (!dir.exists() || !dir.isDirectory) return
            val nameLow = dir.name.lowercase(Locale.getDefault())
            if (nameLow == "android" && depth <= 1) return // skip restricted Android/data
            if (nameLow.startsWith(".") && depth > 0) return

            val files = try {
                dir.listFiles() ?: emptyArray()
            } catch (_: Throwable) {
                emptyArray()
            }
            for (f in files) {
                if (results.size >= maxResults) return
                if (f.name.startsWith(".")) continue
                val abs = f.absolutePath
                if (!visited.add(abs)) continue

                if (f.isDirectory) {
                    if (category == FileCategory.FOLDERS) {
                        if (cleanQ.isBlank() || f.name.lowercase(Locale.getDefault()).contains(cleanQ)) {
                            results.add(toItem(f))
                        }
                    }
                    walk(f, depth + 1)
                } else {
                    val cat = classify(f)
                    val matchesCat = when (category) {
                        FileCategory.ALL, FileCategory.DOWNLOADS -> true
                        FileCategory.FOLDERS -> false
                        else -> cat == category
                    }
                    val matchesQ = cleanQ.isBlank() || f.name.lowercase(Locale.getDefault()).contains(cleanQ)
                    if (matchesCat && matchesQ) {
                        results.add(toItem(f))
                    }
                }
            }
        }

        for (sr in searchRoots) {
            walk(sr, 0)
        }
        return results.sortedByDescending { it.lastModifiedMs }
    }

    fun requestOpen(context: Context? = null, category: FileCategory = FileCategory.ALL, query: String = "") {
        requestedCategory.value = category
        requestedSearchQuery.value = query
        openFilePanelRequest.value = true
        if (context != null) {
            try {
                val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                if (launch != null) context.startActivity(launch)
            } catch (_: Throwable) {}
        }
    }

    fun deleteFile(path: String): Boolean {
        return try {
            val f = File(path)
            if (f.isDirectory) f.deleteRecursively() else f.delete()
        } catch (_: Throwable) {
            false
        }
    }

    fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.1f GB", gb)
    }

    fun formatDate(ms: Long): String {
        if (ms <= 0L) return ""
        return SimpleDateFormat("dd/MM/yy HH:mm", Locale("he", "IL")).format(Date(ms))
    }

    private fun toItem(f: File): JarvisFileItem {
        return JarvisFileItem(
            path = f.absolutePath,
            name = f.name,
            isDirectory = f.isDirectory,
            sizeBytes = if (f.isDirectory) 0L else f.length(),
            lastModifiedMs = f.lastModified(),
            category = if (f.isDirectory) FileCategory.FOLDERS else classify(f)
        )
    }

    private fun classify(f: File): FileCategory {
        val ext = f.extension.lowercase(Locale.getDefault())
        return when {
            ext in imgExt -> FileCategory.IMAGES
            ext in vidExt -> FileCategory.VIDEOS
            ext in audExt -> FileCategory.AUDIO
            ext == "apk" -> FileCategory.APK
            ext in docExt -> FileCategory.DOCS
            else -> FileCategory.ALL
        }
    }
}
