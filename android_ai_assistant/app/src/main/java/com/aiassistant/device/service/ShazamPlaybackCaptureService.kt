package com.aiassistant.device.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.aiassistant.device.data.PreferencesManager
import com.aiassistant.device.voice.VoiceProfileManager
import kotlinx.coroutines.CompletableDeferred

class ShazamPlaybackCaptureService : Service() {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Shazam Internal Audio",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("שזם")
            .setContentText("מזהה מוזיקה מהאוזנייה / שמע פנימי")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        readySignal?.complete(Unit)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        readySignal?.complete(Unit)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "jarvis_shazam_proj"
        const val NOTIF_ID = 4219
        @Volatile
        var readySignal: CompletableDeferred<Unit>? = null

        suspend fun captureInternalAudioWavBase64(
            context: Context,
            resultCode: Int,
            data: Intent,
            durationMs: Int = 6000
        ): String? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            var projection: MediaProjection? = null
            var rec: AudioRecord? = null
            return try {
                val sig = CompletableDeferred<Unit>()
                readySignal = sig
                val svcIntent = Intent(context, ShazamPlaybackCaptureService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(svcIntent)
                } else {
                    context.startService(svcIntent)
                }
                kotlinx.coroutines.withTimeoutOrNull(3000L) { sig.await() }
                val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                projection = mpm.getMediaProjection(resultCode, data) ?: return null
                val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                var sampleRate = 44100
                for (sr in intArrayOf(44100, 48000, 16000)) {
                    val audioFormat = AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                    val minBuf = AudioRecord.getMinBufferSize(
                        sr,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    ).coerceAtLeast(8192)
                    val candidate = try {
                        AudioRecord.Builder()
                            .setAudioFormat(audioFormat)
                            .setBufferSizeInBytes(minBuf)
                            .setAudioPlaybackCaptureConfig(config)
                            .build()
                    } catch (_: Throwable) { null }
                    if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                        rec = candidate
                        sampleRate = sr
                        break
                    } else {
                        try { candidate?.release() } catch (_: Throwable) {}
                    }
                }
                val activeRec = rec ?: return null
                rec = activeRec
                val totalSamples = (sampleRate * durationMs) / 1000
                val pcm = ShortArray(totalSamples)
                var offset = 0
                rec.startRecording()
                while (offset < totalSamples) {
                    val read = rec.read(pcm, offset, minOf(1024, totalSamples - offset))
                    if (read > 0) offset += read else break
                }
                var maxAmp = 0
                for (s in pcm) {
                    val a = kotlin.math.abs(s.toInt())
                    if (a > maxAmp) maxAmp = a
                }
                if (maxAmp < 30) return null
                val bytes = VoiceProfileManager(context, PreferencesManager(context)).pcmToWavBytes(pcm, sampleRate)
                Base64.encodeToString(bytes, Base64.NO_WRAP)
            } catch (_: Throwable) {
                null
            } finally {
                try { rec?.stop() } catch (_: Throwable) {}
                try { rec?.release() } catch (_: Throwable) {}
                try { projection?.stop() } catch (_: Throwable) {}
                try { context.stopService(Intent(context, ShazamPlaybackCaptureService::class.java)) } catch (_: Throwable) {}
            }
        }
    }
}
