package com.aiassistant.device.tools

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CalendarTool(private val context: Context) {

    fun listUpcomingEvents(daysAhead: Int): JSONObject {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return JSONObject().put("error", "READ_CALENDAR permission is not granted.")
        }

        val now = System.currentTimeMillis()
        val end = now + daysAhead.coerceIn(1, 90) * 86_400_000L
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val events = JSONArray()

        val cursor = context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.EVENT_LOCATION
            ),
            "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?",
            arrayOf(now.toString(), end.toString()),
            "${CalendarContract.Events.DTSTART} ASC"
        )

        cursor?.use {
            while (it.moveToNext() && events.length() < 30) {
                val title = it.getString(0) ?: "(No title)"
                val start = it.getLong(1)
                val finish = it.getLong(2)
                val location = it.getString(3) ?: ""
                events.put(JSONObject().apply {
                    put("title", title)
                    put("start", fmt.format(Date(start)))
                    put("end", fmt.format(Date(finish)))
                    if (location.isNotBlank()) put("location", location)
                })
            }
        }

        return JSONObject().put("events", events)
    }

    fun createEvent(
        title: String,
        startMillis: Long,
        durationMinutes: Int,
        description: String
    ): JSONObject {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return JSONObject().put("error", "WRITE_CALENDAR permission is not granted.")
        }

        val calCursor = context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID),
            null,
            null,
            null
        )
        val calendarId = calCursor?.use {
            if (it.moveToFirst()) it.getLong(0) else null
        } ?: return JSONObject().put("error", "No calendar found on device.")

        val values = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, startMillis)
            put(CalendarContract.Events.DTEND, startMillis + durationMinutes * 60_000L)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DESCRIPTION, description)
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
        }

        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
        return JSONObject().put("status", if (uri != null) "created" else "failed")
            .put("title", title)
    }
}
