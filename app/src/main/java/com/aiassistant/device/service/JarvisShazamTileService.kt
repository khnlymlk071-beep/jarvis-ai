package com.aiassistant.device.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Base64
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aiassistant.device.data.AppConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Real Quick Settings Shazam tile: records 5 seconds of audio (speaker/TikTok/ambient)
 * and identifies the exact song & artist via Gemini 3.5 Flash multimodal audio.
 * Zero fake TikTok caption fallbacks!
 */
class JarvisShazamTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var busy = false

    override fun onStartListening() {
        super.onStartListening()
        updateTileState(busy, if (busy) "מאזין לשיר..." else "זיהוי שיר")
    }

    override fun onClick() {
        super.onClick()
        if (busy) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showResult("חסרה הרשאת מיקרופון לשזם")
            return
        }
        val key = AppConfig(this).geminiApiKey.trim()
        if (key.isBlank()) {
            showResult("הוסף מפתח ג׳מיני בהגדרות כדי לזהות שירים")
            return
        }
        busy = true
        updateTileState(true, "מקשיב 5 שניות...")
        showToast("שזם מקשיב לשיר...")

        scope.launch {
            val wav = recordWav5s()
            if (wav == null) {
                busy = false
                updateTileState(false, "זיהוי שיר")
                showResult("לא הצלחתי להקליט שמע. נסה שוב.")
                return@launch
            }
            val result = identifyWithGemini(key, wav)
            busy = false
            updateTileState(false, "זיהוי שיר")
            showResult(result)
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("שיר", result))
            } catch (_: Throwable) {}
        }
    }

    @SuppressLint("MissingPermission")
    private fun recordWav5s(): ByteArray? {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (_: Throwable) {
            return null
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            try { rec.release() } catch (_: Throwable) {}
            return null
        }
        val pcmOut = ByteArrayOutputStream()
        val buf = ByteArray(minBuf)
        val targetBytes = sampleRate * 2 * 5 // 5 seconds, 16-bit mono
        return try {
            rec.startRecording()
            while (pcmOut.size() < targetBytes) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) pcmOut.write(buf, 0, n) else break
            }
            rec.stop()
            rec.release()
            pcmToWav(pcmOut.toByteArray(), sampleRate)
        } catch (_: Throwable) {
            try { rec.release() } catch (_: Throwable) {}
            null
        }
    }

    private fun pcmToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val totalDataLen = pcm.size + 36
        val byteRate = sampleRate * 2
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xff).toByte(); header[5] = ((totalDataLen shr 8) and 0xff).toByte()
        header[6] = ((totalDataLen shr 16) and 0xff).toByte(); header[7] = ((totalDataLen shr 24) and 0xff).toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[20] = 1; header[22] = 1
        header[24] = (sampleRate and 0xff).toByte(); header[25] = ((sampleRate shr 8) and 0xff).toByte()
        header[26] = ((sampleRate shr 16) and 0xff).toByte(); header[27] = ((sampleRate shr 24) and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte(); header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte(); header[31] = ((byteRate shr 24) and 0xff).toByte()
        header[32] = 2; header[34] = 16
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        header[40] = (pcm.size and 0xff).toByte(); header[41] = ((pcm.size shr 8) and 0xff).toByte()
        header[42] = ((pcm.size shr 16) and 0xff).toByte(); header[43] = ((pcm.size shr 24) and 0xff).toByte()
        val out = ByteArrayOutputStream(44 + pcm.size)
        out.write(header)
        out.write(pcm)
        return out.toByteArray()
    }

    private fun identifyWithGemini(apiKey: String, wav: ByteArray): String {
        val b64 = Base64.encodeToString(wav, Base64.NO_WRAP)
        val body = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject().put(
                    "parts",
                    JSONArray()
                        .put(JSONObject().put("text", "זהה את השיר המדויק והאמן שמתנגן באודיו הזה. החזר רק שורה אחת קצרה בעברית או אנגלית: שם השיר — אמן. אם אינך מזהה בוודאות, כתוב בדיוק: לא זוהה שיר."))
                        .put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject().put("mimeType", "audio/wav").put("data", b64)
                            )
                        )
                )
            )
        )
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=$apiKey")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@use "שגיאת זיהוי (HTTP ${resp.code})"
                val parts = JSONObject(raw)
                    .optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                val txt = parts?.optJSONObject(0)?.optString("text").orEmpty().trim()
                txt.ifBlank { "לא זוהה שיר" }
            }
        } catch (t: Throwable) {
            "שגיאת רשת בזיהוי שיר"
        }
    }

    private fun updateTileState(active: Boolean, sub: String) {
        mainHandler.post {
            val t = qsTile ?: return@post
            t.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                t.subtitle = sub
            }
            t.updateTile()
        }
    }

    private fun showToast(msg: String) {
        mainHandler.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
    }

    private fun showResult(msg: String) {
        showToast(msg)
        val chId = "jarvis_shazam_ch"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(chId, "שזם ג׳רוויס", NotificationManager.IMPORTANCE_HIGH))
        }
        val n = NotificationCompat.Builder(this, chId)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("שזם זיהה:")
            .setContentText(msg)
            .setAutoCancel(true)
            .build()
        nm.notify(2005, n)
    }
}
