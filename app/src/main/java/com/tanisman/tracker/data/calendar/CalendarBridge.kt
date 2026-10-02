package com.tanisman.tracker.data.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.tanisman.tracker.data.db.entity.BlockEntity
import com.tanisman.tracker.data.repo.hhmmToMinutes
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The calendar bridge (M17, flow C19).
 *
 * Writing is **one-way** into a dedicated calendar the app creates and owns.
 * Reading is free/busy only: this queries start and end times and nothing else,
 * so no event title, description or attendee ever enters the app.
 *
 * A calendar event cannot carry a `ref`, a block state or a notification
 * policy, so an event edited outside the app is treated purely as busy time.
 * Editing something in Google Calendar therefore changes no app state — the
 * next scheduler run simply sees a busy interval.
 */
@Singleton
private const val JULIAN_EPOCH_DAY = 2_440_588L

class CalendarBridge @Inject constructor(
    private val context: Context,
) {
    data class BusyInterval(val date: LocalDate, val startMin: Int, val endMin: Int)

    /**
     * An event on a day, as it is shown rather than as it constrains.
     *
     * [startMin] is null for an all-day event: it has no hour, and inventing
     * one would put a birthday at midnight.
     */
    data class DayEvent(
        val title: String,
        val startMin: Int?,
        val endMin: Int?,
        val allDay: Boolean,
        val calendar: String?,
    )

    fun canRead(): Boolean = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_CALENDAR,
    ) == PackageManager.PERMISSION_GRANTED

    fun canWrite(): Boolean = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.WRITE_CALENDAR,
    ) == PackageManager.PERMISSION_GRANTED

    /**
     * Find or create the app's own calendar.
     *
     * A dedicated calendar means the app never has to distinguish its own
     * events from anyone else's, and the user can hide or delete the whole
     * thing in one action.
     */
    suspend fun ensureCalendar(name: String): Long? = withContext(Dispatchers.IO) {
        if (!canWrite()) return@withContext null

        val existing = context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID),
            "${CalendarContract.Calendars.ACCOUNT_TYPE} = ? AND ${CalendarContract.Calendars.NAME} = ?",
            arrayOf(CalendarContract.ACCOUNT_TYPE_LOCAL, name),
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
        if (existing != null) return@withContext existing

        val uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, name)
            .appendQueryParameter(
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.ACCOUNT_TYPE_LOCAL,
            )
            .build()

        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, name)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, name)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, name)
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF4C8DFF.toInt())
            put(
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.CAL_ACCESS_OWNER,
            )
            put(CalendarContract.Calendars.OWNER_ACCOUNT, name)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, ZoneId.systemDefault().id)
        }
        runCatching { context.contentResolver.insert(uri, values) }
            .getOrNull()
            ?.let { ContentUris.parseId(it) }
    }

    /**
     * Write the week's blocks. Existing events in the range are cleared first,
     * so the calendar is a projection of the plan and never accumulates
     * leftovers from a week that was reloaded.
     */
    suspend fun writeBlocks(
        calendarId: Long,
        blocks: List<BlockEntity>,
        from: LocalDate,
        to: LocalDate,
    ): Int = withContext(Dispatchers.IO) {
        if (!canWrite()) return@withContext 0
        clearRange(calendarId, from, to)

        var written = 0
        val zone = ZoneId.systemDefault()
        for (block in blocks) {
            val date = runCatching { LocalDate.parse(block.date) }.getOrNull() ?: continue
            val startMin = hhmmToMinutes(block.start)
            val start = date.atStartOfDay(zone).plusMinutes(startMin.toLong()).toInstant().toEpochMilli()
            val end = start + block.durMin * 60_000L

            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, block.title)
                put(CalendarContract.Events.DTSTART, start)
                put(CalendarContract.Events.DTEND, end)
                put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
                // The app owns its reminders; duplicating them here would ring
                // twice for the same block.
                put(CalendarContract.Events.HAS_ALARM, 0)
                put(
                    CalendarContract.Events.AVAILABILITY,
                    CalendarContract.Events.AVAILABILITY_BUSY,
                )
            }
            if (runCatching { context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) }
                    .getOrNull() != null
            ) {
                written++
            }
        }
        written
    }

    private fun clearRange(calendarId: Long, from: LocalDate, to: LocalDate) {
        val zone = ZoneId.systemDefault()
        val start = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        runCatching {
            context.contentResolver.delete(
                CalendarContract.Events.CONTENT_URI,
                "${CalendarContract.Events.CALENDAR_ID} = ? AND " +
                    "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} < ?",
                arrayOf(calendarId.toString(), start.toString(), end.toString()),
            )
        }
    }

    /**
     * Read every other calendar as busy intervals.
     *
     * The projection deliberately contains no title and no description. What is
     * not read cannot leak.
     */
    suspend fun readBusy(
        from: LocalDate,
        to: LocalDate,
        excludeCalendarId: Long?,
    ): List<BusyInterval> = withContext(Dispatchers.IO) {
        if (!canRead()) return@withContext emptyList()

        val zone = ZoneId.systemDefault()
        val rangeStart = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val rangeEnd = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(rangeStart.toString())
            .appendPath(rangeEnd.toString())
            .build()

        val projection = arrayOf(
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.AVAILABILITY,
            CalendarContract.Instances.CALENDAR_ID,
        )

        val out = mutableListOf<BusyInterval>()
        runCatching {
            context.contentResolver.query(uri, projection, null, null, "${CalendarContract.Instances.BEGIN} ASC")
        }.getOrNull()?.use { cursor ->
            while (cursor.moveToNext()) {
                val calendarId = cursor.getLong(4)
                if (excludeCalendarId != null && calendarId == excludeCalendarId) continue
                // A free-marked event is not a constraint.
                if (cursor.getInt(3) == CalendarContract.Instances.AVAILABILITY_FREE) continue
                // An all-day event blocks nothing in particular.
                if (cursor.getInt(2) == 1) continue

                val begin = cursor.getLong(0)
                val end = cursor.getLong(1)
                val beginDateTime = java.time.Instant.ofEpochMilli(begin).atZone(zone)
                val endDateTime = java.time.Instant.ofEpochMilli(end).atZone(zone)

                // An event crossing midnight becomes one interval per day, so
                // the scheduler's per-day free list stays correct.
                var day = beginDateTime.toLocalDate()
                while (!day.isAfter(endDateTime.toLocalDate())) {
                    val startMin = if (day == beginDateTime.toLocalDate()) {
                        beginDateTime.hour * 60 + beginDateTime.minute
                    } else {
                        0
                    }
                    val endMin = if (day == endDateTime.toLocalDate()) {
                        endDateTime.hour * 60 + endDateTime.minute
                    } else {
                        1440
                    }
                    if (endMin > startMin) out += BusyInterval(day, startMin, endMin)
                    day = day.plusDays(1)
                }
            }
        }
        out
    }

    /**
     * One day's events, with their names.
     *
     * Separate from [readBusy] and deliberately so. The busy read takes start
     * and end and nothing else, because the *scheduler* has no business knowing
     * what an appointment is called — it only needs to know the hour is taken.
     * This read is for the person looking at their day, who does need to know,
     * and who owns both the calendar and this app.
     *
     * Nothing here is stored. The events are read when the day is shown and
     * thrown away with the screen, so the log never carries a calendar's
     * contents and a restored backup cannot leak one.
     *
     * An all-day event keeps no time, which is the honest answer rather than
     * 00:00: it is a label on the day, not an hour of it.
     */
    suspend fun readEvents(
        date: LocalDate,
        excludeCalendarId: Long?,
    ): List<DayEvent> = withContext(Dispatchers.IO) {
        if (!canRead()) return@withContext emptyList()

        val zone = ZoneId.systemDefault()
        val rangeStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val rangeEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        // Android counts all-day events in Julian days, which is the only way
        // to ask "is this on that day" without a timezone shifting a birthday
        // onto the evening before it.
        val julian = date.toEpochDay() + JULIAN_EPOCH_DAY

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(rangeStart.toString())
            .appendPath(rangeEnd.toString())
            .build()

        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Instances.START_DAY,
            CalendarContract.Instances.END_DAY,
        )

        val out = mutableListOf<DayEvent>()
        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )
        }.getOrNull()?.use { cursor ->
            while (cursor.moveToNext()) {
                val calendarId = cursor.getLong(4)
                if (excludeCalendarId != null && calendarId == excludeCalendarId) continue
                val allDay = cursor.getInt(3) == 1
                val title = cursor.getString(0)?.trim().orEmpty().ifEmpty { "(başlıksız)" }
                val calendarName = cursor.getString(5)?.trim()?.takeIf { it.isNotEmpty() }

                if (allDay) {
                    val startDay = cursor.getInt(6)
                    val endDay = cursor.getInt(7)
                    if (julian < startDay || julian > endDay) continue
                    out += DayEvent(title, null, null, allDay = true, calendar = calendarName)
                    continue
                }

                val begin = java.time.Instant.ofEpochMilli(cursor.getLong(1)).atZone(zone)
                val end = java.time.Instant.ofEpochMilli(cursor.getLong(2)).atZone(zone)
                // An event that runs over midnight shows the part of it that is
                // on this day, so "yarın 01:00'e kadar" does not read as a
                // meeting starting at one in the morning.
                val startMin = if (begin.toLocalDate() == date) begin.hour * 60 + begin.minute else 0
                val endMin = if (end.toLocalDate() == date) end.hour * 60 + end.minute else 1440
                out += DayEvent(title, startMin, endMin, allDay = false, calendar = calendarName)
            }
        }
        // Whole-day labels first, then the hours in order.
        out.sortedWith(compareBy({ !it.allDay }, { it.startMin ?: 0 }))
    }

    /** C19 — busy intervals as `WEEK INPUT` exception lines. */
    fun asExceptionLines(intervals: List<BusyInterval>): List<String> = intervals.map { interval ->
        val day = interval.date.dayOfWeek.getDisplayName(
            java.time.format.TextStyle.SHORT,
            java.util.Locale.ENGLISH,
        ).lowercase()
        "$day %02d:%02d-%02d:%02d  meşgul".format(
            interval.startMin / 60,
            interval.startMin % 60,
            interval.endMin / 60,
            interval.endMin % 60,
        )
    }
}
