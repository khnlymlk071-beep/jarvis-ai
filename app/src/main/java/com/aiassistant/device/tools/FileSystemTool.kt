package com.aiassistant.device.tools

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class FileSystemTool(private val context: Context) {

    fun listFiles(path: String): JSONObject {
        val target = if (path.isBlank()) {
            Environment.getExternalStorageDirectory()
        } else {
            File(path)
        }

        if (!target.exists()) {
            return JSONObject().put("error", "Path does not exist: ${target.absolutePath}")
        }
        if (!target.isDirectory) {
            return JSONObject().put("error", "Path is not a directory: ${target.absolutePath}")
        }

        val entries = target.listFiles()?.sortedBy { it.name.lowercase() }
            ?: return JSONObject().put("error", "Permission denied reading ${target.absolutePath}. Grant All Files Access.")

        val items = JSONArray()
        entries.take(100).forEach { file ->
            items.put(JSONObject().apply {
                put("name", file.name)
                put("path", file.absolutePath)
                put("isDirectory", file.isDirectory)
                put("sizeBytes", if (file.isFile) file.length() else 0)
            })
        }

        return JSONObject().apply {
            put("directory", target.absolutePath)
            put("count", entries.size)
            put("items", items)
        }
    }

    fun readFile(path: String): JSONObject {
        val file = File(path)
        if (!file.exists() || !file.isFile) {
            return JSONObject().put("error", "File not found: $path")
        }
        if (file.length() > 256_000) {
            return JSONObject().put("error", "File too large (${file.length()} bytes). Limit is 256 KB.")
        }
        return JSONObject().apply {
            put("path", file.absolutePath)
            put("content", file.readText())
        }
    }

    fun writeFile(path: String, content: String): JSONObject {
        val file = if (path.startsWith("/")) {
            File(path)
        } else {
            File(context.filesDir, path)
        }
        file.parentFile?.mkdirs()
        file.writeText(content)
        return JSONObject().apply {
            put("status", "written")
            put("path", file.absolutePath)
            put("bytes", content.toByteArray().size)
        }
    }

    fun deleteFile(path: String): JSONObject {
        val file = File(path)
        if (!file.exists()) {
            return JSONObject().put("error", "File not found: $path")
        }
        val deleted = file.delete()
        return JSONObject().put("status", if (deleted) "deleted" else "failed").put("path", path)
    }
}
