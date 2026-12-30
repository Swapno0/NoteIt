package com.noteit.app.data.repository

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.TimeZone

data class DeviceCalendarInfo(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val accountType: String,
    val colorHex: String,
    val isGoogle: Boolean,
    val isPrimary: Boolean,
    val isWritable: Boolean
)

data class DeviceCalendarEvent(
    val instanceId: Long,
    val eventId: Long,
    val calendarId: Long,
    val calendarName: String,
    val title: String,
    val description: String,
    val location: String,
    val colorHex: String,
    val startEpochDay: Long,
    val endEpochDay: Long,
    val startTimeMinutes: Int?,
    val endTimeMinutes: Int?,
    val isAllDay: Boolean,
    val isRecurring: Boolean = false,
    val instanceBeginMillis: Long = 0L
)

/**
 * Free, zero-setup Google Calendar integration via Android's built-in CalendarContract Provider.
 * Works offline and syncs automatically with Google Calendar accounts already on the device.
 */
class DeviceCalendarRepository(private val context: Context) {

    fun hasReadPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    fun hasWritePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    suspend fun listCalendars(): List<DeviceCalendarInfo> = withContext(Dispatchers.IO) {
        if (!hasReadPermission()) return@withContext emptyList()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
        )
        val result = mutableListOf<DeviceCalendarInfo>()
        runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                "(${CalendarContract.Calendars.VISIBLE} = 1 OR ${CalendarContract.Calendars.SYNC_EVENTS} = 1) AND ${CalendarContract.Calendars.DELETED} = 0",
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val displayName = cursor.getString(1).orEmpty().ifBlank { "Calendar" }
                    val accountName = cursor.getString(2).orEmpty()
                    val accountType = cursor.getString(3).orEmpty()
                    val colorInt = cursor.getInt(4)
                    val isPrimary = cursor.getInt(5) == 1
                    val accessLevel = cursor.getInt(6)
                    val isGoogle = accountType.equals("com.google", ignoreCase = true)
                    val isWritable = accessLevel >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
                    result.add(
                        DeviceCalendarInfo(
                            id = id,
                            displayName = displayName,
                            accountName = accountName,
                            accountType = accountType,
                            colorHex = String.format("#%06X", 0xFFFFFF and colorInt),
                            isGoogle = isGoogle,
                            isPrimary = isPrimary,
                            isWritable = isWritable
                        )
                    )
                }
            }
        }
        result.sortedWith(compareByDescending<DeviceCalendarInfo> { it.isGoogle }.thenByDescending { it.isPrimary }.thenBy { it.displayName.lowercase() })
    }

    suspend fun queryInstancesInWindow(
        startEpochDay: Long,
        endEpochDay: Long,
        calendarsById: Map<Long, DeviceCalendarInfo>,
        includedCalendarIds: Set<Long>? = null
    ): List<DeviceCalendarEvent> = withContext(Dispatchers.IO) {
        if (!hasReadPermission()) return@withContext emptyList()
        if (includedCalendarIds != null && includedCalendarIds.isEmpty()) return@withContext emptyList()
        val zone = ZoneId.systemDefault()
        // Pad window by 1 day on each side so UTC all-day boundaries never clip in +/- timezones.
        val beginMillis = LocalDate.ofEpochDay(startEpochDay - 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val endMillis = LocalDate.ofEpochDay(endEpochDay + 2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
            ContentUris.appendId(this, beginMillis)
            ContentUris.appendId(this, endMillis)
        }.build()

        val projection = arrayOf(
            CalendarContract.Instances._ID,
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DISPLAY_COLOR,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.RRULE,
            CalendarContract.Instances.RDATE
        )

        val selection = if (includedCalendarIds != null) {
            "${CalendarContract.Instances.CALENDAR_ID} IN (${includedCalendarIds.joinToString(",")})"
        } else {
            "${CalendarContract.Instances.VISIBLE} = 1"
        }

        val events = mutableListOf<DeviceCalendarEvent>()
        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                selection,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val instanceId = cursor.getLong(0)
                    val eventId = cursor.getLong(1)
                    val calendarId = cursor.getLong(2)
                    val title = cursor.getString(3).orEmpty().ifBlank { "(No title)" }
                    val description = cursor.getString(4).orEmpty()
                    val location = cursor.getString(5).orEmpty()
                    val colorInt = cursor.getInt(6)
                    val begin = cursor.getLong(7)
                    val end = cursor.getLong(8)
                    val isAllDay = cursor.getInt(9) == 1
                    val isRecurring = !cursor.getString(10).isNullOrBlank() || !cursor.getString(11).isNullOrBlank()

                    val cal = calendarsById[calendarId]
                    val colorHex = if (colorInt != 0) {
                        String.format("#%06X", 0xFFFFFF and colorInt)
                    } else {
                        cal?.colorHex ?: "#0EA5E9"
                    }

                    val startDay: Long
                    val endDay: Long
                    val startMin: Int?
                    val endMin: Int?
                    if (isAllDay) {
                        val range = PlannerEngine.convertAllDayUtcRangeToEpochDays(begin, end)
                        startDay = range.first
                        endDay = range.second
                        startMin = null
                        endMin = null
                    } else {
                        val startDt = Instant.ofEpochMilli(begin).atZone(zone)
                        val endDt = Instant.ofEpochMilli(maxOf(end, begin)).atZone(zone)
                        startDay = startDt.toLocalDate().toEpochDay()
                        val endsAtMidnight = end > begin &&
                            endDt.hour == 0 && endDt.minute == 0 && endDt.second == 0 && endDt.nano == 0 &&
                            endDt.toLocalDate().toEpochDay() > startDay
                        if (endsAtMidnight) {
                            endDay = endDt.toLocalDate().minusDays(1).toEpochDay().coerceAtLeast(startDay)
                            startMin = startDt.hour * 60 + startDt.minute
                            endMin = 1439
                        } else {
                            endDay = endDt.toLocalDate().toEpochDay().coerceAtLeast(startDay)
                            startMin = startDt.hour * 60 + startDt.minute
                            endMin = endDt.hour * 60 + endDt.minute
                        }
                    }

                    if (startDay > endEpochDay || endDay < startEpochDay) continue

                    events.add(
                        DeviceCalendarEvent(
                            instanceId = instanceId,
                            eventId = eventId,
                            calendarId = calendarId,
                            calendarName = cal?.displayName ?: "Google Calendar",
                            title = title,
                            description = description,
                            location = location,
                            colorHex = colorHex,
                            startEpochDay = startDay,
                            endEpochDay = endDay,
                            startTimeMinutes = startMin,
                            endTimeMinutes = endMin,
                            isAllDay = isAllDay,
                            isRecurring = isRecurring,
                            instanceBeginMillis = begin
                        )
                    )
                }
            }
        }
        events
    }

    suspend fun insertEvent(
        calendarId: Long,
        title: String,
        description: String,
        location: String,
        startEpochDay: Long,
        endEpochDay: Long,
        startTimeMinutes: Int?,
        endTimeMinutes: Int?,
        isAllDay: Boolean,
        recurrenceRule: RecurrenceRule = RecurrenceRule.NONE
    ): Long? = withContext(Dispatchers.IO) {
        if (!hasWritePermission()) return@withContext null
        val safeEnd = maxOf(startEpochDay, endEpochDay)
        val dtStart: Long
        val dtEnd: Long
        val tz: String
        val durationIso: String
        if (isAllDay) {
            dtStart = LocalDate.ofEpochDay(startEpochDay).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            dtEnd = LocalDate.ofEpochDay(safeEnd + 1L).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            tz = "UTC"
            val days = (safeEnd - startEpochDay + 1L).coerceAtLeast(1L)
            durationIso = "P${days}D"
        } else {
            val zone = ZoneId.systemDefault()
            val sMin = (startTimeMinutes ?: 9 * 60).coerceIn(0, 1439)
            val eMin = (endTimeMinutes ?: (sMin + 60)).coerceIn(0, 1439)
            dtStart = LocalDate.ofEpochDay(startEpochDay)
                .atTime(sMin / 60, sMin % 60)
                .atZone(zone).toInstant().toEpochMilli()
            val rawEnd = LocalDate.ofEpochDay(safeEnd)
                .atTime(eMin / 60, eMin % 60)
                .atZone(zone).toInstant().toEpochMilli()
            dtEnd = maxOf(rawEnd, dtStart + 15 * 60_000L)
            tz = TimeZone.getDefault().id
            val mins = ((dtEnd - dtStart) / 60_000L).coerceAtLeast(15L)
            durationIso = "PT${mins}M"
        }

        val rrule = buildGoogleRrule(recurrenceRule, startEpochDay, isAllDay = isAllDay)

        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, title.trim().ifEmpty { "Untitled Event" })
            put(CalendarContract.Events.DESCRIPTION, description.trim())
            put(CalendarContract.Events.EVENT_LOCATION, location.trim())
            put(CalendarContract.Events.DTSTART, dtStart)
            if (rrule != null) {
                put(CalendarContract.Events.DURATION, durationIso)
                put(CalendarContract.Events.RRULE, rrule)
            } else {
                put(CalendarContract.Events.DTEND, dtEnd)
            }
            put(CalendarContract.Events.ALL_DAY, if (isAllDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, tz)
        }
        runCatching {
            val inserted = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            inserted?.lastPathSegment?.toLongOrNull()
        }.getOrNull()
    }

    suspend fun deleteSingleOccurrence(
        eventId: Long,
        originalInstanceTimeMillis: Long,
        isAllDay: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        if (!hasWritePermission()) return@withContext false
        runCatching {
            val exceptionUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_EXCEPTION_URI, eventId)
            val values = ContentValues().apply {
                put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, originalInstanceTimeMillis)
                put(CalendarContract.Events.ORIGINAL_ALL_DAY, if (isAllDay) 1 else 0)
                put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CANCELED)
            }
            context.contentResolver.insert(exceptionUri, values) != null
        }.getOrDefault(false)
    }

    suspend fun deleteEvent(eventId: Long): Boolean = withContext(Dispatchers.IO) {
        if (!hasWritePermission()) return@withContext false
        runCatching {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            context.contentResolver.delete(uri, null, null) > 0
        }.getOrDefault(false)
    }

    companion object {
        internal fun buildGoogleRrule(
            rule: RecurrenceRule,
            startEpochDay: Long,
            isAllDay: Boolean = false,
            zone: ZoneId = ZoneId.systemDefault()
        ): String? {
            if (rule == RecurrenceRule.NONE) return null
            val untilSuffix = RecurrenceSpec.defaultUntilEpochDay(rule, startEpochDay)?.let { untilDay ->
                if (isAllDay) {
                    val formatted = LocalDate.ofEpochDay(untilDay).format(DateTimeFormatter.BASIC_ISO_DATE)
                    ";UNTIL=$formatted"
                } else {
                    val utcEnd = LocalDate.ofEpochDay(untilDay)
                        .atTime(23, 59, 59)
                        .atZone(zone)
                        .withZoneSameInstant(ZoneOffset.UTC)
                    val formatted = utcEnd.format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"))
                    ";UNTIL=$formatted"
                }
            }.orEmpty()
            return when (rule) {
                RecurrenceRule.NONE -> null
                RecurrenceRule.DAILY -> "FREQ=DAILY$untilSuffix"
                RecurrenceRule.WEEKDAYS -> "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR$untilSuffix"
                RecurrenceRule.WEEKLY -> "FREQ=WEEKLY$untilSuffix"
                RecurrenceRule.MONTHLY -> "FREQ=MONTHLY$untilSuffix"
            }
        }
    }
}
