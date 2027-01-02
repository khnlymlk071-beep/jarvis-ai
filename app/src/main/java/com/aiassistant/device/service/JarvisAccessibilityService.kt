package com.aiassistant.device.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

enum class PendingUiActionType {
    CLICK_FIRST_YOUTUBE_RESULT,
    TYPE_AND_SEND_GEMINI,
    SEARCH_TIKTOK
}

data class PendingUiAction(
    val type: PendingUiActionType,
    val query: String = "",
    val targetPackage: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * Lightweight, on-demand AccessibilityService for J.A.R.V.I.S.
 * Only acts when a specific pending action is queued (valid for 12 seconds),
 * so it never interferes with normal phone use.
 */
class JarvisAccessibilityService : AccessibilityService() {

    private var typedStepDone = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        isConnectedFlow.value = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isConnectedFlow.value = false
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val action = pendingAction ?: return
        val now = System.currentTimeMillis()
        if (now - action.createdAtMs > 12_000L) {
            clearPending()
            return
        }
        val pkg = event?.packageName?.toString().orEmpty()
        if (action.targetPackage.isNotBlank() && pkg.isNotBlank() && !pkg.contains(action.targetPackage, ignoreCase = true)) {
            return
        }
        val root = rootInActiveWindow ?: return

        try {
            when (action.type) {
                PendingUiActionType.CLICK_FIRST_YOUTUBE_RESULT -> {
                    if (tryClickFirstYouTubeVideo(root)) {
                        clearPending()
                    }
                }
                PendingUiActionType.TYPE_AND_SEND_GEMINI -> {
                    if (!typedStepDone) {
                        val field = findEditableNode(root)
                        if (field != null && fillText(field, action.query)) {
                            typedStepDone = true
                            val sendBtn = findNodeByKeywords(root, listOf("send", "שלח", "submit", "ask"))
                            if (sendBtn != null) {
                                clickSelfOrParent(sendBtn)
                                clearPending()
                            }
                        }
                    } else {
                        val sendBtn = findNodeByKeywords(root, listOf("send", "שלח", "submit"))
                        if (sendBtn != null) {
                            clickSelfOrParent(sendBtn)
                            clearPending()
                        }
                    }
                }
                PendingUiActionType.SEARCH_TIKTOK -> {
                    if (!typedStepDone) {
                        val field = findEditableNode(root)
                        if (field != null) {
                            if (fillText(field, action.query)) {
                                typedStepDone = true
                                val goBtn = findNodeByKeywords(root, listOf("search", "חפש", "חיפוש"))
                                if (goBtn != null && !goBtn.isEditable) {
                                    clickSelfOrParent(goBtn)
                                    clearPending()
                                }
                            }
                        } else {
                            val searchIcon = findNodeByKeywords(root, listOf("search", "חפש", "חיפוש"))
                            if (searchIcon != null) {
                                clickSelfOrParent(searchIcon)
                            }
                        }
                    } else {
                        val goBtn = findNodeByKeywords(root, listOf("search", "חפש", "חיפוש"))
                        if (goBtn != null && !goBtn.isEditable) {
                            clickSelfOrParent(goBtn)
                            clearPending()
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Never crash accessibility service on transient UI tree changes
        }
    }

    private fun tryClickFirstYouTubeVideo(root: AccessibilityNodeInfo): Boolean {
        val candidates = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, candidates)
        for (node in candidates) {
            val desc = node.contentDescription?.toString().orEmpty()
            val cls = node.className?.toString().orEmpty()
            val isLikelyVideo = desc.length > 18 &&
                (desc.contains("צפיות") || desc.contains("views") || desc.contains("שעות") ||
                    desc.contains("דקות") || desc.contains("minutes") || desc.contains("ago") ||
                    desc.contains("לפני")) &&
                !cls.contains("EditText")
            if (isLikelyVideo) {
                if (clickSelfOrParent(node)) return true
            }
        }
        return false
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes)
        return nodes.firstOrNull { it.isEditable || it.className?.toString()?.contains("EditText") == true }
    }

    private fun findNodeByKeywords(root: AccessibilityNodeInfo, keywords: List<String>): AccessibilityNodeInfo? {
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes)
        return nodes.firstOrNull { n ->
            val t = n.text?.toString().orEmpty().lowercase(Locale.getDefault())
            val d = n.contentDescription?.toString().orEmpty().lowercase(Locale.getDefault())
            keywords.any { kw -> t == kw || d == kw || d.contains(kw) || t.contains(kw) }
        }
    }

    private fun fillText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }
        // Fallback via clipboard paste
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        cm.setPrimaryClip(ClipData.newPlainText("jarvis_query", text))
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun clickSelfOrParent(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun collectNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null || out.size > 260) return
        out.add(node)
        for (i in 0 until node.childCount) {
            collectNodes(node.getChild(i), out)
        }
    }

    private fun clearPending() {
        pendingAction = null
        typedStepDone = false
    }

    companion object {
        val isConnectedFlow = MutableStateFlow(false)

        @Volatile
        private var pendingAction: PendingUiAction? = null

        fun queueAction(type: PendingUiActionType, query: String = "", targetPackage: String = "") {
            pendingAction = PendingUiAction(
                type = type,
                query = query,
                targetPackage = targetPackage,
                createdAtMs = System.currentTimeMillis()
            )
        }

        fun isEnabled(context: Context): Boolean {
            if (isConnectedFlow.value) return true
            return try {
                val expected = "${context.packageName}/${JarvisAccessibilityService::class.java.canonicalName}"
                val enabledServices = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return false
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(enabledServices)
                while (splitter.hasNext()) {
                    val s = splitter.next()
                    if (s.equals(expected, ignoreCase = true) || s.contains(context.packageName)) {
                        return true
                    }
                }
                false
            } catch (_: Throwable) {
                false
            }
        }

        fun openSettings(context: Context) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
            } catch (_: Throwable) {}
        }
    }
}
