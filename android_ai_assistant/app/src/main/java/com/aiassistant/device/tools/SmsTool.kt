package com.aiassistant.device.tools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SmsTool(private val context: Context) {

    fun readRecentSms(limit: Int): JSONObject {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return JSONObject().put("error", "READ_SMS permission is not granted.")
        }

        val list = JSONArray()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val cursor = context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
            null,
            null,
            "${Telephony.Sms.DATE} DESC"
        )

        cursor?.use {
            while (it.moveToNext() && list.length() < limit.coerceIn(1, 30)) {
                list.put(JSONObject().apply {
                    put("address", it.getString(0) ?: "")
                    put("body", it.getString(1) ?: "")
                    put("date", fmt.format(Date(it.getLong(2))))
                    put("type", if (it.getInt(3) == Telephony.Sms.MESSAGE_TYPE_SENT) "sent" else "received")
                })
            }
        }

        return JSONObject().put("messages", list)
    }

    fun sendSms(phoneNumber: String, message: String): JSONObject {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return JSONObject().put("error", "SEND_SMS permission is not granted.")
        }

        val smsManager = context.getSystemService(SmsManager::class.java)
        smsManager.sendTextMessage(phoneNumber, null, message, null, null)
        return JSONObject().put("status", "sent").put("to", phoneNumber)
    }
}
