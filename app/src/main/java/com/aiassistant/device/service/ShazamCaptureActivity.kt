package com.aiassistant.device.service

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.aiassistant.device.data.PreferencesManager
import com.aiassistant.device.voice.VoiceProfileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object ShazamAudioCaptureManager {
    @Volatile var resultCode: Int = 0
    @Volatile var resultData: Intent? = null
    @Volatile var activeProjection: MediaProjection? = null

    fun hasGrant(): Boolean = resultData != null && resultCode == Activity.RESULT_OK

    fun requestGrant(context: Context) {
        val intent = Intent(context, ShazamCaptureActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try { context.startActivity(intent) } catch (_: Throwable) {}
    }

    suspend fun captureInternalAudioWavBase64(context: Context, durationMs: Int = 5500): String? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext null
        val data = resultData ?: return@withContext null
        if (resultCode != Activity.RESULT_OK) return@withContext null
        var rec: AudioRecord? = null
        try {
            val svcIntent = Intent(context, ShazamCaptureService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(svcIntent)
            } else {
                context.startService(svcIntent)
            }
            kotlinx.coroutines.delay(180)
            val mp = activeProjection ?: run {
                val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mpm.getMediaProjection(resultCode, Intent(data)).also { activeProjection = it }
            }
            val config = AudioPlaybackCaptureConfiguration.Builder(mp)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build()
            val sampleRate = 16000
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
            rec = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                try { rec.release() } catch (_: Throwable) {}
                return@withContext null
            }
            val totalSamples = (sampleRate * durationMs) / 1000
            val pcm = ShortArray(totalSamples)
            var offset = 0
            rec.startRecording()
            while (offset < totalSamples) {
                val read = rec.read(pcm, offset, minOf(1024, totalSamples - offset))
                if (read > 0) offset += read else break
            }
            try { rec.stop() } catch (_: Throwable) {}
            try { rec.release() } catch (_: Throwable) {}
            rec = null
            var energy = 0.0
            for (i in 0 until offset) energy += pcm[i].toDouble() * pcm[i].toDouble()
            val rms = if (offset > 0) kotlin.math.sqrt(energy / offset) else 0.0
            if (rms < 35.0) return@withContext null
            val bytes = VoiceProfileManager(context, PreferencesManager(context)).pcmToWavBytes(pcm, sampleRate)
            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        } finally {
            try { rec?.stop() } catch (_: Throwable) {}
            try { rec?.release() } catch (_: Throwable) {}
            try { context.stopService(Intent(context, ShazamCaptureService::class.java)) } catch (_: Throwable) {}
        }
    }
}

class ShazamCaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val chId = "jarvis_shazam_capture"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(chId, "Shazam Audio Capture", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val n = NotificationCompat.Builder(this, chId)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("שזם מאזין לשמע הפנימי...")
            .setSilent(true)
            .build()
        startForeground(7711, n)
        return START_NOT_STICKY
    }
}

class ShazamCaptureActivity : Activity() {
    private val REQ_CODE = 7712

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CODE)
        } else {
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CODE && resultCode == RESULT_OK && data != null) {
            ShazamAudioCaptureManager.resultCode = resultCode
            ShazamAudioCaptureManager.resultData = data
            ShazamAudioCaptureManager.activeProjection = null
            android.widget.Toast.makeText(this, "הרשאת שמע פנימי אושרה! לחץ שוב על שזם לזיהוי.", android.widget.Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
