package com.tanisman.tracker.ui.money

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.core.CategoryClose
import com.tanisman.tracker.data.db.entity.RecurringRuleEntity
import com.tanisman.tracker.data.log.Ulid
import com.tanisman.tracker.data.repo.FixedItemText
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.data.repo.RecurrenceRule
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The inventory (P1, P2) and the monthly close (P18).
 *
 * "Inventory" is every commitment that repeats: income, rent, subscriptions.
 * The review mode exists because the point of listing them is deciding which to
 * keep — a list you only ever add to is how a subscription bill grows.
 */
@HiltViewModel
class InventoryViewModel @Inject constructor(
    private val money: MoneyRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val config: com.tanisman.tracker.data.repo.ConfigRepository,
) : ViewModel() {

    data class RuleRow(
        val rule: RecurringRuleEntity,
        val monthlyEquivalent: Long,
        val nextDate: LocalDate?,
    )

    data class State(
        val rules: List<RuleRow> = emptyList(),
        val monthlyIn: Long = 0,
        val monthlyOut: Long = 0,
        val reviewMode: Boolean = false,
        val closeResult: List<CategoryClose>? = null,
        /** Kuruş per whole unit, by currency code, for the items priced in one. */
        val rates: Map<String, Long> = emptyMap(),
        /** This month's expected-against-actual, one line per category. */
        val budgets: List<MoneyRepository.BudgetLine> = emptyList(),
        val month: String = LocalDate.now().let { "%04d-%02d".format(it.year, it.monthValue) },
        val message: String? = null,
    ) {
        val monthlyNet: Long get() = monthlyIn - monthlyOut
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        refreshBudgets()
        viewModelScope.launch {
            money.rules().collect { rules ->
                val rows = rules.map { rule ->
                    RuleRow(
                        rule = rule,
                        monthlyEquivalent = monthlyEquivalentOf(rule),
                        nextDate = runCatching { LocalDate.parse(rule.nextOccurrence) }.getOrNull(),
                    )
                }
                _state.update {
                    it.copy(
                        // Chronological, by the day of the month each falls
                        // on. Grouping income first read as a ledger; the
                        // question this list answers is "what comes out of
                        // this month, and when", and that is one sequence.
                        rules = rows.sortedWith(
                            compareBy({ r -> r.nextDate?.dayOfMonth ?: 99 }, { r -> r.rule.category }),
                        ),
                        monthlyIn = rows.filter { r -> r.rule.direction == "in" }
                            .sumOf { r -> r.monthlyEquivalent },
                        monthlyOut = rows.filter { r -> r.rule.direction != "in" }
                            .sumOf { r -> r.monthlyEquivalent },
                        rates = config.current().currencyRates,
                    )
                }
            }
        }
    }

    /**
     * What a rule costs per month, whatever its period.
     *
     * A yearly subscription and a monthly one are not comparable until both are
     * expressed the same way, and "keep or cut" is a comparison.
     */
    private fun monthlyEquivalentOf(rule: RecurringRuleEntity): Long {
        val amount = rule.amount ?: return 0
        val parsed = RecurrenceRule.parse(rule.rrule) ?: return amount
        val perMonth = when (parsed.freq) {
            RecurrenceRule.Freq.DAILY -> 30.0 / parsed.interval
            RecurrenceRule.Freq.WEEKLY ->
                (52.0 / 12.0 / parsed.interval) * parsed.byDay.size.coerceAtLeast(1)
            RecurrenceRule.Freq.MONTHLY ->
                (1.0 / parsed.interval) * parsed.byMonthDay.size.coerceAtLeast(1)
            RecurrenceRule.Freq.YEARLY -> 1.0 / (12.0 * parsed.interval)
        }
        return Math.round(amount * perMonth)
    }

    fun toggleReview() {
        _state.update { it.copy(reviewMode = !it.reviewMode) }
    }

    fun addRule(
        direction: String,
        category: String,
        amountMinor: Long,
        rule: RecurrenceRule,
        firstDate: LocalDate,
        flexible: Boolean,
        /** The last date it may fall on, or null to run until it is cut. */
        activeUntil: LocalDate? = null,
        fxCurrency: String? = null,
        fxAmount: Long? = null,
    ) {
        viewModelScope.launch {
            money.setRule(
                id = Ulid.generate(),
                direction = direction,
                category = category,
                amount = amountMinor,
                rrule = rule.toRruleString(),
                nextOccurrence = firstDate,
                flexible = flexible,
                activeUntil = activeUntil,
                fxCurrency = fxCurrency,
                fxAmount = fxAmount,
            )
            val created = money.materialiseRecurring()
            _state.update { it.copy(message = "$created planlı kayıt oluşturuldu") }
        }
    }

    /**
     * Correct a fixed item in place.
     *
     * The same id, so the log reads as one rule that changed rather than an old
     * one abandoned and a new one that looks like it. Occurrences already
     * materialised keep their amounts; the change applies from the next one.
     */
    fun updateRule(
        id: String,
        direction: String,
        category: String,
        amountMinor: Long,
        rule: RecurrenceRule,
        firstDate: LocalDate,
        flexible: Boolean,
        activeUntil: LocalDate? = null,
        fxCurrency: String? = null,
        fxAmount: Long? = null,
    ) {
        viewModelScope.launch {
            money.setRule(
                id = id,
                direction = direction,
                category = category,
                amount = amountMinor,
                rrule = rule.toRruleString(),
                nextOccurrence = firstDate,
                flexible = flexible,
                activeUntil = activeUntil,
                fxCurrency = fxCurrency,
                fxAmount = fxAmount,
            )
            money.materialiseRecurring()
            _state.update { it.copy(message = "Kalem güncellendi") }
        }
    }

    /**
     * Change what a currency is worth, and reprice everything billed in it.
     *
     * One number in one place. The alternative is opening every dollar item
     * and retyping a lira figure, which is how the figures stop matching the
     * rate and nobody notices.
     */
    fun setRate(currency: String, rateMinor: Long) {
        viewModelScope.launch {
            val cfg = config.current()
            config.save(cfg.copy(currencyRates = cfg.currencyRates + (currency to rateMinor)))
            val repriced = money.repriceCurrency(currency, rateMinor)
            money.materialiseRecurring()
            _state.update {
                it.copy(message = "$currency kuru güncellendi · $repriced kalem yeniden hesaplandı")
            }
        }
    }

    /**
     * P2 — cutting a rule stops future occurrences and leaves history alone.
     *
     * [activeUntil] is the last date it still applies, for the common case of a
     * subscription that runs to the end of a billing period. Null stops it now.
     */
    fun cut(ruleId: String, activeUntil: LocalDate? = null) {
        viewModelScope.launch {
            money.deactivateRule(ruleId, activeUntil)
            _state.update {
                it.copy(
                    message = activeUntil?.let { end -> "$end tarihine kadar sürecek" }
                        ?: "Kalem kesildi",
                )
            }
        }
    }

    /** P18 — close a month and carry each overrun into the next. */
    fun closeMonth(month: String) {
        viewModelScope.launch {
            val result = money.closeMonth(month)
            _state.update {
                it.copy(
                    closeResult = result,
                    message = if (result.isEmpty()) {
                        "Bu ay için tanımlı limit yok"
                    } else {
                        "${result.count { c -> c.overrun > 0 }} kategoride aşım devredildi"
                    },
                )
            }
        }
    }

    fun setLimit(category: String, month: String, limitMinor: Long) {
        viewModelScope.launch {
            money.setCategoryLimit(category, month, limitMinor)
            refreshBudgets()
        }
    }

    /** Budget a category by the day; zero hands it back to a monthly figure. */
    fun setDailyBudget(category: String, perDayMinor: Long) {
        viewModelScope.launch {
            money.setDailyBudget(category, perDayMinor)
            refreshBudgets()
        }
    }

    fun refreshBudgets() {
        viewModelScope.launch {
            val month = _state.value.month
            _state.update { it.copy(budgets = money.budgetLines(month)) }
        }
    }

    /**
     * Take a whole list of fixed items at once (D-070).
     *
     * The items go in only if **all** of them parse. A partial import of a
     * ledger is worse than none: the half that landed is invisible against the
     * half that did not, and running it again duplicates the first half.
     *
     * An item quoted in a foreign currency needs that currency's rate to have a
     * lira value; without one the lira figure is zero and the line says so
     * rather than quietly entering nothing.
     */
    /** The same import, from a file the user picked. */
    fun importFixedItemsFrom(uri: android.net.Uri) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    }
                }.getOrNull()
            }
            if (text == null) {
                _state.update { it.copy(message = "Dosya okunamadı") }
                return@launch
            }
            importFixedItems(text)
        }
    }

    fun importFixedItems(text: String) {
        viewModelScope.launch {
            val parsed = FixedItemText.parse(text)
            if (parsed.items.isEmpty()) {
                _state.update {
                    it.copy(message = "Hiçbir satır okunamadı — sütunlar: tür | ad | tutar | ne zaman")
                }
                return@launch
            }
            if (parsed.skipped.isNotEmpty()) {
                _state.update {
                    it.copy(
                        message = "${parsed.skipped.size} satır okunamadı, hiçbiri alınmadı: " +
                            parsed.skipped.take(2).joinToString(" · "),
                    )
                }
                return@launch
            }

            val rates = config.current().currencyRates
            var missingRate = 0
            var budgets = 0
            for (item in parsed.items) {
                if (item.kind == FixedItemText.Kind.BUDGET) {
                    // A daily budget is stored as the daily figure; a monthly
                    // one as this month's limit. Nothing is scheduled either
                    // way — a budget is an expectation, not a commitment.
                    if (item.period == FixedItemText.Period.DAILY) {
                        money.setDailyBudget(item.category, item.amount)
                    } else {
                        money.setDailyBudget(item.category, 0L)
                        money.setCategoryLimit(item.category, _state.value.month, item.amount)
                        money.noteCategory(item.category, income = false)
                    }
                    budgets++
                    continue
                }
                val rate = item.currency?.let { rates[it] }
                if (item.currency != null && rate == null) missingRate++
                val lira = if (item.currency == null) item.amount else money.inLira(item.amount, rate ?: 0L)
                val recurrence = when (item.period) {
                    FixedItemText.Period.MONTHLY_DAY -> RecurrenceRule.monthlyOn(item.dayOfMonth)
                    FixedItemText.Period.MONTHLY_END -> RecurrenceRule.monthlyAtEnd()
                    FixedItemText.Period.WEEKLY -> RecurrenceRule(RecurrenceRule.Freq.WEEKLY)
                    FixedItemText.Period.DAILY -> RecurrenceRule(RecurrenceRule.Freq.DAILY)
                    FixedItemText.Period.YEARLY -> RecurrenceRule(RecurrenceRule.Freq.YEARLY)
                }
                money.setRule(
                    id = Ulid.generate(),
                    direction = if (item.income) "in" else "out",
                    category = item.category,
                    amount = lira,
                    rrule = recurrence.toRruleString(),
                    // No start given means "from today", and the rule engine
                    // finds the first matching day after it on its own.
                    nextOccurrence = item.start ?: LocalDate.now(),
                    flexible = false,
                    activeUntil = item.end,
                    fxCurrency = item.currency,
                    fxAmount = item.currency?.let { item.amount },
                    name = item.name.takeIf { it != item.category },
                )
                money.noteCategory(item.category, item.income)
            }
            val created = money.materialiseRecurring()
            refreshBudgets()
            _state.update {
                it.copy(
                    message = buildString {
                        append("${parsed.items.size - budgets} kalem alındı · $created planlı kayıt")
                        if (budgets > 0) append(" · $budgets bütçe")
                        if (missingRate > 0) append(" · $missingRate kalemin kuru girilmedi")
                    },
                )
            }
        }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }
}
