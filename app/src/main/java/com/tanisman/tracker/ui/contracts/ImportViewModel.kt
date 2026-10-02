package com.tanisman.tracker.ui.contracts

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.contracts.*
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.contracts.BundledPlans
import com.tanisman.tracker.data.contracts.WhatsAppImport
import com.tanisman.tracker.data.repo.ItemRepository
import com.tanisman.tracker.data.repo.SOURCE_BACKLOG
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.notify.PlanCoverageWatchdog
import com.tanisman.tracker.widget.WidgetRefresher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Contract import (M8, flows C12/C13).
 *
 * A file that fails validation is rejected whole and every failing rule is
 * listed at once. Fixing one error, re-exporting from chat and finding the next
 * one is four round trips for a file that could have reported all four faults
 * the first time.
 */
@HiltViewModel
class ImportViewModel @Inject constructor(
    private val plan: PlanRepository,
    private val items: ItemRepository,
    private val db: TrackerDatabase,
    private val watchdog: PlanCoverageWatchdog,
    private val widgets: WidgetRefresher,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    /** What the file would change, shown before anything is committed (M8.3). */
    data class QuarterDiff(
        val contract: QuarterContract,
        val replacesQuarter: String?,
        val subjectCount: Int,
        val milestoneCount: Int,
        val estimatedHours: Double,
        val budgetHours: Double,
        val completedMilestonesAtRisk: Int,
    )

    data class WeekDiff(
        val contract: WeekContract,
        val blockCount: Int,
        val existingBlocks: Int,
        val quarterMatches: Boolean,
        val unknownRefs: List<String>,
    )

    /** C7 — what a WhatsApp export would bring in. */
    data class BacklogPreview(
        val candidates: List<WhatsAppImport.Candidate>,
        val totalMessages: Int,
        val skippedSystem: Int,
        /** Candidates with no reason anywhere in the export. */
        val needingReason: Int,
        val alreadyPresent: Int,
    )

    data class State(
        val kind: Kind = Kind.QUARTER,
        val errors: List<ContractError> = emptyList(),
        val quarterDiff: QuarterDiff? = null,
        val weekDiff: WeekDiff? = null,
        val backlog: BacklogPreview? = null,
        val committed: String? = null,
        val busy: Boolean = false,
    )

    enum class Kind { QUARTER, WEEK, BACKLOG }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun setKind(kind: Kind) {
        _state.value = State(kind = kind)
    }

    /**
     * Load one of the week contracts that ship in the APK.
     *
     * Goes through [parse] like anything else, so it gets the same validation
     * and the same preview. Nothing about being bundled skips a check.
     */
    fun loadBundled(entry: BundledPlans.Entry) {
        viewModelScope.launch {
            _state.update { it.copy(kind = Kind.WEEK, busy = true, errors = emptyList(), committed = null) }
            val text = withContext(Dispatchers.IO) { BundledPlans.read(context, entry) }
            if (text == null) {
                _state.update {
                    it.copy(busy = false, errors = listOf(ContractError("asset", "pakette bulunamadı")))
                }
                return@launch
            }
            parse(text)
        }
    }

    /**
     * Load every bundled week in one run.
     *
     * Nineteen weeks is nineteen trips through preview-and-confirm, which is
     * enough friction that a semester written in advance sits in the APK
     * unloaded. The validation is not skipped: every week is parsed *before*
     * any of them is written, and one failing week stops the whole run — a
     * semester with a hole in the ninth week is worse than one never loaded.
     */
    fun loadAllBundled() {
        viewModelScope.launch {
            _state.update {
                it.copy(
                    kind = Kind.WEEK,
                    busy = true,
                    errors = emptyList(),
                    committed = null,
                    weekDiff = null,
                )
            }
            val contracts = mutableListOf<WeekContract>()
            val errors = mutableListOf<ContractError>()
            withContext(Dispatchers.IO) {
                for (entry in BundledPlans.all(context)) {
                    val text = BundledPlans.read(context, entry)
                    if (text == null) {
                        errors += ContractError(entry.week, "pakette bulunamadı")
                        continue
                    }
                    when (val result = WeekParser.parse(text)) {
                        is ParseResult.Invalid -> errors += result.errors.map { error ->
                            ContractError("${entry.week} · ${error.field}", error.message)
                        }
                        is ParseResult.Ok -> contracts += result.value
                    }
                }
            }
            if (errors.isNotEmpty()) {
                plan.rejectContract("week", errors)
                _state.update { it.copy(busy = false, errors = errors) }
                return@launch
            }

            var blocks = 0
            var failure: String? = null
            for (contract in contracts) {
                plan.loadWeek(contract).fold(
                    onSuccess = { blocks += it },
                    onFailure = { failure = "${contract.week}: ${it.message}" },
                )
                if (failure != null) break
            }
            // Once for the run, not once per week: nineteen widget refreshes
            // and nineteen coverage sweeps would all compute the same answer.
            runCatching { watchdog.refresh() }
            runCatching { widgets.refreshAll(context) }
            _state.update {
                it.copy(
                    busy = false,
                    committed = failure
                        ?: "${contracts.size} hafta · $blocks blok yüklendi (namaz dahil)",
                )
            }
        }
    }

    fun loadFrom(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, errors = emptyList(), committed = null) }
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    }
                }.getOrNull()
            }
            if (text == null) {
                _state.update {
                    it.copy(busy = false, errors = listOf(ContractError("file", "okunamadı")))
                }
                return@launch
            }
            parse(text)
        }
    }

    fun parse(text: String) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            when (_state.value.kind) {
                Kind.QUARTER -> when (val result = QuarterParser.parse(text)) {
                    is ParseResult.Invalid -> {
                        // Every rule the file broke, written down before the
                        // screen shows them (C12).
                        plan.rejectContract("quarter", result.errors)
                        _state.update {
                            it.copy(busy = false, errors = result.errors, quarterDiff = null)
                        }
                    }
                    is ParseResult.Ok -> _state.update {
                        it.copy(busy = false, errors = emptyList(), quarterDiff = diffQuarter(result.value))
                    }
                }
                Kind.WEEK -> when (val result = WeekParser.parse(text)) {
                    is ParseResult.Invalid -> {
                        plan.rejectContract("week", result.errors)
                        _state.update {
                            it.copy(busy = false, errors = result.errors, weekDiff = null)
                        }
                    }
                    is ParseResult.Ok -> _state.update {
                        it.copy(busy = false, errors = emptyList(), weekDiff = diffWeek(result.value))
                    }
                }
                Kind.BACKLOG -> {
                    val parsed = WhatsAppImport.parse(text)
                    val existingUrls = db.items().all().first().mapNotNull { item -> item.url }.toSet()
                    _state.update {
                        it.copy(
                            busy = false,
                            errors = if (parsed.candidates.isEmpty()) {
                                listOf(ContractError("export", "tanınan mesaj yok"))
                            } else {
                                emptyList()
                            },
                            backlog = BacklogPreview(
                                candidates = parsed.candidates,
                                totalMessages = parsed.totalMessages,
                                skippedSystem = parsed.skippedSystem,
                                needingReason = parsed.candidates.count { c -> c.needsReason },
                                // Re-importing the same export must not double
                                // every link already in the archive.
                                alreadyPresent = parsed.candidates.count { c ->
                                    c.url != null && c.url in existingUrls
                                },
                            ),
                        )
                    }
                }
            }
        }
    }

    /**
     * C7 — import the backlog.
     *
     * A candidate with no reason anywhere in the export is skipped by default:
     * the whole point of the capture rule is that a link without one is noise,
     * and importing three hundred of them would bury the ones that are not.
     */
    fun commitBacklog(includeWithoutReason: Boolean, fallbackReason: String) {
        val backlog = _state.value.backlog ?: return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            // Decide the whole run before writing any of it, so the import event
            // can be logged first and read as a header for the items that
            // follow rather than a footnote after them.
            //
            // Deduplicate against the archive *and* within this export: the
            // same link is often forwarded twice in one chat.
            val seen = db.items().all().first().mapNotNull { it.url }.toMutableSet()
            var skippedDuplicate = 0
            var skippedNoReason = 0
            val plan = mutableListOf<Pair<WhatsAppImport.Candidate, String>>()

            for (candidate in backlog.candidates) {
                if (candidate.url != null && !seen.add(candidate.url)) {
                    skippedDuplicate++
                    continue
                }
                val why = when {
                    candidate.text.isNotBlank() -> candidate.text
                    includeWithoutReason && fallbackReason.isNotBlank() -> fallbackReason
                    else -> {
                        skippedNoReason++
                        continue
                    }
                }
                plan += candidate to why
            }

            items.recordBacklogImport(
                source = "whatsapp",
                messages = backlog.totalMessages,
                candidates = backlog.candidates.size,
                imported = plan.size,
                skippedDuplicate = skippedDuplicate,
                skippedNoReason = skippedNoReason,
            )

            var imported = 0
            for ((candidate, why) in plan) {
                items.capture(
                    kind = if (candidate.url != null) "link" else "note",
                    url = candidate.url,
                    why = why,
                    source = SOURCE_BACKLOG,
                ).onSuccess { imported++ }
            }

            _state.update {
                it.copy(
                    busy = false,
                    backlog = null,
                    committed = "$imported kalem alındı · $skippedDuplicate tekrar · " +
                        "$skippedNoReason sebepsiz",
                )
            }
        }
    }

    private suspend fun diffQuarter(contract: QuarterContract): QuarterDiff {
        val existing = db.quarters().currentOnce()
        val existingMilestones = existing?.let { db.quarters().milestonesOnce(it.id) }.orEmpty()
        val incomingIds = contract.subjects.flatMap { s -> s.milestones.map { it.id } }.toSet()
        return QuarterDiff(
            contract = contract,
            replacesQuarter = existing?.id?.takeIf { it == contract.quarter },
            subjectCount = contract.subjects.size,
            milestoneCount = contract.subjects.sumOf { it.milestones.size },
            estimatedHours = contract.totalEstimatedHours,
            budgetHours = contract.budget.studyHoursTotal,
            // A reload that drops a milestone the user already completed would
            // erase that progress, so it is counted and shown first.
            completedMilestonesAtRisk = existingMilestones
                .count { it.doneAt != null && it.id !in incomingIds },
        )
    }

    private suspend fun diffWeek(contract: WeekContract): WeekDiff {
        val existing = db.blocks().forWeekOnce(contract.week)
        val quarter = db.quarters().currentOnce()
        val milestones = quarter?.let { db.quarters().milestonesOnce(it.id).map { m -> m.id } }.orEmpty()
        val items = db.items().pendingTriageBatch(300).map { it.id }
        val known = (milestones + items).toSet()
        return WeekDiff(
            contract = contract,
            blockCount = contract.blocks.size,
            existingBlocks = existing.size,
            quarterMatches = quarter == null || quarter.id == contract.quarterRef,
            // A block whose ref matches nothing produces no progress (§2.3), so
            // it is worth seeing before the week is committed.
            unknownRefs = contract.blocks.mapNotNull { it.ref }.filter { it !in known }.distinct(),
        )
    }

    fun commit() {
        val snapshot = _state.value
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            when {
                snapshot.quarterDiff != null -> {
                    plan.loadQuarter(snapshot.quarterDiff.contract)
                    runCatching { widgets.refreshAll(context) }
                    _state.update {
                        it.copy(
                            busy = false,
                            committed = "${snapshot.quarterDiff.contract.quarter} yüklendi",
                            quarterDiff = null,
                        )
                    }
                }
                snapshot.weekDiff != null -> {
                    val result = plan.loadWeek(snapshot.weekDiff.contract)
                    // CMD-001: "a valid week.yaml is loaded → pending alarms are
                    // cancelled at once". Recomputing coverage here is what makes
                    // "at once" true; waiting for the next periodic refresh would
                    // notify the user about a plan they had just supplied.
                    runCatching { watchdog.refresh() }
                    runCatching { widgets.refreshAll(context) }
                    _state.update {
                        it.copy(
                            busy = false,
                            committed = result.fold(
                                onSuccess = { count -> "$count blok yüklendi (namaz dahil)" },
                                onFailure = { t -> t.message },
                            ),
                            weekDiff = null,
                        )
                    }
                }
                else -> _state.update { it.copy(busy = false) }
            }
        }
    }
}
