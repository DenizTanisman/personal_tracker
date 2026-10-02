package com.tanisman.tracker.ui.money

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.core.*
import com.tanisman.tracker.data.db.entity.*
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.CARD_ACCOUNT_ID as CARD_ACCOUNT
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.data.repo.SplitPart
import com.tanisman.tracker.data.repo.cashDeltaOf
import com.tanisman.tracker.data.repo.partsOf
import com.tanisman.tracker.data.repo.splitLines
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * The money screens (M15, M16).
 *
 * Every figure comes from one `MoneyState`, recomputed from one snapshot. Two
 * numbers on the same screen that were read at different moments will disagree
 * eventually, and a ledger that disagrees with itself is worse than no ledger.
 */
@HiltViewModel
class MoneyViewModel @Inject constructor(
    private val money: MoneyRepository,
    private val config: ConfigRepository,
) : ViewModel() {

    data class LedgerRow(
        val journal: JournalEntity,
        val entries: List<EntryEntity>,
        val net: Long,
        val overdue: Boolean,
        val canSnooze: Boolean,
        /** D-089 — what it was part of. */
        val tags: List<String> = emptyList(),
        /** D-090 — a bank statement has seen it. */
        val reconciled: Boolean = false,
    ) {
        val isIncome: Boolean get() = net > 0

        /** A split entry's parts (D-086); one part for an ordinary one. */
        val parts: List<SplitPart> get() = partsOf(entries)
        val isSplit: Boolean get() = parts.size > 1

        /** Every category it was filed under, in the order its lines were written. */
        val category: String
            get() = entries.map { it.category }.distinct().joinToString(" + ").ifEmpty { journal.kind }
    }

    data class DayGroup(val date: LocalDate, val rows: List<LedgerRow>)

    data class LowBalance(val date: LocalDate, val lowest: Long, val lowestDate: LocalDate)

    data class State(
        val today: LocalDate = LocalDate.now(),
        val centre: LocalDate = LocalDate.now(),
        val moneyState: MoneyState? = null,
        val days: List<DayGroup> = emptyList(),
        val buckets: List<ReserveBucketEntity> = emptyList(),
        val funds: List<SinkingFundEntity> = emptyList(),
        val debts: List<InternalDebtEntity> = emptyList(),
        val debtCeiling: DebtCeiling? = null,
        val categories: List<MoneyCategoryEntity> = emptyList(),
        /** Whether a card is set up, which is what shows the payment choice. */
        val cardEnabled: Boolean = false,
        val cardOutstanding: Long = 0,
        /** D-089 — open projects' tags first, then every tag in use. */
        val tagChoices: List<String> = emptyList(),
        /** D-087 — the forecast dips below the threshold within a month. */
        val lowBalance: LowBalance? = null,
        val loading: Boolean = true,
    ) {
        val openDebt: Long get() = debts.filter { it.repaidAt == null }.sumOf { it.amount }

        // `both` appears in each list: a gift is income when it arrives and an
        // expense when it is given, and making the user file one of those under
        // "Diğer" is how a category list stops being used.
        val expenseCategories: List<String>
            get() = categories.filter { it.direction != "in" }.map { it.name }
        val incomeCategories: List<String>
            get() = categories.filter { it.direction != "out" }.map { it.name }
    }

    private val centre = MutableStateFlow(LocalDate.now())
    private val refresh = MutableStateFlow(0)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(centre, refresh) { c, _ -> c }.collectLatest { load(it) }
        }
        viewModelScope.launch {
            money.buckets().collect { reload() }
        }
        viewModelScope.launch {
            // A payment can be made from the day screen's renewal decision, or
            // by a rule materialising in the background. The figures at the top
            // of this screen are the whole point of it, and they cannot be a
            // snapshot of whenever the tab was last opened.
            money.ledgerChanges().collect { reload() }
        }
        viewModelScope.launch {
            // Seeded once, then kept live so a category created inside the
            // sheet is selectable in the same sheet.
            money.seedCategories()
            money.categories().collect { rows ->
                _state.update { it.copy(categories = rows) }
            }
        }
    }

    private suspend fun load(centreDate: LocalDate) {
        val today = LocalDate.now()
        // Idempotent after the first run: each rule remembers how far it has
        // been materialised.
        money.materialiseRecurring(today)
        // The envelopes shrink as their bills arrive, so what they hold has to
        // be recomputed before the committed pile is read — not once a month
        // (D-073).
        runCatching { money.syncEnvelopes(today) }
        runCatching { money.syncCard(today) }
        val card = runCatching { money.cardState(today) }.getOrNull()
        val from = centreDate.minusDays(WINDOW)
        val to = centreDate.plusDays(WINDOW)

        val state = money.state(today)
        val journals = money.journalsBetween(from, to).first()
        val accountKinds = money.accounts().first().associate { it.id to it.kind }
        val tags = money.tagsBetween(from, to)
        val reconciled = money.reconciledIds()
        val rows = journals.map { journal ->
            val entries = money.entriesOf(journal.id)
            LedgerRow(
                journal = journal,
                entries = entries,
                // The cash side, not the sum: a balanced journal sums to zero,
                // so summing would show every row as 0,00.
                net = cashDeltaOf(entries, accountKinds),
                // Overdue is derived here, at read time, never stored (§5.4).
                overdue = LocalDate.parse(journal.date) < today &&
                    journal.status in setOf("scheduled", "due"),
                canSnooze = journal.snoozeCount < 3 && journal.status in setOf("scheduled", "due"),
                tags = tags[journal.id].orEmpty(),
                reconciled = journal.id in reconciled,
            )
        }

        val days = rows.groupBy { LocalDate.parse(it.journal.date) }
            .toSortedMap()
            .map { (date, dayRows) -> DayGroup(date, dayRows.sortedBy { it.journal.id }) }
        val buckets = money.buckets().first()
        val funds = money.funds().first()
        val debts = money.debts().first()
        val debtCeiling = money.debtCeiling()
        val tagChoices = (money.projects().first().filter { it.closedAt == null }.map { it.tag } + money.knownTags()).distinct()
        val lowBalance = runCatching { money.forecast(30, null, today) }.getOrNull()?.let { f ->
            f.firstBelowFloor?.let { LowBalance(LocalDate.parse(it), f.lowestBalance, LocalDate.parse(f.lowestDate)) }
        }
        // Everything but the categories, which have their own collector and
        // arrive once. Building a fresh State here dropped them: whichever of
        // the two finished last won, and once a few months of history made
        // this load the slower one, the category wheel came up empty on every
        // open and the entry sheet could not be saved.
        _state.update { current ->
            State(
                today = today,
                centre = centreDate,
                moneyState = state,
                days = days,
                categories = current.categories,
                cardEnabled = config.current().cardEnabled,
                cardOutstanding = card?.outstanding ?: 0L,
                buckets = buckets,
                funds = funds,
                debts = debts,
                debtCeiling = debtCeiling,
                lowBalance = lowBalance,
                tagChoices = tagChoices,
                loading = false,
            )
        }
    }

    private fun reload() {
        refresh.value = refresh.value + 1
    }

    fun goTo(date: LocalDate) {
        centre.value = date
    }

    fun shift(days: Long) {
        centre.value = centre.value.plusDays(days)
    }

    // ------------------------------------------------------- live spend check

    private val _spendCheck = MutableStateFlow<SpendCheck?>(null)
    val spendCheck: StateFlow<SpendCheck?> = _spendCheck.asStateFlow()

    /** The two or three bills that explain the answer. */
    private val _blockers = MutableStateFlow<List<MoneyRepository.Commitment>>(emptyList())
    val blockers: StateFlow<List<MoneyRepository.Commitment>> = _blockers.asStateFlow()

    /**
     * P6 — recomputed as the user types.
     *
     * [due] is set for a payment scheduled ahead. What it takes from headroom
     * today is not its amount but what D6 will count for it: all of it inside
     * the horizon, its first monthly share beyond (D6a), nothing when it is
     * less than a month away. Checked as if paid today, a debt three months
     * out was refused for money it does not need yet.
     */
    fun checkAmount(minor: Long?, due: LocalDate? = null) {
        if (minor == null || minor <= 0) {
            _spendCheck.value = null
            return
        }
        viewModelScope.launch {
            val now = if (due == null) minor else money.committedToday(minor, due)
            _spendCheck.value = money.checkSpend(now)
            _blockers.value = money.commitmentsInHorizon()
        }
    }

    // ------------------------------------------------------------ operations

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun clearMessage() {
        _message.value = null
    }

    fun postTransaction(
        amountMinor: Long,
        category: String,
        income: Boolean,
        date: LocalDate,
        note: String?,
        scheduled: Boolean,
        flexible: Boolean,
        /**
         * P4 — repeat monthly on the same day.
         *
         * The occurrence being entered is posted now; the rule only governs
         * the ones after it, and those arrive as scheduled rather than posted
         * so they cannot move `cash` before anyone confirms them.
         */
        recurring: Boolean = false,
        /**
         * How many months the rule runs for, or null for "until cancelled".
         *
         * A scholarship that runs for eight months and an app that only models
         * "for ever" leaves the forecast counting money that stopped arriving,
         * and relies on the user remembering to switch it off — which is the
         * one thing nobody remembers.
         */
        repeatMonths: Int? = null,
        /**
         * Paid with the card rather than out of cash (D-075).
         *
         * The expense is recorded either way — it happened, and the month's
         * report has to know. What changes is which side funded it: cash now,
         * or the card, which settles on its own date.
         */
        onCard: Boolean = false,
        /**
         * D-086 — the same payment filed under more than one category. Empty,
         * or a single part, is an ordinary entry of [amountMinor] under
         * [category]; otherwise the parts are the entry and add up to it.
         */
        parts: List<SplitPart> = emptyList(),
        /** D-089 — what it was part of: a trip, a project. */
        tags: List<String> = emptyList(),
    ) {
        viewModelScope.launch {
            val split = parts.size > 1
            val filed = if (split) parts else listOf(SplitPart(category, amountMinor))
            money.ensureAccount(CASH_ACCOUNT, "Nakit", "asset")
            filed.forEach { money.noteCategory(it.category, income) }
            money.ensureAccount(if (income) REVENUE_ACCOUNT else EXPENSE_ACCOUNT, category, if (income) "revenue" else "expense")

            val fundingAccount = if (!income && onCard) CARD_ACCOUNT else CASH_ACCOUNT
            if (fundingAccount == CARD_ACCOUNT) {
                money.ensureAccount(CARD_ACCOUNT, "Kredi kartı", "liability")
            }
            val result = money.writeJournal(
                kind = if (income) "deposit" else "withdrawal",
                date = date,
                status = if (scheduled) "scheduled" else "posted",
                lines = splitLines(
                    fundingAccount,
                    if (income) REVENUE_ACCOUNT else EXPENSE_ACCOUNT,
                    filed,
                    income,
                    note,
                ),
                note = note,
                flexible = flexible,
            )
            result.onSuccess { id -> if (tags.isNotEmpty()) money.setTags(id, tags) }
            result.fold(
                onSuccess = {
                    // A rule has one category, so a split entry does not
                    // repeat; the sheet does not offer both at once.
                    if (recurring && !split) {
                        money.setRule(
                            id = com.tanisman.tracker.data.log.Ulid.generate(),
                            direction = if (income) "in" else "out",
                            category = category,
                            amount = amountMinor,
                            rrule = "FREQ=MONTHLY;BYMONTHDAY=${date.dayOfMonth}",
                            // The rule starts next month: this month is the
                            // journal just written, and materialising it again
                            // would double it.
                            nextOccurrence = date.plusMonths(1),
                            flexible = flexible,
                            // The occurrence being written now is the first, so
                            // a span of N months has N-1 left to produce.
                            activeUntil = repeatMonths?.let { date.plusMonths(it.toLong() - 1) },
                        )
                        val created = money.materialiseRecurring()
                        _message.value = if (repeatMonths == null) {
                            "Kaydedildi · her ay tekrar edecek"
                        } else {
                            "Kaydedildi · $repeatMonths ay boyunca ($created planlandı)"
                        }
                    } else {
                        _message.value = if (split) "Kaydedildi · ${filed.size} parça" else "Kaydedildi"
                    }
                },
                onFailure = { _message.value = it.message },
            )
            reload()
        }
    }

    /**
     * Stop a subscription: this charge is skipped and no more are produced.
     *
     * The pending warnings for it go quiet on their own — they are rebuilt from
     * the charges that are still scheduled, and this one no longer is.
     */
    fun cancelSubscription(journalId: String) {
        viewModelScope.launch {
            val ruleId = money.cancelSubscription(journalId)
            _message.value = if (ruleId == null) "Atlandı" else "Abonelik durduruldu"
            reload()
        }
    }

    fun createCategory(name: String) {
        viewModelScope.launch { money.setCategory(name, "both") }
    }

    /** D-089 — the whole set of tags on one row. */
    fun setTags(journalId: String, tags: List<String>) {
        viewModelScope.launch {
            money.setTags(journalId, tags)
            _message.value = if (tags.isEmpty()) "Etiketler kaldırıldı" else "Etiketlendi"
            reload()
        }
    }

    /** D-083 — a payment not yet made, with a new amount, date or note. */
    fun editScheduled(journalId: String, amount: Long, date: LocalDate, note: String?) {
        viewModelScope.launch {
            _message.value = money.editScheduled(journalId, amount, date, note)
                .fold({ "Güncellendi" }, { it.message })
            reload()
        }
    }

    /** D-085 — paid, but not at the amount expected. */
    fun confirmWithAmount(journalId: String, actual: Long, remainderOn: LocalDate?) {
        viewModelScope.launch {
            _message.value = money.confirmWithAmount(journalId, actual, remainderOn).fold(
                { if (remainderOn != null) "Onaylandı · kalan ${remainderOn} tarihine planlandı" else "Onaylandı" },
                { it.message },
            )
            reload()
        }
    }

    /** D-085 — part of a paid row back. */
    fun refund(journalId: String, amount: Long, on: LocalDate) {
        viewModelScope.launch {
            _message.value = money.refund(journalId, amount, on).fold({ "İade kaydedildi" }, { it.message })
            reload()
        }
    }

    private val _refundable = MutableStateFlow<Long?>(null)
    /** How much the row a refund sheet is open for can still take back. */
    val refundable: StateFlow<Long?> = _refundable.asStateFlow()

    fun loadRefundable(journalId: String) {
        _refundable.value = null
        viewModelScope.launch { _refundable.value = money.refundable(journalId) }
    }

    /** A plan that is not going to happen at all. Paid rows are reversed instead. */
    fun deleteScheduled(journalId: String) {
        viewModelScope.launch {
            _message.value = money.deleteJournal(journalId) ?: "Silindi"
            reload()
        }
    }

    fun confirm(journalId: String) {
        viewModelScope.launch {
            money.confirm(journalId).onFailure { _message.value = it.message }
            reload()
        }
    }

    fun snooze(journalId: String) {
        viewModelScope.launch {
            money.snooze(journalId).fold(
                onSuccess = { _message.value = "Yeni vade ${it}" },
                onFailure = { _message.value = "Erteleme hakkı bitti" },
            )
            reload()
        }
    }

    fun skip(journalId: String) {
        viewModelScope.launch {
            money.skip(journalId)
            reload()
        }
    }

    fun reverse(journalId: String) {
        viewModelScope.launch {
            money.reverse(journalId).onFailure { _message.value = it.message }
            reload()
        }
    }

    // ------------------------------------------------------- deficit handling

    /**
     * The transaction that could not be afforded, together with what can be
     * done about it. The transaction details travel with the options because a
     * raid posts the same transaction the user was typing - re-deriving the
     * category here would file every raided expense under one label.
     */
    data class DeficitOptions(
        val amount: Long,
        val category: String,
        val date: LocalDate,
        val note: String?,
        /** A split entry's parts (D-086), so the raid posts what was typed. */
        val parts: List<SplitPart> = emptyList(),
        val tags: List<String> = emptyList(),
        val deficit: Long,
        val raid: RaidPlan,
        val sacrifice: List<SacrificeCandidate>,
        val survival: SurvivalCheck,
    )

    private val _deficit = MutableStateFlow<DeficitOptions?>(null)
    val deficit: StateFlow<DeficitOptions?> = _deficit.asStateFlow()

    /** P7/P8 — what the user can do about a shortfall, computed but not applied. */
    fun exploreDeficit(
        amountMinor: Long,
        category: String,
        date: LocalDate,
        note: String?,
        parts: List<SplitPart> = emptyList(),
        tags: List<String> = emptyList(),
    ) {
        viewModelScope.launch {
            val check = money.checkSpend(amountMinor)
            if (check.accepted) {
                _deficit.value = null
                return@launch
            }
            val plan = money.planRaid(check.deficit)
            val state = money.state()
            _deficit.value = DeficitOptions(
                amount = amountMinor,
                category = category,
                date = date,
                note = note,
                parts = parts,
                tags = tags,
                deficit = check.deficit,
                raid = plan,
                sacrifice = money.sacrificeProposal(check.deficit),
                // Offered, never performed (§4.4).
                survival = money.survivalCheck(state),
            )
        }
    }

    fun dismissDeficit() {
        _deficit.value = null
    }

    /** P8 — write a confirmed raid and the transaction it covers. */
    fun performRaid(reason: String?) {
        val options = _deficit.value ?: return
        val amountMinor = options.amount
        val category = options.category
        val date = options.date
        val note = options.note
        viewModelScope.launch {
            val filed = options.parts.takeIf { it.size > 1 } ?: listOf(SplitPart(category, amountMinor))
            money.ensureAccount(CASH_ACCOUNT, "Nakit", "asset")
            // A raid always covers an outflow, so the category is an expense one.
            filed.forEach { money.noteCategory(it.category, income = false) }
            money.ensureAccount(EXPENSE_ACCOUNT, category, "expense")

            // A deficit the reserves cannot cover is borrowing from outside the
            // system, and it is posted with its own status so it never blends
            // in with an ordinary outflow.
            val status = if (options.raid.uncovered > 0) "uncovered" else "posted"
            val journal = money.writeJournal(
                kind = "withdrawal",
                date = date,
                status = status,
                lines = splitLines(CASH_ACCOUNT, EXPENSE_ACCOUNT, filed, income = false, note = note),
                note = note,
            )
            journal.fold(
                onSuccess = { journalId ->
                    if (options.tags.isNotEmpty()) money.setTags(journalId, options.tags)
                    money.performRaid(options.raid, journalId, reason, date)
                        .onFailure { _message.value = it.message }
                    _message.value = if (options.raid.uncovered > 0) {
                        "Karşılanamayan tutar var — sistem dışı borç"
                    } else {
                        "Rezervden alındı"
                    }
                },
                onFailure = { _message.value = it.message },
            )
            _deficit.value = null
            reload()
        }
    }

    private companion object {
        const val WINDOW = 45L
        const val CASH_ACCOUNT = "cash"
        const val EXPENSE_ACCOUNT = "expense"
        const val REVENUE_ACCOUNT = "revenue"
    }
}
