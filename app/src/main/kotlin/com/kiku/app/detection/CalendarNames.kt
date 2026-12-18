package com.kiku.app.detection

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

/** Invited names are suggestions, never proof of attendance or voice identity (ADR-0021). */
data class ScheduledMeeting(val id: String, val title: String, val startMs: Long, val endMs: Long, val invited: List<String>)

class CalendarNames(private val context: Context) {
    fun current(nowMs: Long): ScheduledMeeting? {
        if (!permitted(Manifest.permission.READ_CALENDAR)) return null
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
            ContentUris.appendId(this, nowMs - 5 * 60_000)
            ContentUris.appendId(this, nowMs + 5 * 60_000)
        }.build()
        val columns = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN, CalendarContract.Instances.END)
        val candidates = context.contentResolver.query(uri, columns, null, null, CalendarContract.Instances.BEGIN)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val eventId = cursor.getLong(0)
                    val title = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                    val start = cursor.getLong(2)
                    val end = cursor.getLong(3)
                    add(ScheduledMeeting("$eventId-$start", title, start, end, attendees(eventId)))
                }
            }
        }.orEmpty()
        return candidates.minByOrNull { if (nowMs in it.startMs..it.endMs) 0 else kotlin.math.abs(nowMs - it.startMs) }
    }

    fun contacts(prefix: String): List<String> {
        if (prefix.isBlank() || !permitted(Manifest.permission.READ_CONTACTS)) return emptyList()
        return context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} LIKE ?", arrayOf("${prefix.replace("%", "")}%"),
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)?.use { cursor ->
            buildList {
                while (size < 3 && cursor.moveToNext()) cursor.getString(0)?.let { add(it) }
            }
        }.orEmpty()
    }

    private fun attendees(eventId: Long): List<String> = context.contentResolver.query(CalendarContract.Attendees.CONTENT_URI,
        arrayOf(CalendarContract.Attendees.ATTENDEE_NAME, CalendarContract.Attendees.ATTENDEE_EMAIL),
        "${CalendarContract.Attendees.EVENT_ID} = ?", arrayOf(eventId.toString()), null)?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val name = cursor.getString(0)?.takeIf { it.isNotBlank() }
                    ?: cursor.getString(1)?.substringBefore('@')?.takeIf { it.isNotBlank() }
                if (name != null) add(name)
            }
        }.distinct()
    }.orEmpty()

    private fun permitted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
