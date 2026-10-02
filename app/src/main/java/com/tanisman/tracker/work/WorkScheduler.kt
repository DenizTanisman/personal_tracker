package com.tanisman.tracker.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton

/** Everything that runs in the background, in one place. */
@Singleton
class WorkScheduler @Inject constructor(
    private val context: Context,
) {
    private val workManager get() = WorkManager.getInstance(context)

    /**
     * Queued after every capture. Needs a network, so it simply waits when
     * capture happened in airplane mode — which is exactly why capture itself
     * never touches the radio.
     */
    fun enqueueEnrichment() {
        workManager.enqueueUniqueWork(
            EnrichmentWorker.NAME,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<EnrichmentWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                // Linear, and short. This worker never fails — an item that
                // cannot be enriched is recorded as failed and the run carries
                // on — so a retry only ever means "there is more work than one
                // run could finish", and doubling the wait for that punishes
                // the largest queues hardest.
                .setBackoffCriteria(BackoffPolicy.LINEAR, Duration.ofSeconds(30))
                .build(),
        )
    }

    /**
     * Re-read every page and rewrite its summary.
     *
     * For when the extractor changes rather than the data: a fix to entity
     * decoding or to deadline detection cannot reach summaries that were
     * already written. Replaces any queued run, since a forced pass supersedes
     * an ordinary one.
     */
    fun enqueueReenrichment() {
        workManager.enqueueUniqueWork(
            EnrichmentWorker.NAME,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<EnrichmentWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .setInputData(workDataOf(EnrichmentWorker.KEY_FORCE to true))
                .build(),
        )
    }

    /** M2 — the nightly encrypted archive. */
    fun scheduleNightlyBackup() {
        workManager.enqueueUniquePeriodicWork(
            BackupWorker.NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<BackupWorker>(Duration.ofDays(1))
                .setInitialDelay(untilNext(LocalTime.of(3, 30)))
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build(),
        )
    }

    /**
     * M9 — rebuild the notification horizon.
     *
     * Also runs on every app open. A periodic job that fails to run must not be
     * the only thing standing between the user and their alarms.
     */
    fun scheduleNotificationRefresh() {
        workManager.enqueueUniquePeriodicWork(
            NotificationRefreshWorker.NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<NotificationRefreshWorker>(Duration.ofHours(12)).build(),
        )
    }

    /**
     * The hub's weather, refreshed hourly while the network is there.
     *
     * `NetworkType.CONNECTED` rather than an unconstrained job: a fetch that
     * cannot succeed should not wake the device to discover that. And hourly
     * rather than the contract's fifteen minutes — ninety-six requests a day
     * for a number that moves by a degree an hour is battery and data spent on
     * a reading that would have been right anyway.
     */
    fun scheduleWeatherRefresh() {
        workManager.enqueueUniquePeriodicWork(
            WeatherRefreshWorker.NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<WeatherRefreshWorker>(Duration.ofHours(1))
                .setConstraints(
                    androidx.work.Constraints.Builder()
                        .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                        .build(),
                )
                .build(),
        )
    }

    fun enqueueWeatherRefreshNow() {
        workManager.enqueueUniqueWork(
            "${WeatherRefreshWorker.NAME}-now",
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WeatherRefreshWorker>().build(),
        )
    }

    fun enqueueNotificationRefreshNow() {
        workManager.enqueueUniqueWork(
            "${NotificationRefreshWorker.NAME}-now",
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<NotificationRefreshWorker>().build(),
        )
    }

    fun enqueueBackupNow() {
        workManager.enqueueUniqueWork(
            "${BackupWorker.NAME}-now",
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<BackupWorker>().build(),
        )
    }

    private fun untilNext(time: LocalTime): Duration {
        val now = LocalDateTime.now()
        var next = now.toLocalDate().atTime(time)
        if (!next.isAfter(now)) next = next.plusDays(1)
        return Duration.between(now, next)
    }
}
