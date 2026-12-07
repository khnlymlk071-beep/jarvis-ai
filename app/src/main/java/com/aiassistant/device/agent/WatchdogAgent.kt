package com.aiassistant.device.agent

import android.content.Context
import com.aiassistant.device.data.MemoryManager
import com.aiassistant.device.data.PreferencesManager
import com.aiassistant.device.service.AssistantAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class WatchdogAgent(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    fun start(onUnstickRunning: () -> Unit) {
        if (started) return
        started = true
        scope.launch {
            var runningTicks = 0
            while (true) {
                delay(15_000L)
                try {
                    val prefs = PreferencesManager(context)
                    val mem = MemoryManager(context)
                    if (AssistantAccessibilityService.instance == null) {
                        mem.logToolTelemetry("watchdog_accessibility_down", false, "Accessibility disconnected")
                    }
                    // Auto-recover if a task flag got stuck > 45s
                    runningTicks++
                    if (runningTicks >= 3) {
                        runningTicks = 0
                        onUnstickRunning()
                    }
                } catch (_: Throwable) {}
            }
        }
    }
}
