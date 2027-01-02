package com.aiassistant.device.core

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.view.KeyEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Zero-AI local command router (<100ms).
 */
object LocalRouter {
    private var torchOn = false

    fun tryHandle(context: Context, raw: String): String? {
        val c = raw.trim().lowercase(Locale.getDefault())
        if (c.isBlank()) return null

        SilentActionEngine.tryHandle(context, raw)?.let { return it }

        // Built-in File Manager ("חפש תמונה ..." / "פתח מנהל קבצים" / "חפש קובץ ...") — stays inside J.A.R.V.I.S.!
        val isOpenFiles = c.contains("מנהל קבצים") || c.contains("פתח קבצים") || c.contains("תראה קבצים") || c == "קבצים"
        if (isOpenFiles) {
            JarvisFileEngine.requestOpen(context, FileCategory.ALL, "")
            return "פותח את מנהל הקבצים הפנימי של ג׳רוויס."
        }
        val filePrefixes = listOf(
            "חפש תמונה של", "חפש תמונה", "מצא תמונה", "תמצא תמונה", "תראה לי תמונה", "תמונה של",
            "חפש קובץ", "מצא קובץ", "תמצא קובץ", "חפש מסמך", "מצא מסמך", "חפש סרטון", "חפש וידאו",
            "חפש הקלטה", "חפש הורדה", "חפש הורדות", "חפש קבצים"
        )
        for (p in filePrefixes) {
            val idx = c.indexOf(p)
            if (idx >= 0) {
                val q = raw.substring(idx + p.length).trim(' ', ':', '-', '־', '.', '?', '!', '״', '"')
                val cat = when {
                    p.contains("תמונה") -> FileCategory.IMAGES
                    p.contains("סרטון") || p.contains("וידאו") -> FileCategory.VIDEOS
                    p.contains("הקלטה") -> FileCategory.AUDIO
                    p.contains("מסמך") -> FileCategory.DOCS
                    p.contains("הורד") -> FileCategory.DOWNLOADS
                    else -> FileCategory.ALL
                }
                JarvisFileEngine.requestOpen(context, cat, q)
                return if (q.isNotBlank()) "מחפש ב${cat.labelHe} בתוך ג׳רוויס: ״$q״." else "פותח ${cat.labelHe} בתוך ג׳רוויס."
            }
        }
        if (c == "תמונות" || c == "פתח תמונות" || c == "הראה תמונות" || c == "התמונות שלי") {
            JarvisFileEngine.requestOpen(context, FileCategory.IMAGES, "")
            return "פותח את התמונות שלך בתוך מנהל הקבצים של ג׳רוויס."
        }
        if (c == "הורדות" || c == "פתח הורדות" || c == "הראה הורדות") {
            JarvisFileEngine.requestOpen(context, FileCategory.DOWNLOADS, "")
            return "פותח הורדות בתוך מנהל הקבצים של ג׳רוויס."
        }

        // Ultra-fast Direct Intent / Deep Link app router (YouTube, TikTok, Gemini, Settings, Play, Google, Gangstar 4, etc.)
        ExternalAppRouter.tryRoute(context, raw)?.let { return it }


        val foodTriggers = listOf(
            "אוכל קרוב", "חנויות אוכל", "מקומות אוכל", "מסעדות קרובות", "מסעדה קרובה",
            "אוכל בסביבה", "איפה לאכול", "מה יש לאכול", "אני רעב", "פיצה קרובה",
            "שווארמה קרובה", "פלאפל קרוב", "מאפייה קרובה", "בית קפה קרוב", "nearby food"
        )
        if (foodTriggers.any { c.contains(it) }) {
            NearbyFoodClient.openFoodPanelRequest.value = true
            return "פותח את כל חנויות האוכל הקרובות עד רבע שעה הליכה"
        }


        if (c.contains("מה השעה") || c == "שעה" || c.contains("time")) {
            return "השעה ${SimpleDateFormat("HH:mm", Locale("he", "IL")).format(Date())}"
        }
        if (c.contains("מה התאריך") || c == "תאריך" || c.contains("איזה יום")) {
            return "היום ${SimpleDateFormat("EEEE, d בMMMM yyyy", Locale("he", "IL")).format(Date())}"
        }
        if (c.contains("סטטוס") || c.contains("דו״ח") || c.contains("סוללה") || c == "status") {
            val t = DiagnosticsHelper.snapshot(context)
            return "סטטוס: ${t.shortLine()}"
        }
        if (c.contains("פנס") || c.contains("אור") || c.contains("flashlight") || c.contains("torch")) {
            val wantOn = !(c.contains("כבה") || c.contains("תכבה") || c.contains("off"))
            val target = if (c.contains("כבה") || c.contains("תכבה") || c.contains("off")) false else if (c.contains("הדלק") || c.contains("תדליק") || c.contains("on")) true else !torchOn
            return if (setTorch(context, target)) {
                if (target) "פנס דולק" else "פנס כבוי"
            } else {
                if (wantOn) "לא ניתן להדליק פנס" else "לא ניתן לכבות פנס"
            }
        }
        if (c.contains("ווליום למעלה") || c.contains("תגביר")) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            return "הגברתי ווליום"
        }
        if (c.contains("ווליום למטה") || c.contains("תנמיך")) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            return "הנמכתי ווליום"
        }
        if (c.contains("עצור מוזיקה") || c.contains("תפסיק מוזיקה") || c == "עצור" || c == "שקט") {
            dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PAUSE)
            return "עצרתי מוזיקה"
        }
        if (c.contains("המשך מוזיקה") || c.contains("נגן") || c == "פליי") {
            dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY)
            return "ממשיך לנגן"
        }
        if (c.contains("שיר הבא") || c.contains("הבא")) {
            dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT)
            return "שיר הבא"
        }
        if (c.contains("שיר קודם") || c.contains("הקודם")) {
            dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            return "שיר קודם"
        }
        if (c.contains("שיחה חיה") || c == "לייב" || c == "live") {
            GeminiLiveService.toggle(context)
            return "החלפתי מצב שיחה חיה"
        }
        val apps = mapOf(
            "יוטיוב" to "com.google.android.youtube",
            "וואטסאפ" to "com.whatsapp",
            "ווטסאפ" to "com.whatsapp",
            "כרום" to "com.android.chrome",
            "טיקטוק" to "com.zhiliaoapp.musically",
            "הגדרות" to "com.android.settings",
            "מפות" to "com.google.android.apps.maps"
        )
        if (c.contains("פתח") || c.contains("תפתח") || c.contains("open")) {
            for ((label, pkg) in apps) {
                if (c.contains(label)) {
                    val launch = context.packageManager.getLaunchIntentForPackage(pkg)
                    return if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(launch)
                        "פותח $label"
                    } else "האפליקציה $label לא מותקנת"
                }
            }
        }
        return null
    }

    fun dispatchMediaKey(context: Context, keyCode: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun setTorch(context: Context, enable: Boolean): Boolean {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            cm.setTorchMode(camId, enable)
            torchOn = enable
            true
        } catch (_: Throwable) {
            false
        }
    }
}
