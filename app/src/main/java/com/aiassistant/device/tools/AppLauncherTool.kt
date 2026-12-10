package com.aiassistant.device.tools

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

class AppLauncherTool(private val context: Context) {
    @Volatile
    private var cachedLaunchables: List<Pair<String, String>>? = null

    private fun getLaunchables(): List<Pair<String, String>> {
        cachedLaunchables?.let { return it }
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val list = pm.queryIntentActivities(intent, 0).map {
            it.loadLabel(pm).toString() to it.activityInfo.packageName
        }
        cachedLaunchables = list
        return list
    }

    fun listApps(query: String): JSONObject {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(intent, 0)
            .map { resolveInfo ->
                val label = resolveInfo.loadLabel(pm).toString()
                val pkg = resolveInfo.activityInfo.packageName
                label to pkg
            }
            .filter { (label, pkg) ->
                query.isBlank() ||
                    label.contains(query, ignoreCase = true) ||
                    pkg.contains(query, ignoreCase = true)
            }
            .sortedBy { it.first.lowercase() }

        val arr = JSONArray()
        apps.take(80).forEach { (label, pkg) ->
            arr.put(JSONObject().put("name", label).put("packageName", pkg))
        }

        return JSONObject().apply {
            put("count", apps.size)
            put("apps", arr)
        }
    }

    fun launchSplitScreen(app1: String, app2: String): JSONObject {
        val r1 = launchApp(app1)
        if (r1.has("error")) return r1
        try {
            Thread.sleep(450)
            com.aiassistant.device.service.AssistantAccessibilityService.instance?.performGlobal("split_screen")
            Thread.sleep(450)
            val pm = context.packageManager
            val pkg2 = resolvePackageName(app2)
            val intent2 = pm.getLaunchIntentForPackage(pkg2 ?: "")
            if (intent2 != null) {
                intent2.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                context.startActivity(intent2)
                return JSONObject().put("status", "split_screen_launched").put("app1", app1).put("app2", app2)
            }
        } catch (e: Throwable) {
            return JSONObject().put("error", e.message ?: "Split screen failed")
        }
        return JSONObject().put("error", "Could not launch second app in split screen: $app2")
    }

    private val exactPackageMap = mapOf(
        "chat" to "com.google.android.apps.dynamite",
        "google chat" to "com.google.android.apps.dynamite",
        "גוגל צ'אט" to "com.google.android.apps.dynamite",
        "youtube" to "com.google.android.youtube",
        "יוטיוב" to "com.google.android.youtube",
        "tiktok" to "com.zhiliaoapp.musically",
        "טיקטוק" to "com.zhiliaoapp.musically",
        "google" to "com.google.android.googlequicksearchbox",
        "גוגל" to "com.google.android.googlequicksearchbox",
        "files by google" to "com.google.android.apps.nbu.files",
        "קבצים" to "com.google.android.apps.nbu.files",
        "google play" to "com.android.vending",
        "play store" to "com.android.vending",
        "maps" to "com.google.android.apps.maps",
        "מפות" to "com.google.android.apps.maps",
        "settings" to "com.android.settings",
        "הגדרות" to "com.android.settings",
        "chrome" to "com.android.chrome",
        "כרום" to "com.android.chrome",
        "whatsapp" to "com.whatsapp",
        "וואטסאפ" to "com.whatsapp",
        "telegram" to "org.telegram.messenger",
        "טלגרם" to "org.telegram.messenger",
        "spotify" to "com.spotify.music",
        "ספוטיפיי" to "com.spotify.music",
        "gmail" to "com.google.android.gm",
        "ג'ימייל" to "com.google.android.gm",
        "ddmusic" to "com.ddmusic.player",
        "phone" to "com.google.android.dialer",
        "clock" to "com.google.android.deskclock",
        "calculator" to "com.google.android.calculator"
    )

    private fun resolvePackageName(appNameOrPackage: String): String? {
        val pm = context.packageManager
        val mappedPkg = exactPackageMap[appNameOrPackage.trim().lowercase()]
        if (mappedPkg != null && pm.getLaunchIntentForPackage(mappedPkg) != null) return mappedPkg
        if (pm.getLaunchIntentForPackage(appNameOrPackage) != null) return appNameOrPackage
        val mainIntent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val resolved = pm.queryIntentActivities(mainIntent, 0)
        return resolved.firstOrNull {
            it.loadLabel(pm).toString().equals(appNameOrPackage, ignoreCase = true)
        }?.activityInfo?.packageName
            ?: resolved.firstOrNull {
                it.loadLabel(pm).toString().contains(appNameOrPackage, ignoreCase = true) ||
                    it.activityInfo.packageName.contains(appNameOrPackage, ignoreCase = true)
            }?.activityInfo?.packageName
    }

    fun launchApp(appNameOrPackage: String): JSONObject {
        val pm = context.packageManager
        val mappedPkg = exactPackageMap[appNameOrPackage.trim().lowercase()]
        var launchIntent = mappedPkg?.let { pm.getLaunchIntentForPackage(it) }
            ?: pm.getLaunchIntentForPackage(appNameOrPackage)

        if (launchIntent == null) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val activities = pm.queryIntentActivities(intent, 0)
            val match = activities.firstOrNull {
                it.loadLabel(pm).toString().equals(appNameOrPackage, ignoreCase = true)
            } ?: activities.firstOrNull {
                it.loadLabel(pm).toString().contains(appNameOrPackage, ignoreCase = true)
            }
            if (match != null) {
                launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            }
        }

        if (launchIntent == null) {
            return JSONObject().put("error", "App not found: $appNameOrPackage")
        }

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            val opts = android.app.ActivityOptions.makeBasic()
            val w = context.resources.displayMetrics.widthPixels
            val h = context.resources.displayMetrics.heightPixels
            opts.setLaunchBounds(android.graphics.Rect((w * 0.05f).toInt(), (h * 0.04f).toInt(), (w * 0.95f).toInt(), (h * 0.54f).toInt()))
            try {
                val method = android.app.ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                method.invoke(opts, 5)
            } catch (_: Throwable) {}
            context.startActivity(launchIntent, opts.toBundle())
        } catch (_: Throwable) {
            context.startActivity(launchIntent)
        }
        return JSONObject().put("status", "launched").put("target", appNameOrPackage)
    }

    fun launchInSmallWindow(appNameOrPackage: String): JSONObject {
        val pm = context.packageManager
        val pkg = resolvePackageName(appNameOrPackage) ?: return launchApp(appNameOrPackage)
        val launchIntent = pm.getLaunchIntentForPackage(pkg) ?: return launchApp(appNameOrPackage)
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            val opts = android.app.ActivityOptions.makeBasic()
            val w = context.resources.displayMetrics.widthPixels
            val h = context.resources.displayMetrics.heightPixels
            opts.setLaunchBounds(android.graphics.Rect((w * 0.08f).toInt(), (h * 0.12f).toInt(), (w * 0.92f).toInt(), (h * 0.55f).toInt()))
            try {
                val method = android.app.ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                method.invoke(opts, 5) // WINDOWING_MODE_FREEFORM
            } catch (_: Throwable) {}
            context.startActivity(launchIntent, opts.toBundle())
            return JSONObject().put("status", "launched_small_window").put("target", appNameOrPackage)
        } catch (_: Throwable) {
            return launchApp(appNameOrPackage)
        }
    }
}
