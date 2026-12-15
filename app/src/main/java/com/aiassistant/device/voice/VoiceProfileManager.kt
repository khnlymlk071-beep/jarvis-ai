package com.aiassistant.device.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.aiassistant.device.data.PreferencesManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

class VoiceProfileManager(
    private val context: Context,
    private val prefs: PreferencesManager
) {
    fun hasEnrolledVoice(): Boolean = prefs.voiceprintVector.isNotBlank()

    suspend fun enrollOwnerVoice(durationMs: Int = 3500): Result<String> = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return@withContext Result.failure(IllegalStateException("RECORD_AUDIO permission missing"))
        }

        val samples = recordFixedDuration(durationMs)
        val features = extractFeatures(samples)
        prefs.voiceprintVector = features.joinToString(",")
        Result.success("טביעת הקול האישית נשמרה בהצלחה.")
    }

    suspend fun recordUtteranceWithVad(
        maxDurationMs: Int = 60000,
        silenceTimeoutMs: Int = 1000,
        shouldStop: () -> Boolean = { false }
    ): ShortArray? = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return@withContext null
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = ensureContinuousRecorder(sampleRate, minBuf.coerceAtLeast(4096)) ?: return@withContext null
        val buffer = ShortArray(1024)
        val preRoll = ArrayDeque<ShortArray>(8)
        val collected = mutableListOf<Short>()
        var speechStarted = false
        var silentMs = 0L
        val startMs = System.currentTimeMillis()
        while (System.currentTimeMillis() - startMs < maxDurationMs && !shouldStop()) {
            val read = rec.read(buffer, 0, buffer.size)
            if (read <= 0) continue
            var energy = 0.0
            for (i in 0 until read) energy += abs(buffer[i].toInt())
            val avgAmp = energy / read
            val chunkMs = (read * 1000L) / sampleRate
            if (avgAmp > 95.0) {
                if (!speechStarted) {
                    speechStarted = true
                    for (pre in preRoll) { for (s in pre) collected.add(s) }
                    preRoll.clear()
                }
                silentMs = 0L
            } else if (speechStarted) {
                silentMs += chunkMs
            } else {
                if (preRoll.size >= 6) preRoll.removeFirst()
                preRoll.addLast(buffer.copyOf(read))
            }
            if (speechStarted) {
                for (i in 0 until read) collected.add(buffer[i])
                if (silentMs >= silenceTimeoutMs) break
            }
        }
        if (collected.size < (sampleRate * 2) / 5) null else collected.toShortArray()
    }

    companion object {
        @Volatile
        private var sharedRecorder: AudioRecord? = null

        @JvmStatic
        fun forceReleaseSharedRecorder() {
            try { sharedRecorder?.stop() } catch (_: Throwable) {}
            try { sharedRecorder?.release() } catch (_: Throwable) {}
            sharedRecorder = null
        }
    }

    private fun ensureContinuousRecorder(sampleRate: Int, bufBytes: Int): AudioRecord? {
        sharedRecorder?.let {
            if (it.state == AudioRecord.STATE_INITIALIZED) {
                if (it.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    try { it.startRecording() } catch (_: Throwable) {}
                }
                return it
            }
        }
        val btActive = VoiceManager.isBluetoothHeadsetConnected(context) && !com.aiassistant.device.tools.InternalMusicPlayer.isPlayingNow
        val primarySource = if (btActive) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        if (btActive) VoiceManager.ensureMicReady(context)
        var rec = AudioRecord(primarySource, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes)
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            try { rec.release() } catch (_: Throwable) {}
            rec = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes)
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            try { rec.release() } catch (_: Throwable) {}
            return null
        }
        rec.startRecording()
        sharedRecorder = rec
        return rec
    }

    fun releaseContinuousRecorder() {
        try { sharedRecorder?.stop() } catch (_: Throwable) {}
        try { sharedRecorder?.release() } catch (_: Throwable) {}
        sharedRecorder = null
    }

    suspend fun legacyRecordUtteranceWithVad(
        maxDurationMs: Int = 60000,
        silenceTimeoutMs: Int = 1000,
        shouldStop: () -> Boolean = { false }
    ): ShortArray? = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return@withContext null
        }

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufBytes = minBuf.coerceAtLeast(4096)
        var recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufBytes
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            try { recorder.release() } catch (_: Throwable) {}
            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufBytes
            )
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            try { recorder.release() } catch (_: Throwable) {}
            return@withContext null
        }

        val buffer = ShortArray(1024)
        val preRoll = ArrayDeque<ShortArray>(8)
        val collected = mutableListOf<Short>()
        var speechStarted = false
        var silentMs = 0L
        val startMs = System.currentTimeMillis()

        recorder.startRecording()
        try {
            while (System.currentTimeMillis() - startMs < maxDurationMs && !shouldStop()) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read <= 0) continue

                var energy = 0.0
                for (i in 0 until read) {
                    energy += abs(buffer[i].toInt())
                }
                val avgAmp = energy / read
                val chunkMs = (read * 1000L) / sampleRate

                if (avgAmp > 200.0) {
                    if (!speechStarted) {
                        speechStarted = true
                        for (pre in preRoll) {
                            for (s in pre) collected.add(s)
                        }
                        preRoll.clear()
                    }
                    silentMs = 0L
                } else if (speechStarted) {
                    silentMs += chunkMs
                } else {
                    if (preRoll.size >= 6) preRoll.removeFirst()
                    preRoll.addLast(buffer.copyOf(read))
                }

                if (speechStarted) {
                    for (i in 0 until read) collected.add(buffer[i])
                    if (silentMs >= silenceTimeoutMs) break
                }
            }
        } finally {
            try { recorder.stop() } catch (_: Throwable) {}
            try { recorder.release() } catch (_: Throwable) {}
        }

        if (collected.size < (sampleRate * 2) / 5) null else collected.toShortArray()
    }

    fun verifySpeaker(samples: ShortArray, threshold: Double = 0.88): Pair<Boolean, Double> {
        val stored = prefs.voiceprintVector
        if (stored.isBlank()) return true to 1.0
        val enrolled = stored.split(",").mapNotNull { it.toDoubleOrNull() }.toDoubleArray()
        val current = extractFeatures(samples)
        if (enrolled.size != current.size) return true to 1.0
        val sim = cosineSimilarity(enrolled, current)
        return (sim >= threshold) to sim
    }

    fun pcmToWavBytes(samples: ShortArray, sampleRate: Int = 16000): ByteArray {
        val dataSize = samples.size * 2
        val out = ByteArrayOutputStream(44 + dataSize)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataSize)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(dataSize)
        }
        out.write(header.array())
        val pcmBytes = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { pcmBytes.putShort(it) }
        out.write(pcmBytes.array())
        return out.toByteArray()
    }

    private fun recordFixedDuration(durationMs: Int): ShortArray {
        val sampleRate = 16000
        val totalSamples = (sampleRate * durationMs) / 1000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf.coerceAtLeast(4096)
        )
        val out = ShortArray(totalSamples)
        var offset = 0
        recorder.startRecording()
        try {
            while (offset < totalSamples) {
                val read = recorder.read(out, offset, totalSamples - offset)
                if (read > 0) offset += read else break
            }
        } finally {
            recorder.stop()
            recorder.release()
        }
        return out
    }

    private fun extractFeatures(samples: ShortArray): DoubleArray {
        val bands = 16
        val features = DoubleArray(bands + 1)
        val chunkSize = (samples.size / bands).coerceAtLeast(1)
        var zcr = 0
        for (i in 1 until samples.size) {
            if ((samples[i - 1] >= 0 && samples[i] < 0) || (samples[i - 1] < 0 && samples[i] >= 0)) {
                zcr++
            }
        }
        for (b in 0 until bands) {
            val start = b * chunkSize
            val end = ((b + 1) * chunkSize).coerceAtMost(samples.size)
            var sumSq = 0.0
            for (i in start until end) {
                val v = samples[i].toDouble() / 32768.0
                sumSq += v * v
            }
            val rms = sqrt(sumSq / (end - start).coerceAtLeast(1))
            features[b] = log10(rms + 1e-6) + 6.0
        }
        features[bands] = (zcr.toDouble() / samples.size.coerceAtLeast(1)) * 10.0
        return features
    }

    private fun cosineSimilarity(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom == 0.0) 0.0 else dot / denom
    }
}
