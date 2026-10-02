package com.tanisman.tracker

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * The application.
 *
 * WorkManager's own initialiser is removed in the manifest so that Hilt can
 * supply a worker factory instead — every worker in this app takes constructor
 * dependencies. Removing the initialiser **without** providing this
 * configuration would leave `WorkManager.getInstance` throwing, and enrichment,
 * backup and the notification horizon would all fail silently in the
 * background where nobody would see it.
 */
@HiltAndroidApp
class TrackerApp : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            // Release builds stay quiet; a background job's log line is not
            // something the user can act on.
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) Log.INFO else Log.ERROR)
            .build()
}
