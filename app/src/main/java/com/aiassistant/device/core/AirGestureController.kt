package com.aiassistant.device.core

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.KeyEvent

/**
 * Proximity sensor air gestures (inspired by AbuZar-Ansarii/Jarvis):
 * - Single wave: Play/Pause media
 * - Double wave (<700ms): Next track
 * - Long hover (>1.2s): Toggle Gemini Live
 */
class AirGestureController(private val context: Context) : SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val prox = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private var nearStartMs = 0L
    private var lastWaveMs = 0L
    private var active = false

    fun start() {
        if (active || prox == null) return
        active = true
        sm.registerListener(this, prox, SensorManager.SENSOR_DELAY_NORMAL)
    }

    fun stop() {
        if (!active) return
        active = false
        try { sm.unregisterListener(this) } catch (_: Throwable) {}
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val e = event ?: return
        val maxRange = prox?.maximumRange ?: 5f
        val isNear = e.values[0] < maxRange && e.values[0] < 4f
        val now = System.currentTimeMillis()
        if (isNear) {
            if (nearStartMs == 0L) nearStartMs = now
        } else if (nearStartMs > 0L) {
            val held = now - nearStartMs
            nearStartMs = 0L
            if (held >= 1200L) {
                GeminiLiveService.toggle(context)
            } else if (held in 60L..700L) {
                if (now - lastWaveMs in 150L..700L) {
                    lastWaveMs = 0L
                    LocalRouter.dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT)
                } else {
                    lastWaveMs = now
                    LocalRouter.dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
