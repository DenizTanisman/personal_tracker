package com.tanisman.tracker

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.tanisman.tracker.data.db.DatabaseKeyStore
import com.tanisman.tracker.data.backup.LogVault
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.data.repo.ReminderRepository
import com.tanisman.tracker.notify.Notifications
import com.tanisman.tracker.overlay.BubbleService
import com.tanisman.tracker.ui.nav.TrackerNavHost
import com.tanisman.tracker.ui.theme.TrackerTheme
import com.tanisman.tracker.work.WorkScheduler
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /**
     * Injected as providers, not as values.
     *
     * Constructing any of these opens the encrypted database, and that is the
     * one thing in this app that is allowed to fail hard — there is no
     * plaintext fallback by design (M0.2). Injecting them directly would make
     * that failure a crash inside `super.onCreate` with nothing on screen. A
     * provider defers it to a point where it can be caught and explained.
     */
    @Inject lateinit var projector: Provider<Projector>
    @Inject lateinit var config: Provider<ConfigRepository>
    @Inject lateinit var notifications: Provider<Notifications>
    @Inject lateinit var workScheduler: Provider<WorkScheduler>
    @Inject lateinit var vault: Provider<LogVault>
    @Inject lateinit var reminders: Provider<ReminderRepository>
    @Inject lateinit var money: Provider<MoneyRepository>

    /**
     * Copy the log into the user's folder every time the app leaves the screen.
     *
     * The log is the only thing that has to survive, and app-private storage
     * does not survive an uninstall or a "clear data". Doing it here rather
     * than on every append keeps it to once per visit, and a visit is the
     * granularity at which anything actually changed.
     *
     * Failures are silent on purpose: the folder may have been moved, or the
     * card pulled out. Losing the copy is not a reason to interrupt someone who
     * is leaving the app, and the state that matters is still on the device.
     */
    override fun onStart() {
        super.onStart()
        mirrorLog()
    }

    override fun onStop() {
        super.onStop()
        mirrorLog()
    }

    /**
     * On the way in and on the way out.
     *
     * On the way out because that is when something changed; on the way in
     * because a process the system killed never got its way out. Unchanged
     * files are skipped, so the common case costs one `stat` per log.
     */
    private fun mirrorLog() {
        lifecycleScope.launch {
            runCatching {
                val uri = config.get().load().vaultUri?.let(android.net.Uri::parse) ?: return@runCatching
                vault.get().mirror(uri)
            }
        }
    }

    /**
     * The route a notification asked for, if any.
     *
     * State rather than a read of `intent`, because this activity is
     * `singleTask`: when the app is already running — which is the common case
     * for a notification arriving mid-day — the system delivers the new intent
     * to [onNewIntent] and leaves `intent` untouched. Reading it only in
     * `onCreate` made the coverage notification do nothing at all in exactly
     * the situation it exists for.
     */
    private var requestedRoute by mutableStateOf<String?>(null)

    /** Set when the bubble's spend panel handed over to record something. */
    private var openMoneyEntry by mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(Notifications.EXTRA_OPEN_ROUTE)?.let { requestedRoute = it }
        if (intent.getBooleanExtra(BubbleService.EXTRA_OPEN_ENTRY, false)) openMoneyEntry = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        requestedRoute = intent?.getStringExtra(Notifications.EXTRA_OPEN_ROUTE)
        openMoneyEntry = intent?.getBooleanExtra(BubbleService.EXTRA_OPEN_ENTRY, false) == true

        var startupError by mutableStateOf<StartupError?>(null)

        /**
         * True while the projection is being replayed from the log.
         *
         * The rebuild used to run in the background with the app fully usable
         * on top of it, which was wrong in both directions: writes made during
         * it were lost, and once they were made to wait for it instead, a log
         * big enough to take minutes turned that wait into an ANR. On a 52,000
         * event log the replay is minutes of solid CPU, so the honest thing is
         * to say so and hold the screen until it is done.
         */
        var rebuilding by mutableStateOf(false)

        try {
            notifications.get().ensureChannels()
            val projectorInstance = projector.get()
            val configRepository = config.get()
            val scheduler = workScheduler.get()

            lifecycleScope.launch {
                configRepository.load()
                // Before the rebuild, not after: monthly category limits were
                // written straight to the table for a year, and a rebuild is
                // precisely what erases the rows this reads. One shot, guarded
                // by a marker in `meta`.
                runCatching { money.get().migrateCategoryLimits() }
                // The projection is a cache. A schema bump drops and replays it
                // rather than migrating, which is the point of the log being
                // canonical (M0.5).
                if (projectorInstance.needsRebuild()) {
                    rebuilding = true
                    // The screen going off is not a pause: the phone freezes a
                    // backgrounded process, the replay stops where it stood,
                    // and the next launch starts it again from the beginning.
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    try {
                        projectorInstance.rebuild()
                    } finally {
                        rebuilding = false
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }

                // Background scheduling is a convenience, not a precondition.
                // A device that refuses to schedule work should still show the
                // day's plan, so this cannot be allowed to reach the UI thread
                // as an uncaught exception.
                // The reminders the app ships with, created once. Guarded by a
                // marker in the config, so deleting one does not bring it back
                // on the next launch.
                runCatching { reminders.get().seedDefaults() }

                runCatching {
                    scheduler.scheduleNightlyBackup()
                    scheduler.scheduleNotificationRefresh()
                    scheduler.scheduleWeatherRefresh()
                    // Once on open as well as hourly. The periodic job does not
                    // run when it is scheduled, so without this the first
                    // weather a new widget shows is up to an hour away — and
                    // "henüz alınmadı" for an hour reads as broken.
                    scheduler.enqueueWeatherRefreshNow()
                    // Alarms do not survive a reboot; rebuilding on open is one
                    // of three independent triggers that keep the horizon right.
                    // This one also arms the standing reminders, the prayer
                    // notifications, the coverage watchdog and the midnight
                    // rollover — see NotificationRefreshWorker.
                    scheduler.enqueueNotificationRefreshNow()
                }
            }
        } catch (e: DatabaseKeyStore.UnavailableException) {
            startupError = StartupError(
                title = "Şifreli depolama açılamadı",
                body = "Uygulama şifresiz bir veritabanıyla çalışmaz. Cihazın ekran " +
                    "kilidi ve anahtar deposu kullanılabilir durumda olmalı.",
            )
        } catch (t: Throwable) {
            // The message never carries a stack trace (0.4 GÜVENLİK PROTOKOLÜ).
            startupError = StartupError(
                title = "Başlatılamadı",
                body = "Veri katmanı hazırlanamadı.",
            )
        }

        setContent {
            TrackerTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    val error = startupError
                    if (error != null) {
                        Column(
                            Modifier.fillMaxSize().padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(error.title, style = MaterialTheme.typography.titleLarge)
                            Text(
                                error.body,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                    } else if (rebuilding) {
                        // Nothing else is composed: every screen writes as it
                        // opens, and a write now would queue behind the rebuild
                        // and take the main thread's patience with it.
                        Column(
                            Modifier.fillMaxSize().padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator()
                            Text(
                                "Veriler yeniden kuruluyor",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 24.dp),
                            )
                            Text(
                                "Sürüm değişti, defter olay günlüğünden yeniden " +
                                    "hesaplanıyor. Uygulamayı açık tut; birkaç dakika sürebilir.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                    } else {
                        TrackerNavHost(
                            openRoute = requestedRoute,
                            onRouteConsumed = { requestedRoute = null },
                            openMoneyEntry = openMoneyEntry,
                            onMoneyEntryConsumed = { openMoneyEntry = false },
                        )
                    }
                }
            }
        }
    }

    private data class StartupError(val title: String, val body: String)
}
