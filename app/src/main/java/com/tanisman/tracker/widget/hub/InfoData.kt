package com.tanisman.tracker.widget.hub

import android.content.Context
import com.tanisman.tracker.data.weather.WeatherRepository
import com.tanisman.tracker.widget.entry
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * The three slots of the info section: clock, weather, calendar (contract §6.1).
 *
 * The clock is not in here. It is a `TextClock`, which the platform ticks with
 * no work from the app at all — putting the time in this object would mean the
 * widget had to be refreshed once a minute for ever to keep it honest.
 */
data class InfoData(
    val weather: WeatherRepository.Reading?,
    /** Why there is no weather, when there is none. */
    val weatherNote: String?,
    val nextEvent: Event?,
    val eventCount: Int,
) {
    data class Event(val title: String, val time: String?) {
        /** An all-day event has no hour, and pretending it has one is a lie. */
        val when_: String get() = time ?: "saatsiz"
    }

    companion object {
        private val HHMM = DateTimeFormatter.ofPattern("HH:mm")

        suspend fun load(context: Context, today: LocalDate = LocalDate.now()): InfoData {
            val weatherRepo = runCatching { entry(context).weather() }.getOrNull()
            val reading = weatherRepo?.let { runCatching { it.cached() }.getOrNull() }
            val note = when {
                weatherRepo == null -> "hava durumu yok"
                !weatherRepo.canLocate() -> "konum izni yok"
                reading == null -> "henüz alınmadı"
                else -> null
            }

            val events = runCatching {
                entry(context).planRepository().calendarEvents(today)
            }.getOrDefault(emptyList())
            // The next one still ahead, or the first of the day once they have
            // all passed: a widget showing "09:00 toplantı" at six in the
            // evening is worse than showing nothing.
            val now = LocalTime.now()
            val upcoming = events.firstOrNull { event ->
                event.startMin?.let { it >= now.hour * 60 + now.minute } ?: true
            } ?: events.firstOrNull()

            return InfoData(
                weather = reading,
                weatherNote = note,
                nextEvent = upcoming?.let {
                    Event(
                        title = it.title,
                        time = it.startMin?.let { m -> LocalTime.of(m / 60, m % 60).format(HHMM) },
                    )
                },
                eventCount = events.size,
            )
        }
    }
}
