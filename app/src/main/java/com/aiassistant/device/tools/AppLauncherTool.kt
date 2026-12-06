package com.aiassistant.device.tools

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

class AppLauncherTool(private val context: Context) {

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

    private fun resolvePackageName(appNameOrPackage: String): String? {
        val pm = context.packageManager
        if (pm.getLaunchIntentForPackage(appNameOrPackage) != null) return appNameOrPackage
        val mainIntent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val resolved = pm.queryIntentActivities(mainIntent, 0)
        return resolved.firstOrNull {
            it.loadLabel(pm).toString().contains(appNameOrPackage, ignoreCase = true) ||
                it.activityInfo.packageName.contains(appNameOrPackage, ignoreCase = true)
        }?.activityInfo?.packageName
    }

    fun launchApp(appNameOrPackage: String): JSONObject {
        val pm = context.packageManager
        var launchIntent = pm.getLaunchIntentForPackage(appNameOrPackage)

        if (launchIntent == null) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val match = pm.queryIntentActivities(intent, 0).firstOrNull {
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
        context.startActivity(launchIntent)
        return JSONObject().put("status", "launched").put("target", appNameOrPackage)
    }
}
