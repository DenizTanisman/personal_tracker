package com.tanisman.tracker.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.backup.BackupManager
import com.tanisman.tracker.data.backup.LogVault
import com.tanisman.tracker.data.db.DatabaseKeyStore
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.repo.AppConfig
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.ml.ModelRegistry
import com.tanisman.tracker.work.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val config: ConfigRepository,
    private val projector: Projector,
    private val log: EventLog,
    private val db: TrackerDatabase,
    private val backups: BackupManager,
    private val vault: LogVault,
    private val keyStore: DatabaseKeyStore,
    private val models: ModelRegistry,
    private val plan: PlanRepository,
    private val work: WorkScheduler,
    private val demo: com.tanisman.tracker.data.repo.DemoData,
    private val money: com.tanisman.tracker.data.repo.MoneyRepository,
    private val notifications: com.tanisman.tracker.notify.Notifications,
    private val prayerTableWatchdog: com.tanisman.tracker.notify.PrayerTableWatchdog,
    private val widgets: com.tanisman.tracker.widget.WidgetRefresher,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    data class Diagnostics(
        val stateHash: String? = null,
        val logBytes: Long = 0,
        val eventCount: Int = 0,
        val duplicatesDropped: Int = 0,
        val malformedSkipped: Int = 0,
        /** Events the log held but the projection could not apply. */
        val skippedEvents: Int = 0,
        val lastRebuildMillis: Long = 0,
        val encrypted: Boolean = true,
        val modelStatus: ModelRegistry.Status? = null,
        val prayerToday: String? = null,
        val prayerFallback: Boolean = false,
    )

    data class State(
        val config: AppConfig = AppConfig(),
        val errors: List<String> = emptyList(),
        val diagnostics: Diagnostics = Diagnostics(),
        val archives: List<BackupManager.Archive> = emptyList(),
        val vault: LogVault.Status = LogVault.Status(false, null, 0, 0),
        val message: String? = null,
        val busy: Boolean = false,
        /** How many days of published prayer times are stored. */
        val prayerTable: PlanRepository.PrayerTable = PlanRepository.PrayerTable(0, null, null),
        /** How far the list still reaches, for the card's closed summary. */
        val prayerCoverage: PlanRepository.PrayerTableCoverage? = null,
        /** What "bu tarihe kadar sil" would remove, asked before it is done. */
        val clearPreview: PlanRepository.PlanClearPreview? = null,
        /** What resetting the ledger would remove, asked before it is done. */
        val resetPreview: com.tanisman.tracker.data.repo.MoneyRepository.LedgerResetPreview? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val loaded = config.load()
            _state.update { it.copy(config = loaded, archives = backups.archives()) }
            refreshDiagnostics()
            refreshVault()
        }
    }

    /** What the last demo seed created, for the checklist on screen. */
    private val _demoResult = MutableStateFlow<List<com.tanisman.tracker.data.repo.DemoData.Seeded>>(emptyList())
    val demoResult: StateFlow<List<com.tanisman.tracker.data.repo.DemoData.Seeded>> =
        _demoResult.asStateFlow()

    /**
     * Post the next subscription warning now, without waiting for 13:00.
     *
     * The same call the alarm makes, so what appears is what would appear —
     * including the deep link into the row. The alarm's *delivery* is a
     * separate thing and can only be checked by waiting for it; this checks
     * everything after delivery.
     */
    fun testSubscriptionNotification() {
        viewModelScope.launch {
            val next = runCatching { money.upcomingSubscriptions(withinDays = 30) }
                .getOrDefault(emptyList())
                .minByOrNull { it.dueDate }
            _demoMessage.value = if (next == null) {
                "Yaklaşan abonelik yok"
            } else {
                val days = (next.dueDate.toEpochDay() - java.time.LocalDate.now().toEpochDay()).toInt()
                notifications.post(
                    com.tanisman.tracker.notify.Notifications.SUBSCRIPTION_ID_BASE +
                        (next.journalId.hashCode() and 0xFFFF),
                    notifications.subscriptionDue(next.journalId, next.label, days),
                )
                "${next.label} · $days gün — bildirim gönderildi"
            }
        }
    }

    /**
     * Post the "liste bitiyor" reminder now, as it will look when it fires.
     *
     * The alternative is waiting three weeks to find out whether it arrives.
     * Real numbers, not invented ones: the configured lead and the day the
     * stored list actually ends on, so what appears is what will appear.
     */
    fun testPrayerTableNotification() {
        viewModelScope.launch {
            val lead = config.current().prayer.tableLeadDays.coerceAtLeast(1)
            val coverage = runCatching { plan.prayerTableCoverage() }.getOrNull()
            notifications.post(
                com.tanisman.tracker.notify.Notifications.PRAYER_TABLE_ID,
                notifications.prayerTableLow(lead, coverage?.lastCovered?.toString()),
            )
            _demoMessage.value = "Bildirim gönderildi · $lead gün kala böyle görünür"
        }
    }

    /**
     * What clearing through this date would remove, for the confirm dialog.
     *
     * Asked before anything is deleted, because "70 blok" and "7 blok" are
     * different decisions and a mistyped date is the difference between them.
     */
    fun previewPlanClear(through: LocalDate) {
        viewModelScope.launch {
            _state.update { it.copy(clearPreview = plan.planClearPreview(through)) }
        }
    }

    fun dismissPlanClear() {
        _state.update { it.copy(clearPreview = null) }
    }

    /** Carry out what [previewPlanClear] described. */
    fun clearPlanThrough(through: LocalDate) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, clearPreview = null) }
            val removed = runCatching { plan.clearPlanThrough(through) }.getOrDefault(0)
            // Coverage, alarms and widgets all described a plan that is now
            // gone; leaving them would keep reminding about deleted blocks.
            runCatching { work.enqueueNotificationRefreshNow() }
            runCatching { widgets.refreshAll(context) }
            _state.update {
                it.copy(busy = false, message = "$removed blok silindi · $through ve öncesi")
            }
        }
    }

    fun previewLedgerReset() {
        viewModelScope.launch {
            _state.update { it.copy(resetPreview = money.ledgerResetPreview()) }
        }
    }

    fun dismissLedgerReset() {
        _state.update { it.copy(resetPreview = null) }
    }

    /** Carry out what [previewLedgerReset] described (D-074). */
    fun resetLedger(openingBalanceMinor: Long) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, resetPreview = null) }
            val removed = runCatching { money.resetLedger(openingBalanceMinor) }.getOrDefault(0)
            runCatching { work.enqueueNotificationRefreshNow() }
            runCatching { widgets.refreshAll(context) }
            _state.update {
                it.copy(
                    busy = false,
                    message = "$removed kayıt silindi · açılış " +
                        com.tanisman.tracker.ui.common.Money.format(openingBalanceMinor),
                )
            }
        }
    }

    private val _demoMessage = MutableStateFlow<String?>(null)
    val demoMessage: StateFlow<String?> = _demoMessage.asStateFlow()

    fun removeDemo() {
        viewModelScope.launch {
            val n = runCatching { demo.remove() }.getOrDefault(0)
            _demoResult.value = emptyList()
            _demoMessage.value = "$n örnek satır kaldırıldı"
            runCatching { work.enqueueNotificationRefreshNow() }
        }
    }

    fun seedDemo() {
        viewModelScope.launch {
            _demoResult.value = runCatching { demo.seed() }.getOrDefault(emptyList())
            // The samples include charges inside the warning window, so the
            // alarms have to be rebuilt for them to mean anything.
            runCatching { work.enqueueNotificationRefreshNow() }
        }
    }

    /**
     * Take a pasted timetable and record every day in it.
     *
     * One event per day, which is more events than a single blob would be and
     * the right number: a corrected day is then one line pasted again, folded
     * over the one before it, rather than a whole month re-entered.
     */
    fun importPrayerTable(text: String) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val parsed = com.tanisman.tracker.data.repo.PrayerTableText.parse(text)
            parsed.rows.forEach { row ->
                plan.setPrayerTimes(
                    date = row.date,
                    fajr = row.fajr,
                    sunrise = row.sunrise,
                    dhuhr = row.dhuhr,
                    asr = row.asr,
                    maghrib = row.maghrib,
                    isha = row.isha,
                )
            }
            // The list is not just for the notifications: the day's own prayer
            // blocks are put back on the times it gives.
            val synced = parsed.rows.sumOf { plan.syncPrayerBlocks(it.date) }
            // Topping the list up ends the "liste bitiyor" reminder now rather
            // than at the next midnight, which is when it was raised.
            runCatching { prayerTableWatchdog.refresh() }
            val table = plan.prayerTable()
            val coverage = plan.prayerTableCoverage()
            _state.update {
                it.copy(
                    busy = false,
                    prayerTable = table,
                    prayerCoverage = coverage,
                    message = when {
                        parsed.rows.isEmpty() ->
                            "Hiçbir satır okunamadı — her satırda bir tarih ve altı vakit olmalı"
                        parsed.skipped > 0 ->
                            "${parsed.rows.size} gün kaydedildi · ${parsed.skipped} satır atlandı" +
                                if (synced > 0) " · $synced blok taşındı" else ""
                        else -> "${parsed.rows.size} gün kaydedildi" +
                            if (synced > 0) " · $synced blok taşındı" else ""
                    },
                )
            }
            // Every prayer block and every silent notification is built from
            // these, so they are rebuilt as soon as the table changes.
            runCatching { work.enqueueNotificationRefreshNow() }
            refreshDiagnostics()
        }
    }

    fun save(newConfig: AppConfig) {
        viewModelScope.launch {
            val errors = config.save(newConfig)
            _state.update {
                it.copy(
                    config = if (errors.isEmpty()) newConfig else it.config,
                    errors = errors,
                    message = if (errors.isEmpty()) "Kaydedildi" else null,
                )
            }
            // A changed prayer method or location moves every future prayer
            // block, and the alarms have to follow.
            if (errors.isEmpty()) work.enqueueNotificationRefreshNow()
        }
    }

    fun refreshDiagnostics() {
        viewModelScope.launch {
            val folded = log.foldAll()
            val prayer = plan.prayerTimes(LocalDate.now())
            val table = plan.prayerTable()
            val coverage = plan.prayerTableCoverage()
            _state.update {
                it.copy(
                    diagnostics = Diagnostics(
                        stateHash = projector.stateHash(),
                        logBytes = log.size(),
                        eventCount = folded.events.size,
                        duplicatesDropped = folded.duplicatesDropped,
                        malformedSkipped = folded.malformedSkipped,
                        skippedEvents = projector.skippedEvents(),
                        encrypted = true,
                        modelStatus = models.status(),
                        prayerToday = prayer?.let { p ->
                            listOf(p.fajr, p.sunrise, p.dhuhr, p.asr, p.maghrib, p.isha)
                                .joinToString(" · ") { m -> "%02d:%02d".format(m.toInt() / 60, m.toInt() % 60) }
                        },
                        prayerFallback = prayer?.highLatitudeFallback ?: false,
                    ),
                    prayerTable = table,
                    prayerCoverage = coverage,
                )
            }
        }
    }

    /**
     * Drop the projection and replay the log.
     *
     * The state hash before and after must match; if it does not, the log and
     * the projection had diverged and this is what surfaces it.
     */
    fun rebuild() {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val before = projector.stateHash()
            val report = projector.rebuild()
            _state.update {
                it.copy(
                    busy = false,
                    message = if (before == null || before == report.stateHash) {
                        "Yeniden kuruldu: ${report.applied} olay, ${report.durationMillis} ms"
                    } else {
                        "Uyarı: durum özeti değişti"
                    },
                )
            }
            refreshDiagnostics()
        }
    }

    /** The folder the log is copied into, so an uninstall is not a wipe. */
    fun vaultPickIntent() = vault.pickIntent()

    fun rememberVault(uri: Uri) {
        viewModelScope.launch {
            vault.remember(uri)
            val current = config.load()
            config.save(current.copy(vaultUri = uri.toString()))
            _state.update { it.copy(message = "Klasör kaydedildi") }
            refreshVault()
        }
    }

    fun mirrorVault() {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            vault.mirror(vaultUri()).fold(
                onSuccess = { n ->
                    _state.update { it.copy(busy = false, message = "$n günlük dosyası yazıldı") }
                },
                onFailure = { t ->
                    _state.update { it.copy(busy = false, message = t.message ?: "Yazılamadı") }
                },
            )
            refreshVault()
        }
    }

    /**
     * Pull the log back out of the folder and replay it.
     *
     * The projection is rebuilt afterwards rather than merged into: the log is
     * the truth, and rebuilding from it is the same path a schema change takes.
     */
    fun restoreFromVault() {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            vault.restore(vaultUri()).fold(
                onSuccess = { n ->
                    val report = projector.rebuild()
                    _state.update {
                        it.copy(
                            busy = false,
                            // Lines, not files: the folder's copy is merged into
                            // the local log rather than written over it, so what
                            // the user wants to know is how much came back.
                            message = if (n == 0) {
                                "Klasörde yeni olay yok · ${report.applied} olay"
                            } else {
                                "$n olay eklendi · toplam ${report.applied}"
                            },
                        )
                    }
                    refreshDiagnostics()
                },
                onFailure = { t ->
                    _state.update { it.copy(busy = false, message = t.message ?: "Geri alınamadı") }
                },
            )
            refreshVault()
        }
    }

    private suspend fun vaultUri(): Uri? =
        config.load().vaultUri?.let { runCatching { Uri.parse(it) }.getOrNull() }

    private fun refreshVault() {
        viewModelScope.launch {
            _state.update { it.copy(vault = vault.status(vaultUri())) }
        }
    }

    fun backupNow() {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val key = keyStore.passphrase()
            val password = CharArray(key.size) { (key[it].toInt() and 0xFF).toChar() }
            key.fill(0)
            backups.create(password).fold(
                onSuccess = { archive ->
                    _state.update {
                        it.copy(
                            busy = false,
                            message = "Yedek alındı (${archive.sizeBytes / 1024} KB)",
                            archives = backups.archives(),
                        )
                    }
                },
                onFailure = { t ->
                    _state.update { it.copy(busy = false, message = "Yedek alınamadı") }
                },
            )
        }
    }

    fun restore(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val key = keyStore.passphrase()
            val password = CharArray(key.size) { (key[it].toInt() and 0xFF).toChar() }
            key.fill(0)
            val stream = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            }
            if (stream == null) {
                _state.update { it.copy(busy = false, message = "Dosya açılamadı") }
                return@launch
            }
            stream.use {
                backups.restore(it, password).fold(
                    onSuccess = { report ->
                        _state.update { s ->
                            s.copy(
                                busy = false,
                                message = if (report.verified) {
                                    "Geri yüklendi ve doğrulandı (${report.logFilesRestored} dosya)"
                                } else {
                                    "Geri yüklendi ama durum özeti eşleşmedi"
                                },
                            )
                        }
                    },
                    onFailure = {
                        _state.update { s -> s.copy(busy = false, message = "Arşiv doğrulanamadı") }
                    },
                )
            }
            refreshDiagnostics()
        }
    }

    /**
     * Re-read every saved page and rewrite its summary.
     *
     * Needed when the extractor changes rather than the data — a fix to entity
     * decoding cannot reach a summary that is already stored.
     */
    fun reenrich() {
        work.enqueueReenrichment()
        _state.update { it.copy(message = "Yeniden zenginleştirme kuyruğa alındı") }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }
}
