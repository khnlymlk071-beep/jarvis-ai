package com.aiassistant.device.tools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CallLogTool(private val context: Context) {
    fun getRecentCalls(limit: Int): JSONObject {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return JSONObject().put("error", "READ_CALL_LOG permission not granted.")
        }
        val arr = JSONArray()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val cursor = context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.NUMBER,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION
            ),
            null,
            null,
            "${CallLog.Calls.DATE} DESC"
        )
        cursor?.use {
            while (it.moveToNext() && arr.length() < limit.coerceIn(1, 30)) {
                val typeStr = when (it.getInt(2)) {
                    CallLog.Calls.INCOMING_TYPE -> "incoming"
                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    CallLog.Calls.MISSED_TYPE -> "missed"
                    else -> "other"
                }
                arr.put(JSONObject().apply {
                    put("name", it.getString(0) ?: "")
                    put("number", it.getString(1) ?: "")
                    put("type", typeStr)
                    put("date", fmt.format(Date(it.getLong(3))))
                    put("durationSec", it.getLong(4))
                })
            }
        }
        return JSONObject().put("calls", arr)
    }
}
