package com.aiassistant.device.tools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

class ContactsTool(private val context: Context) {
    fun searchContacts(query: String): JSONObject {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return JSONObject().put("error", "READ_CONTACTS permission is not granted.")
        }

        val results = JSONArray()
        val cursor = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?",
            arrayOf("%$query%", "%$query%"),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        )

        cursor?.use {
            val nameIdx = it.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val phoneIdx = it.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (it.moveToNext() && results.length() < 25) {
                results.put(JSONObject().apply {
                    put("name", it.getString(nameIdx))
                    put("phone", it.getString(phoneIdx))
                })
            }
        }

        if (results.length() == 0 && query.isNotBlank()) {
            val c2 = context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
                "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?",
                arrayOf("%$query%"),
                "${ContactsContract.Contacts.DISPLAY_NAME} ASC"
            )
            c2?.use {
                val nIdx = it.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME)
                while (it.moveToNext() && results.length() < 15) {
                    val nm = it.getString(nIdx).orEmpty()
                    if (nm.isNotBlank()) results.put(JSONObject().put("name", nm).put("phone", ""))
                }
            }
        }
        return JSONObject().put("matches", results)
    }
}
