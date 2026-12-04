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
