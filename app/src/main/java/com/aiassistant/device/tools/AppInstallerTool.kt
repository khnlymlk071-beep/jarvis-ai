package com.aiassistant.device.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class AppInstallerTool(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun openPlayStore(queryOrPackage: String): JSONObject {
        val uri = if (queryOrPackage.contains(".") && !queryOrPackage.contains(" ")) {
            Uri.parse("market://details?id=$queryOrPackage")
        } else {
            Uri.parse("market://search?q=${Uri.encode(queryOrPackage)}&c=apps")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            JSONObject().put("status", "opened_play_store").put("target", queryOrPackage)
        } catch (e: Exception) {
            val webIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/search?q=${Uri.encode(queryOrPackage)}&c=apps")
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(webIntent)
            JSONObject().put("status", "opened_play_store_web").put("target", queryOrPackage)
        }
    }

    suspend fun downloadAndInstallApk(apkUrl: String): JSONObject = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(apkUrl).build()
            val apkFile = File(appContext.cacheDir, "downloaded_app.apk")
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext JSONObject().put("error", "Download failed (${response.code})")
                }
                val bytes = response.body?.bytes()
                    ?: return@withContext JSONObject().put("error", "Empty APK body")
                apkFile.writeBytes(bytes)
            }

            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(installIntent)
            JSONObject().put("status", "installer_launched").put("apkPath", apkFile.absolutePath)
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "APK install failed")
        }
    }
}
