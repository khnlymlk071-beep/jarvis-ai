package com.aiassistant.device.tools

import com.aiassistant.device.service.AssistantAccessibilityService
import org.json.JSONObject

class ScreenControlTool {
    private fun requireService(): AssistantAccessibilityService? =
        AssistantAccessibilityService.instance

    fun getUiTree(): JSONObject {
        val service = requireService()
            ?: return JSONObject().put("error", "Accessibility service is not enabled. Enable it in the Permissions tab.")
        return service.dumpScreenTree()
    }

    fun clickByText(text: String): JSONObject {
        val service = requireService()
            ?: return JSONObject().put("error", "Accessibility service is not enabled.")
        return service.clickNodeByText(text)
    }

    fun tap(x: Int, y: Int): JSONObject {
        val service = requireService()
            ?: return JSONObject().put("error", "Accessibility service is not enabled.")
        return service.tapAt(x.toFloat(), y.toFloat())
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): JSONObject {
        val service = requireService()
            ?: return JSONObject().put("error", "Accessibility service is not enabled.")
        return service.swipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
    }

    fun typeText(text: String): JSONObject {
        val service = requireService()
            ?: return JSONObject().put("error", "Accessibility service is not enabled.")
        return service.typeIntoFocusedOrEditable(text)
    }

    suspend fun takeScreenshotBase64(): String? {
        val service = requireService() ?: return null
        return service.captureScreenVisualBase64()
    }

    fun globalAction(action: String): JSONObject {
        val service = requireService()
            ?: return JSONObject().put("error", "Accessibility service is not enabled.")
        return service.performGlobal(action)
    }
}
