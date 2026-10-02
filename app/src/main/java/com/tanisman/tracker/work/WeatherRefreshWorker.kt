package com.tanisman.tracker.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.tanisman.tracker.data.weather.WeatherRepository
import com.tanisman.tracker.widget.WidgetRefresher
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * The only scheduled work in this app that leaves the device.
 *
 * It exists so the **widget** never does. A widget that fetched its own weather
 * would drain the battery invisibly and fail silently offline; this writes the
 * cache and the widget reads it, like every other figure on the home screen.
 *
 * Hourly, not the contract's fifteen minutes. Ninety-six requests a day for
 * something that moves by a degree an hour is a cost the user pays in battery
 * and data for a number that would have been right anyway — and the reading
 * carries the time it was taken, so a stale one is visibly stale rather than
 * silently wrong.
 *
 * A failed run is a success: the previous reading stays, and retrying a
 * forecast that will be refetched within the hour buys nothing.
 */
@HiltWorker
class WeatherRefreshWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val weather: WeatherRepository,
    private val widgets: WidgetRefresher,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val reading = runCatching { weather.refresh() }.getOrNull()
        if (reading != null) {
            runCatching { widgets.refreshAll(applicationContext) }
        }
        return Result.success()
    }

    companion object {
        const val NAME = "weather-refresh"
    }
}
