package com.tanisman.tracker

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import dagger.hilt.android.testing.CustomTestApplication

/**
 * The application instrumented tests run under.
 *
 * `HiltTestApplication` replaces [TrackerApp], and with it the
 * `Configuration.Provider` that WorkManager depends on — the manifest removes
 * WorkManager's own initialiser so Hilt can supply a worker factory instead.
 * Without this, any job already queued on the device (enrichment, backup, the
 * notification horizon) brings `SystemJobService` up in the middle of a test
 * run and it dies with *"WorkManager is not initialized properly"*, failing
 * tests that never touched WorkManager.
 *
 * The factory is the default one: a test that needs a Hilt-built worker should
 * construct it rather than wait for the scheduler.
 */
open class WorkAwareTestApp : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setMinimumLoggingLevel(Log.INFO).build()
}

/** Generates `TrackerTestApp_Application`, which the runner installs. */
@CustomTestApplication(WorkAwareTestApp::class)
interface TrackerTestApp
