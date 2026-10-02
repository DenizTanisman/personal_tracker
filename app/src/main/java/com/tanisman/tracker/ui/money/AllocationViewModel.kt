package com.tanisman.tracker.ui.money

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.core.DebtCeiling
import com.tanisman.tracker.data.db.entity.InternalDebtEntity
import com.tanisman.tracker.data.db.entity.SinkingFundEntity
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.data.repo.ReserveRuleConfig
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * Where the money is, and where the next lot of it goes.
 *
 * Two questions that were answered on two different screens and belong on one:
 * "how much is in each pile" and "how is income divided between the piles". The
 * second is a rule about the first, and reading one without the other means
 * checking a percentage against a balance you cannot see.
 */
@HiltViewModel
class AllocationViewModel @Inject constructor(
    private val money: MoneyRepository,
    private val config: ConfigRepository,
) : ViewModel() {

    /**
     * One pile of money.
     *
     * The parts always add up to cash, because that is what makes the screen
     * trustworthy: D7 says headroom is cash minus reserves minus commitments,
     * so listing headroom, the commitments and every reserve accounts for every
     * kuruş exactly once.
     */
    data class Part(
        val id: String,
        val name: String,
        val amount: Long,
        val note: String?,
        /** Money can be put in or taken out by hand. False for the derived piles. */
        val adjustable: Boolean,
        /** What it takes from an income, when it takes a share. */
        val pct: Int?,
        val kind: Kind,
    ) {
        enum class Kind { FREE, COMMITTED, GUARANTEE, INVESTMENT, SINKING }
    }

    data class FundRow(val fund: SinkingFundEntity, val lockedInHorizon: Boolean)

    /** A line of the income split: a name, a share, and what it is worth. */
    data class Share(val id: String, val name: String, val pct: Int, val editable: Boolean)

    data class State(
        val cash: Long = 0,
        val parts: List<Part> = emptyList(),
        val funds: List<FundRow> = emptyList(),
        /** This month's allowances for bills whose amounts are not known yet. */
        val envelopes: List<MoneyRepository.EnvelopeState> = emptyList(),
        val debts: List<InternalDebtEntity> = emptyList(),
        val debt: Long = 0,
        val ceiling: DebtCeiling? = null,
        val shares: List<Share> = emptyList(),
        /** What the committed pile is made of, in date order. */
        val commitments: List<MoneyRepository.CommitmentLine> = emptyList(),
        /** Whatever the rules do not claim. Never editable: it is the remainder. */
        val freeShare: Int = 100,
        val baselineIncome: Long = 0,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val refresh = MutableStateFlow(0)

    init {
        viewModelScope.launch { ensureConfiguredBuckets() }
        viewModelScope.launch {
            combine(
                money.buckets(),
                money.funds(),
                money.debts(),
                money.ledgerChanges(),
                refresh,
            ) { buckets, funds, debts, _, _ -> Triple(buckets, funds, debts) }
                .collectLatest { (buckets, funds, debts) ->
                    refresh(buckets, funds, debts)
                }
        }
    }

    /** The buckets named in `config.json` exist as soon as the screen opens. */
    private suspend fun ensureConfiguredBuckets() {
        val cfg = config.load()
        val existing = money.buckets().first().associateBy { it.id }
        cfg.reserveRules.forEach { rule ->
            if (existing[rule.id] == null) {
                money.setBucket(rule.id, rule.name, rule.kind, rule.pct)
            }
        }
        // Sinking funds always need a container to hang from.
        if (existing["snk"] == null && cfg.reserveRules.none { it.kind == "sinking" }) {
            money.setBucket("snk", "Birikimler", "sinking", null)
        }
    }

    private suspend fun refresh(
        buckets: List<com.tanisman.tracker.data.db.entity.ReserveBucketEntity>,
        funds: List<SinkingFundEntity>,
        debts: List<InternalDebtEntity>,
    ) {
        val snapshot = money.state()
        val cfg = config.load()
        val month = java.time.LocalDate.now().let { "%04d-%02d".format(it.year, it.monthValue) }
        val envelopes = runCatching {
            money.envelopes().first().map { money.envelopeState(it, month) }
        }.getOrDefault(emptyList())
        val rules = cfg.reserveRules.associateBy { it.id }
        val open = debts.filter { it.repaidAt == null }

        val parts = buildList {
            add(
                Part(
                    id = FREE_ID,
                    name = "Ana para",
                    amount = snapshot.headroom,
                    note = "bugün harcanabilir olan",
                    adjustable = false,
                    pct = null,
                    kind = Part.Kind.FREE,
                ),
            )
            add(
                Part(
                    id = COMMITTED_ID,
                    name = "Ödenmezler",
                    amount = snapshot.commitments,
                    note = "bu ufukta ödenecek olanlar",
                    adjustable = false,
                    pct = null,
                    kind = Part.Kind.COMMITTED,
                ),
            )
            buckets.forEach { bucket ->
                val owed = open.filter { it.bucketId == bucket.id }.sumOf { it.amount }
                val heldHere = if (bucket.kind == "sinking") {
                    // A sinking bucket is a container; the money lives in its
                    // funds, and showing zero next to four open targets reads
                    // as an error rather than as a rule.
                    funds.filter { it.bucketId == bucket.id && it.status == "open" }
                        .sumOf { it.accrued }
                } else {
                    bucket.held
                }
                // An emptied part with no share and nothing saving into it has
                // been taken away. Keeping the row would make "Kaldır" look
                // like it had not worked.
                if (heldHere == 0L && bucket.pct == null && rules[bucket.id] == null &&
                    funds.none { it.bucketId == bucket.id && it.status == "open" }
                ) {
                    return@forEach
                }
                add(
                    Part(
                        id = bucket.id,
                        name = bucket.name,
                        amount = heldHere,
                        note = buildString {
                            bucket.pct?.let { append("gelirin %$it kadarı") }
                            if (bucket.kind == "sinking") {
                                if (isNotEmpty()) append(" · ")
                                append("birikim hedeflerinde")
                            }
                            if (owed > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("−${owed / 100} ₺ borç nedeniyle")
                            }
                        }.ifEmpty { null },
                        // A sinking bucket holds nothing of its own, so there
                        // is nothing to put in or take out by hand.
                        adjustable = bucket.kind != "sinking",
                        pct = bucket.pct,
                        kind = when (bucket.kind) {
                            "guarantee" -> Part.Kind.GUARANTEE
                            "investment" -> Part.Kind.INVESTMENT
                            else -> Part.Kind.SINKING
                        },
                    ),
                )
            }
        }

        val shares = cfg.reserveRules
            .filter { it.kind != "sinking" }
            .map { Share(it.id, it.name, it.pct, editable = true) }

        _state.value = State(
            cash = snapshot.cash,
            parts = parts,
            funds = funds.map { fund ->
                // A fund due inside the horizon has already moved from R_held
                // into C, so it can never be raided (§4.2).
                FundRow(fund, LocalDate.parse(fund.dueDate) <= LocalDate.parse(snapshot.horizonEnd))
            },
            envelopes = envelopes,
            debts = debts,
            debt = snapshot.debt,
            ceiling = money.debtCeiling(),
            shares = shares,
            commitments = runCatching { money.commitmentLines() }.getOrDefault(emptyList()),
            freeShare = (100 - shares.sumOf { it.pct }).coerceAtLeast(0),
            baselineIncome = cfg.baselineIncomeMinor,
            message = _state.value.message,
        )
    }

    /**
     * Move money into a pile, or take it back out.
     *
     * No journal: nothing enters or leaves the ledger, the same cash is simply
     * spoken for differently. That is exactly what headroom means — cash minus
     * what is reserved — so putting 500 into Yatırım takes 500 out of Ana para
     * by arithmetic rather than by a second entry that could disagree with it.
     */
    fun adjust(partId: String, delta: Long) {
        if (delta == 0L) return
        viewModelScope.launch {
            money.adjustBucket(partId, delta, reason = "elle")
            refresh.value++
        }
    }

    /** A new pile, with or without a share of income. */
    fun addPart(name: String, pct: Int, kind: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val id = slug(clean)
            money.setBucket(id, clean, kind, pct.takeIf { it > 0 })
            if (pct > 0) {
                updateRules { rules ->
                    rules.filterNot { it.id == id } + ReserveRuleConfig(id, clean, pct, kind)
                }
            }
            refresh.value++
        }
    }

    /**
     * Take a pile away: its money goes back to Ana para and it stops taking a
     * share. The bucket itself stays in the ledger, because the adjustments
     * that filled it are history and history does not get deleted.
     */
    fun removePart(partId: String) {
        viewModelScope.launch {
            val bucket = money.buckets().first().firstOrNull { it.id == partId } ?: return@launch
            if (bucket.held != 0L) money.adjustBucket(partId, -bucket.held, reason = "kaldırıldı")
            money.setBucket(bucket.id, bucket.name, bucket.kind, pct = null)
            updateRules { rules -> rules.filterNot { it.id == partId } }
            refresh.value++
        }
    }

    /** Change what a pile takes from each income. */
    fun setShare(partId: String, pct: Int) {
        viewModelScope.launch {
            val bucket = money.buckets().first().firstOrNull { it.id == partId } ?: return@launch
            val clamped = pct.coerceIn(0, 100)
            money.setBucket(bucket.id, bucket.name, bucket.kind, clamped.takeIf { it > 0 })
            updateRules { rules ->
                val without = rules.filterNot { it.id == partId }
                if (clamped > 0) {
                    without + ReserveRuleConfig(partId, bucket.name, clamped, bucket.kind)
                } else {
                    without
                }
            }
            refresh.value++
        }
    }

    fun createFund(
        bucketId: String,
        name: String,
        totalMinor: Long,
        due: LocalDate,
        renewsYearly: Boolean = false,
    ) {
        viewModelScope.launch {
            money.createSinkingFund(
                bucketId = bucketId,
                name = name,
                total = totalMinor,
                dueDate = due,
                renewsYearly = renewsYearly,
            )
        }
    }

    fun accrue(fundId: String) {
        viewModelScope.launch { money.accrueSinking(fundId) }
    }

    fun cancel(fundId: String) {
        viewModelScope.launch { money.cancelSinking(fundId) }
    }

    fun markPaid(fundId: String) {
        viewModelScope.launch {
            val next = money.markSinkingPaid(fundId)
            _state.update {
                it.copy(
                    message = if (next == null) {
                        "Ödendi"
                    } else {
                        "Ödendi · gelecek yıl için ${next.months} taksit × " +
                            com.tanisman.tracker.ui.common.Money.format(next.instalment) +
                            " kuruldu"
                    },
                )
            }
        }
    }

    /**
     * Create or correct a bill allowance (D-073).
     *
     * @param members the categories it covers, by name — the bills that come
     *   out of it as they arrive
     */
    fun setEnvelope(id: String?, name: String, monthlyMinor: Long, members: List<String>) {
        viewModelScope.launch {
            money.setEnvelope(
                id = id ?: com.tanisman.tracker.data.log.Ulid.generate(),
                name = name,
                monthly = monthlyMinor,
                members = members,
            )
            members.forEach { money.noteCategory(it, income = false) }
            money.syncEnvelopes()
            refresh.value++
        }
    }

    fun removeEnvelope(id: String) {
        viewModelScope.launch {
            money.removeEnvelope(id)
            money.syncEnvelopes()
            refresh.value++
        }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    /**
     * Rewrite the reserve rules, refusing anything that claims more than the
     * whole income.
     *
     * The refusal is a message rather than a clamp: silently trimming the last
     * share the user typed would leave the screen showing a number they did not
     * choose, and the sum is the one thing they are actually looking at.
     */
    private suspend fun updateRules(
        transform: (List<ReserveRuleConfig>) -> List<ReserveRuleConfig>,
    ) {
        val cfg = config.load()
        val next = transform(cfg.reserveRules).sortedBy { it.name }
        val total = next.sumOf { it.pct }
        if (total > 100) {
            _state.update { it.copy(message = "Paylar toplamı %$total — 100'ü aşamaz") }
            return
        }
        val errors = config.save(cfg.copy(reserveRules = next))
        _state.update { it.copy(message = errors.firstOrNull()) }
    }

    private fun slug(name: String): String {
        val base = name.lowercase()
            .map { ch ->
                when (ch) {
                    'ı' -> 'i'; 'ğ' -> 'g'; 'ü' -> 'u'; 'ş' -> 's'; 'ö' -> 'o'; 'ç' -> 'c'
                    else -> ch
                }
            }
            .filter { it.isLetterOrDigit() }
            .joinToString("")
            .take(12)
        return base.ifEmpty { "kova" } + "-" + System.currentTimeMillis().toString().takeLast(4)
    }

    companion object {
        const val FREE_ID = "__free"
        const val COMMITTED_ID = "__committed"
    }
}
