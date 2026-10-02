package com.tanisman.tracker.data.repo

import com.tanisman.tracker.core.*
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.*
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import com.tanisman.tracker.data.log.Ulid
import java.time.LocalDate
import java.time.OffsetDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The ledger, as the app sees it.
 *
 * Every figure on every money screen comes from `state()`, which builds one
 * snapshot and hands it to the Rust core. Nothing derived is cached, and no
 * balance is ever stored: the equations are cheap and a stored figure would
 * drift out of agreement with the entries that produced it.
 */
@Singleton
class MoneyRepository @Inject constructor(
    private val db: TrackerDatabase,
    private val log: EventLog,
    private val projector: Projector,
    private val config: ConfigRepository,
) {
    // ------------------------------------------------------------- snapshot

    suspend fun snapshot(today: LocalDate = LocalDate.now()): MoneySnapshot = withContext(Dispatchers.IO) {
        val journals = db.money().allJournalsOnce()
        val byId = journals.associateBy { it.id }
        val allEntries = db.money().allEntries()
        val accountKinds = db.money().accountsOnce().associate { it.id to it.kind }

        val entries = allEntries.map { e ->
            LedgerEntry(
                id = e.id,
                journalId = e.journalId,
                date = e.date,
                amountSigned = e.amountSigned,
                // D1 counts only the asset leg. Without this every balanced
                // journal contributes zero and `cash` is always 0,00.
                accountKind = accountKindOf(accountKinds[e.accountId]),
                status = statusOf(byId[e.journalId]?.status),
                category = e.category,
                reversedBy = e.reversedBy,
            )
        }

        // Which way a journal moves money is decided by its effect on the
        // **asset** side, never by summing its entries: double entry means a
        // balanced journal sums to zero by construction, so a sum would call
        // every commitment zero and D6 would report no commitments at all.
        val entriesByJournal = allEntries.groupBy { it.journalId }
        val outflows = mutableListOf<ScheduledOutflow>()
        val incomes = mutableListOf<ScheduledIncome>()
        for (j in journals) {
            if (j.status == "posted" || j.status == "skipped" || j.status == "uncovered") continue
            val net = cashDeltaOf(entriesByJournal[j.id].orEmpty(), accountKinds)
            val category = entriesByJournal[j.id].orEmpty().firstOrNull()?.category ?: j.kind
            if (net < 0) {
                outflows += ScheduledOutflow(
                    journalId = j.id,
                    dueDate = j.date,
                    amount = -net,
                    status = statusOf(j.status),
                    category = category,
                    flexible = j.flexible,
                    snoozeCount = j.snoozeCount.toUInt(),
                    provisionFrom = provisionStart(j)?.toString(),
                )
            } else if (net > 0) {
                incomes += ScheduledIncome(
                    journalId = j.id,
                    dueDate = j.date,
                    amount = net,
                    status = statusOf(j.status),
                    // Earned income ends the horizon; a friend paying back a
                    // loan is money coming home, not a payday (D-088).
                    closesHorizon = entriesByJournal[j.id].orEmpty().any { accountKinds[it.accountId] == "revenue" },
                )
            }
        }

        MoneySnapshot(
            today = today.toString(),
            entries = entries,
            scheduledOutflows = outflows,
            scheduledIncomes = incomes,
            buckets = db.money().bucketsOnce().map { it.toCore() },
            sinkingFunds = db.money().fundsOnce().map { it.toCore() },
            debts = db.money().debtsOnce().filter { it.repaidAt == null }.map { it.toCore() },
            survivalFloorDaily = config.current().survivalFloorDailyMinor,
        )
    }

    suspend fun state(today: LocalDate = LocalDate.now()): MoneyState =
        moneyComputeState(snapshot(today))

    /** D8/D9 — the live check while the user types (P6). */
    suspend fun checkSpend(amount: Long, today: LocalDate = LocalDate.now()): SpendCheck =
        moneyCheckSpend(state(today), amount)

    /**
     * What the money is already spoken for, biggest first.
     *
     * The answer to "why can I not spend this?" is never the total — it is two
     * or three specific bills. A figure the user cannot trace back to something
     * they recognise is a figure they argue with.
     */
    suspend fun commitmentsInHorizon(
        today: LocalDate = LocalDate.now(),
        limit: Int = 3,
    ): List<Commitment> = withContext(Dispatchers.IO) {
        val snap = snapshot(today)
        val end = moneyComputeState(snap).horizonEnd
        snap.scheduledOutflows
            .filter { it.status != JournalStatus.POSTED && it.status != JournalStatus.SKIPPED }
            .mapNotNull { o ->
                // What D6 counts for it: all of it inside the horizon, the
                // share set aside so far beyond it (D6a), nothing otherwise.
                val counted = when {
                    o.dueDate <= end -> kotlin.math.abs(o.amount)
                    o.provisionFrom != null -> provisionOf(kotlin.math.abs(o.amount), o.provisionFrom!!, o.dueDate, today)
                        ?.counted ?: 0L
                    else -> 0L
                }
                if (counted > 0) Commitment(o.category, counted, o.dueDate) else null
            }
            .sortedByDescending { it.amountMinor }
            .take(limit)
    }

    /**
     * D6a — when a one-off payment started being set aside.
     *
     * Only a payment written by hand: its id is a ULID, which records the
     * moment it was entered. A rule's occurrence is paid out of its own
     * month's income and is not saved towards; card and allowance rows are
     * rewritten as they move, and their ids are not ULIDs.
     */
    private fun provisionStart(journal: JournalEntity): LocalDate? {
        if (journal.recurringRuleId != null) return null
        val millis = Ulid.timestampOf(journal.id) ?: return null
        return java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    }

    /**
     * What a payment of [amount] due on [due], entered today, adds to C today:
     * all of it inside the horizon, its first D6a share beyond, nothing when
     * it is less than a month away.
     */
    suspend fun committedToday(amount: Long, due: LocalDate, today: LocalDate = LocalDate.now()): Long {
        val end = runCatching { LocalDate.parse(state(today).horizonEnd) }.getOrNull() ?: return amount
        if (due <= end) return amount
        return provisionOf(amount, today.toString(), due.toString(), today)?.counted ?: 0L
    }

    private fun provisionOf(amount: Long, from: String, due: String, today: LocalDate): Provision? =
        runCatching { moneyProvision(amount, from, due, today.toString()) }.getOrNull()

    data class Commitment(val category: String, val amountMinor: Long, val dueDate: String)

    /** §4.4 — offered after a raid, never acted on. */
    suspend fun survivalCheck(state: MoneyState): SurvivalCheck =
        moneySurvivalCheck(state.dailyCap, config.current().survivalFloorDailyMinor, state.horizonDays)

    // ------------------------------------------------------------ forecast

    /**
     * D17 — the cash balance, day by day, [days] days ahead (D-087).
     *
     * [pace] is the everyday spending assumed for each day after today; null
     * takes it from the last month ([spendingPace]). The floor is the warning
     * threshold the user set.
     */
    suspend fun forecast(
        days: Int = 30,
        pace: Long? = null,
        today: LocalDate = LocalDate.now(),
    ): Forecast {
        val snap = snapshot(today)
        return moneyForecast(snap, days.toUInt(), pace ?: spendingPace(today), config.current().lowBalanceWarnMinor)
    }

    /**
     * What an ordinary day costs, from the last [window] days: everything
     * spent that was not a plan.
     *
     * A rule's occurrence (rent, a subscription), the card statement and an
     * allowance are left out — they are already on the forecast on their own
     * dates, and counting them in the pace as well would spend them twice.
     * A refund of an ordinary purchase comes back off it.
     */
    suspend fun spendingPace(today: LocalDate = LocalDate.now(), window: Int = 30): Long = withContext(Dispatchers.IO) {
        val kinds = db.money().accountsOnce().associate { it.id to it.kind }
        val all = db.money().allJournalsOnce()
        val byId = all.associateBy { it.id }
        val from = today.minusDays(window.toLong()).toString()
        val to = today.minusDays(1).toString()
        fun planned(j: JournalEntity?): Boolean =
            j == null || j.recurringRuleId != null || isSystemJournal(j.id)
        val total = all
            .filter { it.date in from..to && (it.status == "posted" || it.status == "uncovered") }
            .filter { j -> if (j.reversesJournalId != null) !planned(byId[j.reversesJournalId]) else !planned(j) }
            // The expense side, as the month's report reads it: a loan is not
            // spending, and half a shared bill is half.
            .sumOf { j -> db.money().entriesOf(j.id).filter { kinds[it.accountId] == "expense" }.sumOf { it.amountSigned } }
        (total / window).coerceAtLeast(0L)
    }

    /**
     * The dated payments and incomes behind a forecast, labelled, in order.
     * Anything overdue is listed on [today], where the forecast counts it.
     */
    suspend fun upcomingFlows(today: LocalDate, until: LocalDate): List<PlannedFlow> = withContext(Dispatchers.IO) {
        val kinds = db.money().accountsOnce().associate { it.id to it.kind }
        db.money().allJournalsOnce()
            .filter { it.status == "scheduled" || it.status == "due" }
            .mapNotNull { j ->
                val date = runCatching { LocalDate.parse(j.date) }.getOrNull() ?: return@mapNotNull null
                if (date > until) return@mapNotNull null
                val entries = db.money().entriesOf(j.id)
                val net = cashDeltaOf(entries, kinds)
                // A card purchase moves no cash; the statement that pays it does.
                if (net == 0L || entries.none { kinds[it.accountId] == "asset" }) return@mapNotNull null
                PlannedFlow(
                    date = maxOf(date, today),
                    label = j.note?.trim()?.takeIf { it.isNotEmpty() } ?: entries.firstOrNull()?.category ?: j.kind,
                    amount = net,
                    overdue = date < today,
                )
            }
            .sortedBy { it.date }
    }

    data class PlannedFlow(val date: LocalDate, val label: String, val amount: Long, val overdue: Boolean)

    suspend fun setLowBalanceWarn(minor: Long) {
        config.save(config.current().copy(lowBalanceWarnMinor = minor.coerceAtLeast(0L)))
    }

    // ------------------------------------------------------------ posting

    /**
     * Post or schedule a journal.
     *
     * The zero-sum rule is checked by the core before anything is written, and
     * again by a database trigger. A journal that does not balance never
     * reaches the log.
     */
    suspend fun writeJournal(
        kind: String,
        date: LocalDate,
        status: String,
        lines: List<JournalLine>,
        note: String? = null,
        flexible: Boolean = false,
        recurringRuleId: String? = null,
        raidId: String? = null,
        reversesJournalId: String? = null,
        /**
         * A caller-chosen id, for writes that must be repeatable.
         *
         * Materialising a recurring rule is the case: the projection can be
         * rebuilt at any time and the materialiser can run twice, and with a
         * fresh ULID each time that turns one rent into two. A deterministic id
         * makes the second write an upsert of the first.
         */
        id: String? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        val journalId = id ?: Ulid.generate()
        val accountKinds = db.money().accountsOnce().associate { it.id to it.kind }
        val entries = lines.mapIndexed { index, line ->
            LedgerEntry(
                id = if (id != null) "$journalId-$index" else Ulid.generate(),
                journalId = journalId,
                date = date.toString(),
                amountSigned = line.amountSigned,
                accountKind = accountKindOf(accountKinds[line.accountId]),
                status = statusOf(status),
                category = line.category,
                reversedBy = null,
            )
        }
        try {
            moneyValidateJournal(entries)
        } catch (e: CoreException) {
            return@withContext Result.failure(IllegalArgumentException(e.message ?: "journal does not balance"))
        }

        val eventType = when {
            reversesJournalId != null -> EventType.JOURNAL_REVERSED
            status == "posted" || status == "uncovered" -> EventType.JOURNAL_POSTED
            else -> EventType.JOURNAL_SCHEDULED
        }
        val event = log.append(
            eventType,
            buildJsonObject {
                put("id", journalId)
                put("date", date.toString())
                put("kind", kind)
                put("status", status)
                note?.let { put("note", it) }
                put("flexible", flexible)
                recurringRuleId?.let { put("recurringRuleId", it) }
                reversesJournalId?.let { put("reversesJournalId", it) }
                put("originalDue", date.toString())
                putJsonArray("entries") {
                    lines.forEachIndexed { index, line ->
                        add(
                            buildJsonObject {
                                put("id", entries[index].id)
                                put("accountId", line.accountId)
                                put("date", date.toString())
                                put("amountSigned", line.amountSigned)
                                put("category", line.category)
                                line.subtype?.let { put("subtype", it) }
                                line.note?.let { put("note", it) }
                                raidId?.let { put("raidId", it) }
                            },
                        )
                    }
                }
            },
        )
        projector.applyLive(event)
        Result.success(journalId)
    }

    /** P5 — confirm a pending journal: it posts on the day it is confirmed. */
    /**
     * Post a scheduled journal.
     *
     * [on] defaults to the day the money actually moved, which for anything
     * already overdue is its due date and not today. Stamping every late
     * confirmation with today's date put a rent paid on the 1st into the 8th's
     * row — and the first thing a new user does is set up their inventory and
     * confirm the month that has already happened, so the timeline would be
     * wrong from the first screen. Neither equation minds: D1 counts anything
     * dated up to today, and D6 stops counting it because the status changed,
     * not because of the date.
     */
    suspend fun confirm(journalId: String, on: LocalDate? = null): Result<String> {
        val journal = db.money().journal(journalId)
            ?: return Result.failure(IllegalArgumentException("journal not found"))
        val entries = db.money().entriesOf(journalId)
        if (entries.isEmpty()) return Result.failure(IllegalArgumentException("journal has no entries"))

        val today = LocalDate.now()
        val due = runCatching { LocalDate.parse(journal.date) }.getOrNull()
        val postedOn = on ?: due?.takeIf { it.isBefore(today) } ?: today

        val event = log.append(
            EventType.JOURNAL_POSTED,
            buildJsonObject {
                put("id", journal.id)
                put("date", postedOn.toString())
                put("kind", journal.kind)
                put("status", "posted")
                journal.note?.let { put("note", it) }
                put("flexible", journal.flexible)
                // A paid subscription is still a subscription: the rule is what
                // the renewal decision and next month's charge hang off.
                journal.recurringRuleId?.let { put("recurringRuleId", it) }
                put("originalDue", journal.originalDue ?: journal.date)
                putJsonArray("entries") {
                    entries.forEach { e ->
                        add(
                            buildJsonObject {
                                put("id", e.id)
                                put("accountId", e.accountId)
                                put("date", postedOn.toString())
                                put("amountSigned", e.amountSigned)
                                put("category", e.category)
                                e.subtype?.let { put("subtype", it) }
                                e.note?.let { put("note", it) }
                            },
                        )
                    }
                }
            },
        )
        projector.applyLive(event)

        /*
         * An income divides itself on the way in.
         *
         * The split used to be a screen: type the amount, read the preview,
         * press apply. That screen is gone, and this is where it went — money
         * arriving is the moment the shares are for, and a rule that only runs
         * when somebody remembers to visit a second screen is a rule that does
         * not run. The percentages are the decision, made in advance and
         * visible next to the balances they fill.
         *
         * Internal debt is repaid first, then each share moves into its pile;
         * whatever the rules do not claim stays spendable.
         */
        val kinds = db.money().accountsOnce().associate { it.id to it.kind }
        val net = cashDeltaOf(entries, kinds)
        // Only earned income divides into shares. A loan paid back is the
        // user's own money returning; putting a slice of it into the reserves
        // would take the same money twice (D-088).
        if (net > 0 && entries.any { kinds[it.accountId] == "revenue" }) {
            runCatching { applyCascade(previewCascade(net, postedOn), journal.id, postedOn) }
        }
        return Result.success(journal.id)
    }

    /** P16/D15 — three snoozes and no more. */
    suspend fun snooze(journalId: String): Result<LocalDate> {
        val journal = db.money().journal(journalId)
            ?: return Result.failure(IllegalArgumentException("journal not found"))
        val original = journal.originalDue ?: journal.date
        val next = moneySnooze(original, journal.snoozeCount.toUInt())
            ?: return Result.failure(IllegalStateException("snooze limit reached"))
        val event = log.append(
            EventType.JOURNAL_SNOOZED,
            buildJsonObject {
                put("id", journalId)
                put("snoozeCount", journal.snoozeCount + 1)
                put("newDue", next)
            },
        )
        projector.applyLive(event)
        return Result.success(LocalDate.parse(next))
    }

    /**
     * Stop a subscription, from its next billing date.
     *
     * Two things at once, because they are one decision: the occurrence sitting
     * on the calendar is skipped, and the rule behind it stops producing more.
     * Doing only the first leaves next month's charge already scheduled; doing
     * only the second leaves this month's still due.
     *
     * The rule keeps everything it has already done — an append-only log has no
     * other option, and it is the right answer anyway: the months that were paid
     * were paid.
     *
     * @return the rule that was stopped, or null when the journal was a one-off
     */
    /**
     * What has actually left the account today, as a positive figure.
     *
     * Posted entries on the asset side only. A scheduled payment due today has
     * not been spent yet, and counting it would make the bubble's figure jump
     * the moment a bill was entered rather than when it was paid.
     */
    suspend fun spentOn(day: LocalDate = LocalDate.now()): Long = withContext(Dispatchers.IO) {
        val kinds = db.money().accountsOnce().associate { it.id to it.kind }
        val journals = db.money().journalsBetweenOnce(day.toString(), day.toString())
            .filter { it.status == "posted" || it.status == "uncovered" }
        journals.sumOf { journal ->
            val net = cashDeltaOf(db.money().entriesOf(journal.id), kinds)
            if (net < 0) -net else 0L
        }
    }

    /**
     * Withdraw a journal that never reached the ledger.
     *
     * Refuses anything posted. A posted journal is corrected by a reversing
     * journal and never by removal — that rule is what makes the ledger
     * auditable, and it does not bend for convenience.
     *
     * A skipped one is fair game, though: skipping says the payment will not
     * happen, so no balance ever depended on it, and leaving the row on the
     * timeline for ever is a decision the user should be able to take back.
     *
     * @return null on success, or why it was refused
     */
    suspend fun deleteJournal(journalId: String): String? {
        val journal = db.money().journal(journalId) ?: return "Kayıt bulunamadı"
        if (journal.status !in NEVER_POSTED) {
            return "İşlenmiş kayıt silinmez — ters kayıt kullan"
        }
        val event = log.append(
            EventType.JOURNAL_DELETED,
            buildJsonObject {
                put("id", journalId)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
        return null
    }

    /**
     * A payment not yet made, stated again: a new amount, a new date, a new
     * note (D-083).
     *
     * It is the same journal — same id, so D6a still counts its shares from
     * the day it was first entered — written again through the path the
     * projection already has for re-stating an unposted journal: its entries
     * are replaced, never updated. A paid row is not a plan any more and is
     * corrected with a reversal instead. A rule's occurrence changes for this
     * month only; the rule itself is edited under Sabit kalemler.
     */
    suspend fun editScheduled(
        journalId: String,
        amount: Long,
        date: LocalDate,
        note: String?,
    ): Result<String> {
        val journal = db.money().journal(journalId)
            ?: return Result.failure(IllegalArgumentException("Kayıt bulunamadı"))
        if (journal.status !in setOf("scheduled", "due")) {
            return Result.failure(IllegalStateException("İşlenmiş kayıt düzenlenmez — ters kayıt kullan"))
        }
        if (isSystemJournal(journal.id)) {
            return Result.failure(IllegalStateException("Bu satırı uygulama kendisi yazıyor"))
        }
        if (amount <= 0) return Result.failure(IllegalArgumentException("Tutar sıfırdan büyük olmalı"))
        val lines = rescaleLines(db.money().entriesOf(journalId), amount)
            ?: return Result.failure(IllegalStateException("Kaydın satırları okunamadı"))
        return writeJournal(
            kind = journal.kind,
            date = date,
            status = journal.status,
            lines = lines,
            note = note?.trim()?.ifEmpty { null },
            flexible = journal.flexible,
            recurringRuleId = journal.recurringRuleId,
            id = journal.id,
        )
    }

    /**
     * D-085 — a plan paid at an amount other than the one expected.
     *
     * Rent that came to 12.450 rather than 12.000, a salary that arrived in two
     * halves, a hotel hold captured for less than it held. The journal is
     * stated again at [actual] and then posted the way "Ödendi" posts it, so
     * an income still divides into its shares — on what actually arrived. When
     * less was paid than expected and [remainderOn] is given, what is still
     * owed becomes a plan of its own on that day; without it the difference is
     * let go.
     *
     * @return the id of the remainder's journal, or of this one when there is
     *   none
     */
    suspend fun confirmWithAmount(journalId: String, actual: Long, remainderOn: LocalDate?): Result<String> {
        val journal = db.money().journal(journalId)
            ?: return Result.failure(IllegalArgumentException("Kayıt bulunamadı"))
        if (journal.status !in setOf("scheduled", "due")) {
            return Result.failure(IllegalStateException("Bu kayıt zaten işlenmiş"))
        }
        if (actual <= 0) return Result.failure(IllegalArgumentException("Tutar sıfırdan büyük olmalı"))
        val entries = db.money().entriesOf(journalId)
        val expected = amountOf(entries)
        if (actual != expected) {
            val lines = rescaleLines(entries, actual)
                ?: return Result.failure(IllegalStateException("Kaydın satırları okunamadı"))
            writeJournal(
                kind = journal.kind,
                date = LocalDate.parse(journal.date),
                status = journal.status,
                lines = lines,
                note = journal.note,
                flexible = journal.flexible,
                recurringRuleId = journal.recurringRuleId,
                id = journal.id,
            ).onFailure { return Result.failure(it) }
        }
        confirm(journalId).onFailure { return Result.failure(it) }
        if (remainderOn == null || actual >= expected) return Result.success(journalId)
        // Scaled from the lines as they were, so a split remainder keeps the
        // split. Not tied to the rule: it is what is left of this month, not
        // next month's occurrence.
        val lines = rescaleLines(entries, expected - actual)
            ?: return Result.failure(IllegalStateException("Kalan yazılamadı"))
        return writeJournal(
            kind = journal.kind,
            date = remainderOn,
            status = "scheduled",
            lines = lines,
            note = "Kalan · " + (journal.note ?: entries.firstOrNull()?.category ?: journal.kind),
            flexible = journal.flexible,
        ).onSuccess { copyTags(journalId, it) }
    }

    /**
     * D-085 — part of a paid journal back: a partial refund.
     *
     * Written as a reversal of [amount] rather than of the whole, pointing at
     * the journal it refunds, so the month's spending nets down and the link
     * survives. The refunds of a journal can never add up to more than it was:
     * money coming back beyond that is income, not a refund.
     */
    suspend fun refund(journalId: String, amount: Long, on: LocalDate = LocalDate.now()): Result<String> {
        val journal = db.money().journal(journalId)
            ?: return Result.failure(IllegalArgumentException("Kayıt bulunamadı"))
        if (journal.status != "posted" && journal.status != "uncovered") {
            return Result.failure(IllegalStateException("Ödenmemiş bir kayıt iade edilmez — atla ya da sil"))
        }
        if (journal.reversesJournalId != null) {
            return Result.failure(IllegalStateException("Bu zaten bir iade"))
        }
        val entries = db.money().entriesOf(journalId)
        val left = amountOf(entries) - refundedOf(journalId)
        if (left <= 0) return Result.failure(IllegalStateException("Tamamı zaten iade edildi"))
        if (amount <= 0 || amount > left) {
            return Result.failure(IllegalArgumentException("En fazla ${left / 100},${"%02d".format(left % 100)} ₺ iade edilebilir"))
        }
        val lines = rescaleLines(entries, amount)
            ?: return Result.failure(IllegalStateException("Kaydın satırları okunamadı"))
        val id = Ulid.generate()
        val event = log.append(
            EventType.JOURNAL_REVERSED,
            buildJsonObject {
                put("id", id)
                put("date", on.toString())
                put("kind", "adjustment")
                put("status", "posted")
                put("reversesJournalId", journalId)
                put("originalDue", on.toString())
                // The row already shows the category; the note says what is new.
                put("note", journal.note?.takeIf { it != entries.firstOrNull()?.category }?.let { "İade · $it" } ?: "İade")
                putJsonArray("entries") {
                    lines.forEachIndexed { index, line ->
                        add(
                            buildJsonObject {
                                put("id", "$id-$index")
                                put("accountId", line.accountId)
                                put("date", on.toString())
                                // The mirror of the journal it refunds.
                                put("amountSigned", -line.amountSigned)
                                put("category", line.category)
                            },
                        )
                    }
                }
            },
        )
        projector.applyLive(event)
        copyTags(journalId, id)
        return Result.success(id)
    }

    /** A refund carries the tags of what it refunds, so a project's total nets down. */
    private suspend fun copyTags(from: String, to: String) {
        val tags = tagsOf(from)
        if (tags.isNotEmpty()) setTags(to, tags)
    }

    /** What a journal has already been refunded, across every reversal pointing at it. */
    suspend fun refundedOf(journalId: String): Long = withContext(Dispatchers.IO) {
        db.money().allJournalsOnce()
            .filter { it.reversesJournalId == journalId }
            .sumOf { amountOf(db.money().entriesOf(it.id)) }
    }

    /** How much a journal can still be refunded. */
    suspend fun refundable(journalId: String): Long =
        amountOf(db.money().entriesOf(journalId)) - refundedOf(journalId)

    /** A journal's size: what one side of it adds up to. */
    private fun amountOf(entries: List<EntryEntity>): Long =
        entries.filter { it.amountSigned > 0 }.sumOf { it.amountSigned }

    /** Journals whose note carries a marker — used to take demo rows back out. */
    suspend fun taggedJournals(tag: String): List<JournalEntity> = withContext(Dispatchers.IO) {
        db.money().allJournalsOnce().filter { it.note?.contains(tag) == true }
    }

    /**
     * Every journal a rule whose id starts with [prefix] has produced.
     *
     * The occurrences a rule materialises carry no note of their own, so a
     * marker in the note cannot find them — and they are exactly what is left
     * behind when a rule is stopped: next month's charge, already written.
     * Removing the thing that made them has to mean removing them too.
     */
    suspend fun journalsOfRulePrefix(prefix: String): List<JournalEntity> =
        withContext(Dispatchers.IO) {
            db.money().allJournalsOnce()
                .filter { it.recurringRuleId?.startsWith(prefix) == true }
        }

    /** Every recurring rule, active or not. */
    suspend fun allRules(): List<RecurringRuleEntity> = withContext(Dispatchers.IO) {
        db.money().allRulesOnce()
    }

    suspend fun cancelSubscription(journalId: String): String? {
        val journal = db.money().journal(journalId) ?: return null
        skip(journalId)
        val ruleId = journal.recurringRuleId ?: return null
        // Inclusive, and set to the day before this occurrence: the charge being
        // cancelled is this one, so the rule's last valid date is before it.
        val until = runCatching { LocalDate.parse(journal.date).minusDays(1) }.getOrNull()
        deactivateRule(ruleId, until)
        return ruleId
    }

    /**
     * Every recurring charge close enough to warn about.
     *
     * Read straight from the journals rather than from the rules: a rule says
     * what *will* be scheduled, a journal is what *is*, and the reminder is
     * about a charge that is actually on the calendar. A journal that has been
     * confirmed, skipped or snoozed away drops out of this list on its own,
     * which is what makes cancelling silence the rest of its notifications
     * without anything having to hunt them down.
     */
    suspend fun upcomingSubscriptions(
        today: LocalDate = LocalDate.now(),
        withinDays: Long = 7,
    ): List<UpcomingCharge> = withContext(Dispatchers.IO) {
        val until = today.plusDays(withinDays)
        db.money().journalsBetweenOnce(today.toString(), until.toString())
            .filter { it.status == "scheduled" || it.status == "due" }
            .filter { it.recurringRuleId != null }
            .mapNotNull { journal ->
                val due = runCatching { LocalDate.parse(journal.date) }.getOrNull()
                    ?: return@mapNotNull null
                val entries = db.money().entriesOf(journal.id)
                val accountKinds = db.money().accountsOnce().associate { it.id to it.kind }
                val net = cashDeltaOf(entries, accountKinds)
                // Only money going out. An incoming subscription is a salary,
                // and nobody needs three days' warning that they are about to
                // be paid.
                if (net >= 0) return@mapNotNull null
                UpcomingCharge(
                    journalId = journal.id,
                    ruleId = journal.recurringRuleId,
                    // The note first, because that is where the subscription's
                    // *name* is. Falling back to the category gave every one of
                    // them the same warning: three different services all
                    // announcing themselves as "Abonelik" is three warnings you
                    // cannot tell apart, which is the one thing this
                    // notification has to do.
                    label = journal.note?.trim()?.takeIf { it.isNotEmpty() }
                        ?: entries.firstOrNull()?.category
                        ?: journal.kind,
                    dueDate = due,
                )
            }
    }

    data class UpcomingCharge(
        val journalId: String,
        val ruleId: String?,
        val label: String,
        val dueDate: LocalDate,
    )

    /**
     * The subscriptions that renew on [date], whatever was decided about them.
     *
     * Unlike [upcomingSubscriptions] this keeps the ones already answered, and
     * says which answer they got. It is what the day screen shows: the renewal
     * is an item on that day either way, and a row that disappears the moment
     * you cancel it takes the record of the decision with it.
     */
    suspend fun subscriptionsOn(date: LocalDate): List<SubscriptionDecision> =
        withContext(Dispatchers.IO) {
            val accountKinds = db.money().accountsOnce().associate { it.id to it.kind }
            val all = db.money().allJournalsOnce()
            // Which journals have been corrected. Read from the journal that
            // did the correcting rather than from a flag on the original: the
            // entries are append-only and cannot be marked after the fact,
            // which is the whole reason a reversal is a second journal.
            val reversed = all.mapNotNull { it.reversesJournalId }.toSet()
            all.filter { it.date == date.toString() }
                .filter { it.recurringRuleId != null }
                // A correction is not a decision, and neither is the thing it
                // undid: showing either would put a renewal on the day that
                // nobody has to answer any more.
                .filter { it.reversesJournalId == null && it.id !in reversed }
                .mapNotNull { journal ->
                    val entries = db.money().entriesOf(journal.id)
                    val net = cashDeltaOf(entries, accountKinds)
                    // Money going out only: an incoming rule is a salary, and
                    // there is nothing to decide about being paid.
                    if (net >= 0) return@mapNotNull null
                    SubscriptionDecision(
                        journalId = journal.id,
                        label = journal.note?.trim()?.takeIf { it.isNotEmpty() }
                            ?: entries.firstOrNull()?.category
                            ?: journal.kind,
                        amount = -net,
                        answer = when (journal.status) {
                            "skipped" -> SubscriptionAnswer.CANCELLED
                            "posted", "uncovered" -> SubscriptionAnswer.RENEWED
                            else -> SubscriptionAnswer.UNDECIDED
                        },
                    )
                }
        }

    data class SubscriptionDecision(
        val journalId: String,
        val label: String,
        val amount: Long,
        val answer: SubscriptionAnswer,
    )

    enum class SubscriptionAnswer { UNDECIDED, CANCELLED, RENEWED }

    suspend fun skip(journalId: String) {
        val event = log.append(
            EventType.JOURNAL_SKIPPED,
            buildJsonObject {
                put("id", journalId)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * A correction: the reversing journal, never an UPDATE.
     *
     * When the original was a raid, every debt row sharing its `raid_id` is
     * closed and every bucket refilled, so reverting one part reverts all (M14).
     */
    suspend fun reverse(journalId: String, on: LocalDate = LocalDate.now()): Result<String> {
        val entries = db.money().entriesOf(journalId)
        if (entries.isEmpty()) return Result.failure(IllegalArgumentException("nothing to reverse"))
        // After a partial refund, a full reversal would give back more than
        // was paid: what is reversed is what has not been refunded yet (D-085).
        val refunded = refundedOf(journalId)
        if (refunded > 0) {
            val left = amountOf(entries) - refunded
            if (left <= 0) return Result.failure(IllegalStateException("Tamamı zaten iade edildi"))
            return refund(journalId, left, on)
        }
        val original = db.money().journal(journalId)
            ?: return Result.failure(IllegalArgumentException("journal not found"))

        val accountKinds = db.money().accountsOnce().associate { it.id to it.kind }
        val core = entries.map {
            LedgerEntry(
                id = it.id,
                journalId = it.journalId,
                date = it.date,
                amountSigned = it.amountSigned,
                accountKind = accountKindOf(accountKinds[it.accountId]),
                status = statusOf(original.status),
                category = it.category,
                reversedBy = null,
            )
        }
        val newId = Ulid.generate()
        val reversal = moneyReversalOf(core, newId, on.toString())

        val event = log.append(
            EventType.JOURNAL_REVERSED,
            buildJsonObject {
                put("id", newId)
                put("date", on.toString())
                put("kind", "adjustment")
                put("status", "posted")
                put("reversesJournalId", journalId)
                put("originalDue", on.toString())
                putJsonArray("entries") {
                    reversal.forEachIndexed { index, r ->
                        add(
                            buildJsonObject {
                                put("id", r.id)
                                put("accountId", entries[index].accountId)
                                put("date", on.toString())
                                put("amountSigned", r.amountSigned)
                                put("category", r.category)
                            },
                        )
                    }
                }
            },
        )
        projector.applyLive(event)

        // Unwind the raid, if this journal was one.
        val raidId = entries.firstNotNullOfOrNull { it.raidId }
        if (raidId != null) unwindRaid(raidId, on)

        return Result.success(newId)
    }

    private suspend fun unwindRaid(raidId: String, on: LocalDate) {
        val debts = db.money().debtsOfRaid(raidId)
        for (d in debts.filter { it.repaidAt == null }) {
            val event = log.append(
                EventType.DEBT_REPAID,
                buildJsonObject {
                    put("debtId", d.id)
                    put("amount", d.amount)
                    put("at", on.toString())
                },
            )
            projector.applyLive(event)
        }
    }

    // ----------------------------------------------------- tags & projects

    /**
     * The tags on a journal, the whole set (D-089). An empty list takes them
     * all off. Written as one event so a replay lands on the last word.
     */
    suspend fun setTags(journalId: String, tags: List<String>) {
        val clean = tags.mapNotNull(::normaliseTag).distinct()
        val event = log.append(
            EventType.JOURNAL_TAGS_SET,
            buildJsonObject {
                put("journalId", journalId)
                putJsonArray("tags") { clean.forEach { add(it) } }
            },
        )
        projector.applyLive(event)
    }

    suspend fun tagsOf(journalId: String): List<String> = db.money().tagsOf(journalId).map { it.tag }

    /** Tags of every journal between two dates, by journal. */
    suspend fun tagsBetween(from: LocalDate, to: LocalDate): Map<String, List<String>> =
        db.money().tagsBetween(from.toString(), to.toString()).groupBy({ it.journalId }, { it.tag })

    /** Every tag in use, the most used first — the chips the entry sheet offers. */
    suspend fun knownTags(): List<String> =
        db.money().allTags().groupingBy { it.tag }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key }

    data class TagTotal(val tag: String, val spent: Long, val byCategory: List<Pair<String, Long>>, val journals: Int)

    /** What each tag has cost, all time, net of refunds. */
    suspend fun tagTotals(): List<TagTotal> = withContext(Dispatchers.IO) {
        val counts = db.money().allTags().groupingBy { it.tag }.eachCount()
        val spend = db.money().tagSpend().groupBy { it.tag }
        // A tag with nothing spent under it yet — an income, a plan — is
        // still listed, at zero.
        counts.keys.map { tag ->
            val rows = spend[tag].orEmpty()
            TagTotal(
                tag = tag,
                spent = rows.sumOf { it.spent },
                byCategory = rows.filter { it.spent != 0L }.sortedByDescending { it.spent }.map { it.category to it.spent },
                journals = counts[tag] ?: 0,
            )
        }.sortedByDescending { it.spent }
    }

    fun projects(): Flow<List<ProjectEntity>> = db.money().projects()

    /**
     * Start or change a project (D-089). Its tag is its name, normalised, so
     * the journals are tagged with the word the user already thinks of it by.
     */
    suspend fun setProject(name: String, budget: Long, endsOn: LocalDate?, tag: String? = null): Result<String> {
        val key = tag ?: normaliseTag(name) ?: return Result.failure(IllegalArgumentException("İsim boş olamaz"))
        val existing = db.money().project(key)
        val event = log.append(
            EventType.PROJECT_SET,
            buildJsonObject {
                put("tag", key)
                put("name", name.trim())
                put("budget", budget.coerceAtLeast(0L))
                endsOn?.let { put("endsOn", it.toString()) }
                existing?.closedAt?.let { put("closedAt", it) }
            },
        )
        projector.applyLive(event)
        return Result.success(key)
    }

    /** What a project cost against what it was given, by category — the close report. */
    data class ProjectReport(
        val project: ProjectEntity,
        val spent: Long,
        val byCategory: List<Pair<String, Long>>,
        val journals: List<JournalEntity>,
        /** What each journal spent, by id — negative for a refund. */
        val spentBy: Map<String, Long> = emptyMap(),
    ) {
        val left: Long get() = project.budget - spent
    }

    suspend fun projectReport(tag: String): ProjectReport? = withContext(Dispatchers.IO) {
        val project = db.money().project(tag) ?: return@withContext null
        val rows = db.money().tagSpend().filter { it.tag == tag }
        val kinds = db.money().accountsOnce().associate { it.id to it.kind }
        val journals = db.money().journalsTagged(tag)
        ProjectReport(
            project = project,
            spent = rows.sumOf { it.spent },
            byCategory = rows.filter { it.spent != 0L }.sortedByDescending { it.spent }.map { it.category to it.spent },
            journals = journals,
            spentBy = journals.associate { j ->
                j.id to db.money().entriesOf(j.id).filter { kinds[it.accountId] == "expense" }.sumOf { it.amountSigned }
            },
        )
    }

    /** Close a project, or open it again: the report stays either way. */
    suspend fun closeProject(tag: String, closed: Boolean = true): Result<ProjectReport> {
        val project = db.money().project(tag) ?: return Result.failure(IllegalArgumentException("Proje bulunamadı"))
        val event = log.append(
            EventType.PROJECT_SET,
            buildJsonObject {
                put("tag", project.tag)
                put("name", project.name)
                put("budget", project.budget)
                project.endsOn?.let { put("endsOn", it) }
                if (closed) put("closedAt", LocalDate.now().toString())
            },
        )
        projector.applyLive(event)
        return projectReport(tag)?.let { Result.success(it) } ?: Result.failure(IllegalStateException("Rapor okunamadı"))
    }

    // ----------------------------------------------------------- statements

    /**
     * A statement read and set against the ledger, nothing written yet (D-090).
     *
     * @param guesses a category for each line to be added: what the same shop
     *   was filed under last time, else what its name suggests
     * @param appCash the app's cash at the statement's last day as it stands
     * @param afterApply the same figure once the plan is applied
     */
    data class StatementPreview(
        val parsed: ParsedStatement,
        val plan: ReconcilePlan,
        val guesses: List<String>,
        val appCash: Long,
        val afterApply: Long,
    ) {
        /** Statement balance minus the app's, once applied; null when the bank gave no balances. */
        val difference: Long? get() = parsed.closingBalance?.let { it - afterApply }
    }

    suspend fun previewStatement(text: String): Result<StatementPreview> = withContext(Dispatchers.IO) {
        val parsed = parseStatement(text)
        val from = parsed.from ?: return@withContext Result.failure(IllegalArgumentException("Okunabilir satır yok"))
        val to = parsed.to!!
        val plan = reconcile(parsed.lines, statementCandidates(from.minusDays(10), to.plusDays(10)))
        val history = merchantHistory()
        val guesses = plan.missing.map { line ->
            history[merchantKey(line.description)] ?: guessCategory(line.description) ?: "Diğer"
        }
        val appCash = moneyComputeState(snapshot(to)).cash
        Result.success(
            StatementPreview(
                parsed = parsed,
                plan = plan,
                guesses = guesses,
                appCash = appCash,
                afterApply = appCash + plan.missing.sumOf { it.amount } +
                    plan.paid.filter { it.line.date <= to }.sumOf { it.line.amount },
            ),
        )
    }

    /** Every journal that moves cash, as the bank would show it. */
    private suspend fun statementCandidates(from: LocalDate, to: LocalDate): List<LedgerCandidate> {
        val kinds = db.money().accountsOnce().associate { it.id to it.kind }
        return db.money().journalsBetweenOnce(from.toString(), to.toString())
            .filter { it.status != "skipped" }
            .mapNotNull { j ->
                val entries = db.money().entriesOf(j.id)
                val cash = entries.filter { kinds[it.accountId] == "asset" }
                if (cash.isEmpty()) return@mapNotNull null
                val amount = cash.sumOf { it.amountSigned }
                if (amount == 0L) return@mapNotNull null
                LedgerCandidate(
                    journalId = j.id,
                    date = LocalDate.parse(j.date),
                    amount = amount,
                    posted = j.status == "posted" || j.status == "uncovered",
                    label = j.note?.takeIf { it.isNotBlank() } ?: entries.first().category,
                )
            }
    }

    /** What each shop was last filed under, keyed by its merchant name. */
    private suspend fun merchantHistory(): Map<String, String> {
        val kinds = db.money().accountsOnce().associate { it.id to it.kind }
        return db.money().allJournalsOnce()
            .filter { (it.status == "posted" || it.status == "uncovered") && !it.note.isNullOrBlank() && it.reversesJournalId == null }
            .mapNotNull { j ->
                val category = db.money().entriesOf(j.id)
                    .firstOrNull { kinds[it.accountId] == "expense" || kinds[it.accountId] == "revenue" }?.category
                    ?: return@mapNotNull null
                merchantKey(j.note!!).takeIf { it.isNotEmpty() }?.let { it to category }
            }
            .toMap() // oldest first, so the latest filing wins
    }

    data class StatementResult(val added: Int, val confirmed: Int, val corrected: Long?)

    /**
     * Apply what the user kept of a preview (D-090): plans the bank says were
     * paid are confirmed on the bank's date, lines the ledger lacks are added
     * under [categories] (null skips a line), and — only when asked — the
     * difference that is left is closed with an adjustment. Every journal the
     * statement accounted for is then marked as seen by it.
     */
    suspend fun applyStatement(
        preview: StatementPreview,
        confirmPaid: List<Boolean>,
        categories: List<String?>,
        correctDifference: Boolean,
    ): Result<StatementResult> {
        val to = preview.parsed.to ?: return Result.failure(IllegalArgumentException("Boş ekstre"))
        val seen = preview.plan.matched.map { it.candidate.journalId }.toMutableList()
        var confirmed = 0
        preview.plan.paid.forEachIndexed { i, match ->
            if (confirmPaid.getOrElse(i) { true }) {
                confirm(match.candidate.journalId, on = match.line.date).onSuccess {
                    confirmed++
                    seen += match.candidate.journalId
                }
            }
        }
        ensureAccount(CASH_ACCOUNT_ID, "Nakit", "asset")
        var added = 0
        preview.plan.missing.forEachIndexed { i, line ->
            val category = categories.getOrNull(i)?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEachIndexed
            val income = line.amount > 0
            val counter = if (income) REVENUE_ACCOUNT_ID else EXPENSE_ACCOUNT_ID
            ensureAccount(counter, category, if (income) "revenue" else "expense")
            noteCategory(category, income)
            val name = merchantName(line.description)
            writeJournal(
                kind = if (income) "deposit" else "withdrawal",
                date = line.date,
                status = "posted",
                lines = listOf(
                    JournalLine(CASH_ACCOUNT_ID, line.amount, category, note = name),
                    JournalLine(counter, -line.amount, category, note = name),
                ),
                note = name,
            ).onSuccess {
                added++
                seen += it
            }
        }
        val closing = preview.parsed.closingBalance
        val difference = closing?.let { it - moneyComputeState(snapshot(to)).cash }
        var corrected: Long? = null
        if (correctDifference && difference != null && difference != 0L) {
            val income = difference > 0
            val counter = if (income) REVENUE_ACCOUNT_ID else EXPENSE_ACCOUNT_ID
            ensureAccount(counter, "Mutabakat farkı", if (income) "revenue" else "expense")
            writeJournal(
                kind = "adjustment",
                date = to,
                status = "posted",
                lines = listOf(
                    JournalLine(CASH_ACCOUNT_ID, difference, "Mutabakat farkı", note = "Ekstre farkı"),
                    JournalLine(counter, -difference, "Mutabakat farkı", note = "Ekstre farkı"),
                ),
                note = "Ekstre farkı",
            ).onSuccess {
                corrected = difference
                seen += it
            }
        }
        val event = log.append(
            EventType.STATEMENT_RECONCILED,
            buildJsonObject {
                put("id", Ulid.generate())
                put("from", preview.parsed.from.toString())
                put("to", to.toString())
                put("lines", preview.parsed.lines.size)
                put("matched", preview.plan.matched.size)
                put("added", added)
                put("confirmed", confirmed)
                difference?.let { put("difference", it) }
                put("corrected", corrected != null)
                put("at", OffsetDateTime.now().toString())
                putJsonArray("journalIds") { seen.distinct().forEach { add(it) } }
            },
        )
        projector.applyLive(event)
        return Result.success(StatementResult(added, confirmed, corrected))
    }

    fun statements(): Flow<List<StatementEntity>> = db.money().statements()

    /** The journals some statement has seen: the ledger's ✓. */
    suspend fun reconciledIds(): Set<String> = db.money().reconciledIds().toSet()

    // --------------------------------------------------------------- people

    /**
     * Someone money is owed to or by (D-088).
     *
     * A person is an account of the receivable kind — the core has had the
     * kind since the start, and nothing used it. Its balance is what they owe
     * the user when positive and what the user owes them when negative, so
     * one account holds both directions and settling up is a balance of zero.
     *
     * @param planned what scheduled moves will change it by, when they happen
     */
    data class Person(val id: String, val name: String, val balance: Long, val planned: Long)

    enum class PersonMove {
        /** The user lent them money: cash out, they owe it. */
        LENT,
        /** They lent the user money: cash in, the user owes it. */
        BORROWED,
        /** They paid back what they owed. */
        THEY_PAID,
        /** The user paid back what they owed. */
        I_PAID,
    }

    data class PersonLine(
        val journalId: String,
        val date: LocalDate,
        val label: String,
        /** What it did to the balance: positive means they owe more. */
        val delta: Long,
        val status: String,
    )

    suspend fun people(): List<Person> = withContext(Dispatchers.IO) {
        val statuses = db.money().allJournalsOnce().associate { it.id to it.status }
        db.money().accountsOnce()
            .filter { it.id.startsWith(PERSON_PREFIX) }
            .map { account ->
                val entries = db.money().entriesOfAccount(account.id)
                Person(
                    id = account.id,
                    name = account.name,
                    balance = entries.filter { statuses[it.journalId] == "posted" || statuses[it.journalId] == "uncovered" }
                        .sumOf { it.amountSigned },
                    planned = entries.filter { statuses[it.journalId] == "scheduled" || statuses[it.journalId] == "due" }
                        .sumOf { it.amountSigned },
                )
            }
            .sortedWith(compareByDescending<Person> { kotlin.math.abs(it.balance) }.thenBy { it.name })
    }

    suspend fun addPerson(name: String): Result<String> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("İsim boş olamaz"))
        if (people().any { it.name.equals(trimmed, ignoreCase = true) }) {
            return Result.failure(IllegalArgumentException("$trimmed zaten var"))
        }
        val id = PERSON_PREFIX + Ulid.generate()
        ensureAccount(id, trimmed, "receivable")
        return Result.success(id)
    }

    /**
     * Money that moved between the user and [personId], or will: a date after
     * today is a plan, confirmed from the ledger like any other.
     */
    suspend fun personMove(
        personId: String,
        move: PersonMove,
        amount: Long,
        date: LocalDate,
        note: String? = null,
        today: LocalDate = LocalDate.now(),
    ): Result<String> {
        val person = db.money().account(personId)
            ?: return Result.failure(IllegalArgumentException("Kişi bulunamadı"))
        if (amount <= 0) return Result.failure(IllegalArgumentException("Tutar sıfırdan büyük olmalı"))
        ensureAccount(CASH_ACCOUNT_ID, "Nakit", "asset")
        // The person's side: what the move does to what they owe.
        val owed = when (move) {
            PersonMove.LENT, PersonMove.I_PAID -> amount
            PersonMove.BORROWED, PersonMove.THEY_PAID -> -amount
        }
        val label = note?.trim()?.takeIf { it.isNotEmpty() } ?: when (move) {
            PersonMove.LENT -> "${person.name} · borç verildi"
            PersonMove.BORROWED -> "${person.name} · borç alındı"
            PersonMove.THEY_PAID -> "${person.name} · geri ödedi"
            PersonMove.I_PAID -> "${person.name} · geri ödendi"
        }
        return writeJournal(
            kind = "transfer",
            date = date,
            status = if (date > today) "scheduled" else "posted",
            lines = listOf(
                JournalLine(CASH_ACCOUNT_ID, -owed, person.name, note = label),
                JournalLine(personId, owed, person.name, note = label),
            ),
            note = label,
        )
    }

    /**
     * A bill for two (D-088): the user's part is spending, the rest is owed.
     *
     * When the user paid, cash leaves in full and [theirShare] is added to
     * what the person owes; when the person paid, no cash moves at all and
     * the user's part is added to what the user owes them. Either way only
     * the user's part is in the month's spending.
     */
    suspend fun shareBill(
        personId: String,
        total: Long,
        theirShare: Long,
        category: String,
        iPaid: Boolean,
        date: LocalDate,
        note: String? = null,
    ): Result<String> {
        val person = db.money().account(personId)
            ?: return Result.failure(IllegalArgumentException("Kişi bulunamadı"))
        if (total <= 0 || theirShare < 0 || theirShare > total) {
            return Result.failure(IllegalArgumentException("Pay, toplamdan büyük olamaz"))
        }
        val mine = total - theirShare
        ensureAccount(CASH_ACCOUNT_ID, "Nakit", "asset")
        ensureAccount(EXPENSE_ACCOUNT_ID, category, "expense")
        noteCategory(category, income = false)
        val label = note?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (iPaid) "${person.name} ile paylaşıldı · sen ödedin" else "${person.name} ile paylaşıldı · o ödedi"
        val lines = buildList {
            if (iPaid) {
                if (mine > 0) {
                    add(JournalLine(CASH_ACCOUNT_ID, -mine, category, note = label))
                    add(JournalLine(EXPENSE_ACCOUNT_ID, mine, category, note = label))
                }
                if (theirShare > 0) {
                    add(JournalLine(CASH_ACCOUNT_ID, -theirShare, person.name, note = label))
                    add(JournalLine(personId, theirShare, person.name, note = label))
                }
            } else {
                if (mine <= 0) return Result.failure(IllegalArgumentException("Senin payın sıfır"))
                add(JournalLine(EXPENSE_ACCOUNT_ID, mine, category, note = label))
                add(JournalLine(personId, -mine, person.name, note = label))
            }
        }
        return writeJournal(kind = "withdrawal", date = date, status = "posted", lines = lines, note = label)
    }

    /**
     * Let the balance go: what they owed becomes spending, what the user owed
     * becomes income, and the account is square.
     */
    suspend fun settlePerson(personId: String, on: LocalDate = LocalDate.now()): Result<String> {
        val person = people().firstOrNull { it.id == personId }
            ?: return Result.failure(IllegalArgumentException("Kişi bulunamadı"))
        if (person.balance == 0L) return Result.failure(IllegalStateException("Hesap zaten kapalı"))
        val theyOwed = person.balance > 0
        val amount = kotlin.math.abs(person.balance)
        val category = if (theyOwed) "Silinen alacak" else "Silinen borç"
        val other = if (theyOwed) EXPENSE_ACCOUNT_ID else REVENUE_ACCOUNT_ID
        ensureAccount(other, category, if (theyOwed) "expense" else "revenue")
        noteCategory(category, income = !theyOwed)
        val label = "${person.name} · hesap kapatıldı"
        return writeJournal(
            kind = "adjustment",
            date = on,
            status = "posted",
            lines = listOf(
                JournalLine(personId, -person.balance, person.name, note = label),
                JournalLine(other, person.balance, category, note = label),
            ),
            note = label,
        )
    }

    /** Everything that moved a person's balance, newest first. */
    suspend fun personHistory(personId: String): List<PersonLine> = withContext(Dispatchers.IO) {
        val journals = db.money().allJournalsOnce().associateBy { it.id }
        db.money().entriesOfAccount(personId)
            .groupBy { it.journalId }
            .mapNotNull { (journalId, lines) ->
                val journal = journals[journalId] ?: return@mapNotNull null
                if (journal.status == "skipped") return@mapNotNull null
                PersonLine(
                    journalId = journalId,
                    date = LocalDate.parse(journal.date),
                    label = journal.note ?: lines.first().category,
                    delta = lines.sumOf { it.amountSigned },
                    status = journal.status,
                )
            }
            .sortedByDescending { it.date }
    }

    // ------------------------------------------------------------- reserves

    suspend fun setBucket(id: String, name: String, kind: String, pct: Int?, held: Long = 0) {
        val event = log.append(
            EventType.BUCKET_SET,
            buildJsonObject {
                put("id", id)
                put("name", name)
                put("kind", kind)
                pct?.let { put("pct", it) }
                put("held", if (kind == "sinking") 0L else held)
            },
        )
        projector.applyLive(event)
    }

    suspend fun adjustBucket(id: String, delta: Long, reason: String? = null) {
        val event = log.append(
            EventType.BUCKET_ADJUSTED,
            buildJsonObject {
                put("id", id)
                put("delta", delta)
                reason?.let { put("reason", it) }
            },
        )
        projector.applyLive(event)
    }

    /** P9/D11 — create a fund and split its total across the months remaining. */
    suspend fun createSinkingFund(
        bucketId: String,
        name: String,
        total: Long,
        dueDate: LocalDate,
        today: LocalDate = LocalDate.now(),
        /** Paying it starts the next year's fund automatically (D-071). */
        renewsYearly: Boolean = false,
    ): Result<SinkingPlan> {
        val plan = try {
            moneyPlanSinking(total, today.toString(), dueDate.toString())
        } catch (e: CoreException) {
            return Result.failure(IllegalArgumentException(e.message ?: "invalid fund"))
        }
        val id = Ulid.generate()
        val event = log.append(
            EventType.SINKING_CREATED,
            buildJsonObject {
                put("id", id)
                put("bucketId", bucketId)
                put("name", name)
                put("total", total)
                put("months", plan.months.toInt())
                put("dueDate", dueDate.toString())
                put("renewsYearly", renewsYearly)
            },
        )
        projector.applyLive(event)
        return Result.success(plan)
    }

    /** P10/D12 — record one month's instalment. */
    suspend fun accrueSinking(fundId: String): Result<Long> {
        val fund = db.money().fund(fundId)
            ?: return Result.failure(IllegalArgumentException("fund not found"))
        if (fund.status != "open") return Result.failure(IllegalStateException("fund is not open"))
        val plan = SinkingPlan(
            total = fund.total,
            months = fund.months.toUInt(),
            instalment = fund.total / fund.months.coerceAtLeast(1),
            lastInstalment = fund.total - (fund.total / fund.months.coerceAtLeast(1)) * (fund.months - 1),
            schedule = emptyList(),
        )
        val monthsPaid = (fund.monthsPaid + 1).coerceAtMost(fund.months)
        val accrued = moneySinkingAccrued(plan, monthsPaid.toUInt())
        val event = log.append(
            EventType.SINKING_ACCRUED,
            buildJsonObject {
                put("id", fundId)
                put("amount", accrued)
                put("monthsPaid", monthsPaid)
            },
        )
        projector.applyLive(event)
        return Result.success(accrued)
    }

    /** P11/D13 — cancelling refunds the accrual and leaves cash untouched. */
    suspend fun cancelSinking(fundId: String): Result<CancelResult> {
        val fund = db.money().fund(fundId)
            ?: return Result.failure(IllegalArgumentException("fund not found"))
        val result = try {
            moneyCancelSinking(fund.toCore())
        } catch (e: CoreException) {
            return Result.failure(IllegalStateException(e.message ?: "cannot cancel"))
        }
        val event = log.append(
            EventType.SINKING_CANCELLED,
            buildJsonObject {
                put("id", fundId)
                put("status", "cancelled")
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
        return Result.success(result)
    }

    /**
     * Mark a fund paid, and start next year's if it renews (D-071).
     *
     * The successor is created from the **month after** the payment, not from
     * the payment day. October's instalments went to the bill that was just
     * settled; counting October again would give thirteen instalments for a
     * twelve-month year and take the first one out of money already spent.
     *
     * @return the plan of the fund that replaced it, or null when it does not renew
     */
    suspend fun markSinkingPaid(
        fundId: String,
        today: LocalDate = LocalDate.now(),
    ): SinkingPlan? {
        val fund = db.money().fund(fundId)
        val event = log.append(
            EventType.SINKING_PAID,
            buildJsonObject {
                put("id", fundId)
                put("status", "paid")
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)

        if (fund == null || !fund.renewsYearly) return null
        val nextDue = runCatching { LocalDate.parse(fund.dueDate).plusYears(1) }.getOrNull()
            ?: return null
        return createSinkingFund(
            bucketId = fund.bucketId,
            name = fund.name,
            total = fund.total,
            dueDate = nextDue,
            today = today.plusMonths(1),
            renewsYearly = true,
        ).getOrNull()
    }

    // --------------------------------------------------------------- reset

    /** What a ledger reset would remove, counted before anything is written. */
    data class LedgerResetPreview(val journals: Int, val rules: Int, val cash: Long)

    suspend fun ledgerResetPreview(): LedgerResetPreview = withContext(Dispatchers.IO) {
        LedgerResetPreview(
            journals = db.money().allJournalsOnce().size,
            rules = db.money().activeRulesOnce().size,
            cash = moneyComputeState(snapshot()).cash,
        )
    }

    /**
     * Start the ledger again from a known balance (D-074).
     *
     * There is a moment when a ledger stops being worth correcting: it was
     * filled with trial entries while the app was being built, and the real
     * balance is a number the user can read off their bank app. Reconciling
     * that by hand is dozens of adjustments against entries that never meant
     * anything.
     *
     * Every journal is deleted — one event each, so a rebuild from the log
     * lands here — and an opening balance is posted in their place. Recurring
     * rules are cut rather than deleted, because a rule is a statement about
     * the future and the user may want some of them back; cutting leaves them
     * visible and inactive.
     *
     * **`last_materialized` is cleared on the rules that survive.** Without it
     * a rule whose journals were just deleted would never write them again: it
     * remembers how far it got, and that memory now points at rows that no
     * longer exist.
     *
     * @param openingBalance the cash to start from, in kuruş
     * @return how many journals were removed
     */
    suspend fun resetLedger(
        openingBalance: Long,
        today: LocalDate = LocalDate.now(),
        cutRules: Boolean = true,
    ): Int = withContext(Dispatchers.IO) {
        val journals = db.money().allJournalsOnce()
        val event = log.append(
            EventType.LEDGER_RESET,
            buildJsonObject {
                put("at", OffsetDateTime.now().toString())
                put("date", today.toString())
                put("openingBalance", openingBalance)
            },
        )
        projector.applyLive(event)

        for (rule in db.money().activeRulesOnce()) {
            if (cutRules) {
                deactivateRule(rule.id, activeUntil = null)
            } else {
                setRule(
                    id = rule.id,
                    direction = rule.direction,
                    category = rule.category,
                    amount = rule.amount,
                    rrule = rule.rrule,
                    nextOccurrence = today,
                    flexible = rule.flexible,
                    lastMaterialized = null,
                    activeUntil = rule.activeUntil?.let { LocalDate.parse(it) },
                    fxCurrency = rule.fxCurrency,
                    fxAmount = rule.fxAmount,
                    name = rule.name,
                )
            }
        }

        journals.size
    }

    // ----------------------------------------------------------------- card

    /**
     * What the card owes, and when it falls due (D-075).
     *
     * A card purchase is spending that happened — it belongs in the month's
     * report the moment it is made — but it does not touch cash. The money
     * leaves on the statement date, all of it at once, and until then it is
     * owed. Both halves have to be true at the same time, which is exactly what
     * a liability account is for: the expense leg is posted as normal and the
     * funding leg goes to the card instead of to cash.
     */
    data class CardState(val outstanding: Long, val dueDate: LocalDate, val purchases: Int)

    suspend fun cardState(today: LocalDate = LocalDate.now()): CardState =
        withContext(Dispatchers.IO) {
            /*
             * Only what has actually happened.
             *
             * The statement charge this function writes has a card leg of its
             * own — that is what settling the card *will* do. Counting it while
             * it is still scheduled makes the balance zero, which deletes the
             * charge, which makes the balance non-zero again: the screen loops
             * and renders nothing. It is also simply wrong. A scheduled
             * settlement is a forecast; what is owed is what has been spent.
             */
            val statuses = db.money().allJournalsOnce().associate { it.id to it.status }
            val entries = db.money().entriesOfAccount(CARD_ACCOUNT_ID)
                .filter { statuses[it.journalId] == "posted" }
            // The card leg of a purchase is negative, so what is owed is the
            // negated sum. A repayment is positive and brings it down.
            val outstanding = -entries.sumOf { it.amountSigned }
            CardState(
                outstanding = outstanding.coerceAtLeast(0L),
                dueDate = cardDueDate(today),
                purchases = entries.size,
            )
        }

    /**
     * The next settlement date.
     *
     * Day 0 means the last day of the month, which is how a card whose exact
     * day the user does not want to think about is usually described. A day
     * that has already passed this month means the next one is next month.
     */
    private fun cardDueDate(today: LocalDate): LocalDate {
        val day = config.current().cardPaymentDay
        fun dayIn(date: LocalDate): LocalDate =
            if (day <= 0) date.withDayOfMonth(date.lengthOfMonth())
            else date.withDayOfMonth(day.coerceAtMost(date.lengthOfMonth()))
        val thisMonth = dayIn(today)
        return if (thisMonth >= today) thisMonth else dayIn(today.plusMonths(1))
    }

    /**
     * Keep the card's balance on the timeline as a scheduled charge.
     *
     * The same shape as [syncEnvelopes], and written only when the figure has
     * actually moved — this runs inside the money screen's load, and a write on
     * every pass is a write that causes the next pass.
     */
    suspend fun syncCard(today: LocalDate = LocalDate.now()): Long = withContext(Dispatchers.IO) {
        val state = cardState(today)
        val journalId = "card-${state.dueDate}"
        // Any earlier card charge is stale: the balance moved to a new date.
        for (journal in db.money().allJournalsOnce()) {
            if (journal.id.startsWith("card-") && journal.id != journalId &&
                journal.status in NEVER_POSTED
            ) {
                runCatching { deleteJournal(journal.id) }
            }
        }
        if (state.outstanding <= 0L) {
            if (db.money().journal(journalId) != null) deleteJournal(journalId)
            return@withContext 0L
        }
        val existing = db.money().entriesOf(journalId).firstOrNull { it.accountId == CASH_ACCOUNT_ID }
        if (existing != null && -existing.amountSigned == state.outstanding) return@withContext state.outstanding

        ensureAccount(CASH_ACCOUNT_ID, "Nakit", "asset")
        ensureAccount(CARD_ACCOUNT_ID, "Kredi kartı", "liability")
        writeJournal(
            kind = "withdrawal",
            date = state.dueDate,
            status = "scheduled",
            lines = listOf(
                JournalLine(CASH_ACCOUNT_ID, -state.outstanding, "Kredi kartı", note = "Kart ekstresi"),
                JournalLine(CARD_ACCOUNT_ID, state.outstanding, "Kredi kartı", note = "Kart ekstresi"),
            ),
            note = "Kart ekstresi",
            id = journalId,
        )
        state.outstanding
    }

    // ------------------------------------------------------------ envelopes

    /**
     * What an envelope is holding right now, and why (D-073).
     *
     * @param spent what its member categories have actually cost this month
     * @param reserved what is still held against bills that have not arrived
     * @param settled whether every member has been paid this month, which is
     *   what releases the rest
     */
    data class EnvelopeState(
        val envelope: EnvelopeEntity,
        val month: String,
        val spent: Long,
        val reserved: Long,
        val settled: Boolean,
        val paidMembers: Set<String>,
    )

    suspend fun envelopeState(
        envelope: EnvelopeEntity,
        month: String,
    ): EnvelopeState = withContext(Dispatchers.IO) {
        val first = LocalDate.parse("$month-01")
        val last = first.withDayOfMonth(first.lengthOfMonth())
        val members = envelope.memberList
        val spendByCategory = db.money().spendByCategory(first.toString(), last.toString())
            .filter { it.category in members }
            .associate { it.category to it.spent }
        val spent = spendByCategory.values.sum()
        val paid = spendByCategory.filterValues { it > 0 }.keys
        val settled = members.isNotEmpty() && members.all { it in paid }
        EnvelopeState(
            envelope = envelope,
            month = month,
            spent = spent,
            // Every bill that arrives comes out of the envelope, and once they
            // have all arrived nothing is held back — the money is the user's
            // and pretending otherwise hides it.
            reserved = if (settled) 0L else (envelope.monthly - spent).coerceAtLeast(0L),
            settled = settled,
            paidMembers = paid,
        )
    }

    fun envelopes(): Flow<List<EnvelopeEntity>> = db.money().envelopes()

    suspend fun setEnvelope(
        id: String,
        name: String,
        monthly: Long,
        members: List<String>,
    ) {
        val event = log.append(
            EventType.ENVELOPE_SET,
            buildJsonObject {
                put("id", id)
                put("name", name)
                put("monthly", monthly)
                putJsonArray("members") { members.forEach { add(it) } }
                put("active", true)
            },
        )
        projector.applyLive(event)
    }

    suspend fun removeEnvelope(id: String) {
        val event = log.append(EventType.ENVELOPE_REMOVED, buildJsonObject { put("id", id) })
        projector.applyLive(event)
    }

    /**
     * Put each envelope's remainder on the timeline as a scheduled charge.
     *
     * The committed pile (D6) is computed from scheduled outflows, so the only
     * way for an envelope to *be* committed money is to be one. A journal per
     * envelope per month, re-stated whenever the figure changes: a water bill
     * posted today shrinks it this afternoon rather than next month.
     *
     * It is dated the last day of the month because that is the latest the
     * money could still be needed — dating it earlier would make it look
     * overdue for three weeks every month.
     *
     * Removed entirely once every member has been paid, rather than left at
     * zero: a zero row in the committed list is a row that says nothing.
     *
     * @return how many envelope journals now stand
     */
    suspend fun syncEnvelopes(today: LocalDate = LocalDate.now()): Int = withContext(Dispatchers.IO) {
        var standing = 0
        // This month and the next, so the forecast that reaches into next month
        // sees the allowance coming rather than a sudden gap.
        for (offset in 0L..1L) {
            val date = today.plusMonths(offset)
            val month = "%04d-%02d".format(date.year, date.monthValue)
            val dueDate = date.withDayOfMonth(date.lengthOfMonth())
            for (envelope in db.money().envelopesOnce()) {
                val state = envelopeState(envelope, month)
                val journalId = "env-${envelope.id}-$month"
                if (state.reserved <= 0L) {
                    if (db.money().journal(journalId) != null) deleteJournal(journalId)
                    continue
                }
                // Only when the figure has actually moved.
                //
                // The money screen recomputes envelopes as part of loading, and
                // loading is re-triggered whenever the ledger changes. A write
                // on every pass is a write that causes the next pass: the
                // screen never settles and renders nothing at all. Rewriting a
                // journal to the same amount was pointless work even without
                // that.
                val existing = db.money().entriesOf(journalId)
                    .firstOrNull { it.accountId == CASH_ACCOUNT_ID }
                if (existing != null && -existing.amountSigned == state.reserved &&
                    db.money().journal(journalId)?.date == dueDate.toString()
                ) {
                    standing++
                    continue
                }
                ensureAccount(CASH_ACCOUNT_ID, "Nakit", "asset")
                ensureAccount(EXPENSE_ACCOUNT_ID, envelope.name, "expense")
                writeJournal(
                    kind = "withdrawal",
                    date = dueDate,
                    status = "scheduled",
                    lines = listOf(
                        JournalLine(CASH_ACCOUNT_ID, -state.reserved, envelope.name, note = envelope.name),
                        JournalLine(EXPENSE_ACCOUNT_ID, state.reserved, envelope.name, note = envelope.name),
                    ),
                    note = envelope.name,
                    // Flexible: it is an allowance, not a bill with a number on
                    // it, so it is the right thing to propose cutting when the
                    // month will not close.
                    flexible = true,
                    id = journalId,
                )
                standing++
            }
        }
        standing
    }

    // ----------------------------------------------------------------- raid

    /** §4.2 — plan only. Nothing is written until the user confirms. */
    suspend fun planRaid(deficit: Long, today: LocalDate = LocalDate.now()): RaidPlan {
        val snap = snapshot(today)
        val state = moneyComputeState(snap)
        return moneyPlanRaid(snap, deficit, state.horizonEnd)
    }

    /**
     * Write a confirmed raid: the journal, the bucket movements and the debt
     * rows, all under one `raid_id`.
     */
    suspend fun performRaid(
        plan: RaidPlan,
        journalId: String,
        reason: String?,
        on: LocalDate = LocalDate.now(),
    ): Result<String> {
        if (plan.requiresGuaranteeConfirmation && reason.isNullOrBlank()) {
            return Result.failure(
                IllegalArgumentException("raiding the guarantee bucket requires a written reason"),
            )
        }
        val raidId = Ulid.generate()
        val event = log.append(
            EventType.RAID_PERFORMED,
            buildJsonObject {
                put("raidId", raidId)
                put("journalId", journalId)
                put("deficit", plan.deficit)
                put("uncovered", plan.uncovered)
                reason?.let { put("reason", it) }
                put("at", on.toString())
                putJsonArray("steps") {
                    plan.steps.forEach { step ->
                        add(
                            buildJsonObject {
                                put("source", step.source.name.lowercase())
                                put("bucketId", step.bucketId)
                                step.fundId?.let { put("fundId", it) }
                                put("amount", step.amount)
                                put("debtId", Ulid.generate())
                            },
                        )
                    }
                }
            },
        )
        projector.applyLive(event)
        return Result.success(raidId)
    }

    suspend fun repayDebt(debtId: String, amount: Long, on: LocalDate = LocalDate.now()) {
        val event = log.append(
            EventType.DEBT_REPAID,
            buildJsonObject {
                put("debtId", debtId)
                put("amount", amount)
                put("at", on.toString())
            },
        )
        projector.applyLive(event)
    }

    // -------------------------------------------------------------- cascade

    /** D14 — computed for the preview; nothing is written until confirmed. */
    suspend fun previewCascade(income: Long, today: LocalDate = LocalDate.now()): CascadeResult {
        val cfg = config.current()
        val state = state(today)
        val rules = cfg.reserveRules
            .filter { it.kind != "sinking" }
            .map { CascadeRule(bucketId = it.id, name = it.name, pct = it.pct.toUInt()) }
        val instalments = db.money().fundsOnce()
            .filter { it.status == "open" }
            .sumOf { it.total / it.months.coerceAtLeast(1) }
        return moneyIncomeCascade(income, state.debt, rules, cfg.baselineIncomeMinor, instalments)
    }

    /** P15 — apply a confirmed cascade. */
    suspend fun applyCascade(
        result: CascadeResult,
        incomeJournalId: String,
        on: LocalDate = LocalDate.now(),
    ) {
        if (result.debtRepaid > 0) {
            var remaining = result.debtRepaid
            for (d in db.money().debtsOnce().filter { it.repaidAt == null }.sortedBy { it.openedAt }) {
                if (remaining <= 0) break
                val pay = minOf(remaining, d.amount)
                repayDebt(d.id, pay, on)
                remaining -= pay
            }
        }
        for (a in result.allocations) {
            if (a.amount <= 0) continue
            adjustBucket(a.bucketId, a.amount, "income cascade $incomeJournalId")
        }
    }

    suspend fun debtCeiling(): DebtCeiling {
        val cfg = config.current()
        val rules = cfg.reserveRules
            .filter { it.kind != "sinking" }
            .map { CascadeRule(bucketId = it.id, name = it.name, pct = it.pct.toUInt()) }
        val instalments = db.money().fundsOnce()
            .filter { it.status == "open" }
            .sumOf { it.total / it.months.coerceAtLeast(1) }
        val debt = db.money().debtsOnce().filter { it.repaidAt == null }.sumOf { it.amount }
        return moneyDebtCeiling(debt, rules, cfg.baselineIncomeMinor, instalments)
    }

    // ------------------------------------------------------------ sacrifice

    /** P7 — what could be cut to cover a deficit. */
    suspend fun sacrificeProposal(
        deficit: Long,
        today: LocalDate = LocalDate.now(),
    ): List<SacrificeCandidate> {
        val snap = snapshot(today)
        val state = moneyComputeState(snap)
        return moneySacrificeProposal(snap.scheduledOutflows, today.toString(), state.horizonEnd, deficit)
    }

    // ----------------------------------------------------------------- close

    /** P18/D16 — close a month and carry every overrun forward. */
    suspend fun closeMonth(month: String): List<CategoryClose> = withContext(Dispatchers.IO) {
        val from = "$month-01"
        val to = LocalDate.parse(from).withDayOfMonth(LocalDate.parse(from).lengthOfMonth()).toString()
        val spend = db.money().spendByCategory(from, to).associate { it.category to it.spent }
        val limits = db.money().limitsFor(month)
        val closes = limits.map { limit ->
            moneyCloseCategory(limit.category, spend[limit.category] ?: 0L, limit.limit)
        }
        val event = log.append(
            EventType.MONTH_CLOSED,
            buildJsonObject {
                put("month", month)
                put("at", OffsetDateTime.now().toString())
                putJsonArray("categories") {
                    closes.forEach { c ->
                        add(
                            buildJsonObject {
                                put("category", c.category)
                                put("spent", c.spent)
                                put("limit", c.limit)
                                put("overrun", c.overrun)
                                put("nextLimit", c.nextLimit)
                            },
                        )
                    }
                }
            },
        )
        projector.applyLive(event)
        closes
    }

    /**
     * What each category was expected to cost this month, and what it did.
     *
     * The comparison the month-end report makes, available while the month is
     * still running — a budget you can only check after it is over is not a
     * budget, it is a post-mortem. Categories with no limit are listed too,
     * with a limit of zero, because "we never set an expectation for this and
     * it cost 900 ₺" is the most useful row on the page.
     *
     * The category is the grouping, and the note on each entry keeps what the
     * thing actually was: "Atıştırmalık" totals ceviz and çikolata without
     * losing either name.
     */
    data class BudgetLine(
        val category: String,
        val limit: Long,
        val spent: Long,
        /** The daily figure this month's limit came from, when there is one. */
        val daily: Long? = null,
    ) {
        val remaining: Long get() = limit - spent
        val over: Boolean get() = limit > 0 && spent > limit
    }

    suspend fun budgetLines(
        month: String = LocalDate.now().let { "%04d-%02d".format(it.year, it.monthValue) },
    ): List<BudgetLine> = withContext(Dispatchers.IO) {
        val first = LocalDate.parse("$month-01")
        val last = first.withDayOfMonth(first.lengthOfMonth())
        val spend = db.money().spendByCategory(first.toString(), last.toString())
            .associate { it.category to it.spent }
        val limits = db.money().limitsFor(month).associate { it.category to it.limit }
        // A daily budget beats a stored monthly one: it is the figure the user
        // actually maintains, and the month's expectation is derived from the
        // length of the month so February needs no second edit.
        val daily = config.current().dailyBudgets
        val days = first.lengthOfMonth()
        val expenseCategories = db.money().categoriesOnce()
            .filter { it.direction != "in" && !it.archived }
            .map { it.name }
        (expenseCategories + spend.keys + limits.keys + daily.keys).distinct().sorted().map { category ->
            val perDay = daily[category]
            BudgetLine(
                category = category,
                limit = perDay?.let { it * days } ?: limits[category] ?: 0L,
                spent = spend[category] ?: 0L,
                daily = perDay,
            )
        }
    }

    /**
     * Budget a category by the day.
     *
     * Passing zero removes the daily figure and hands the category back to a
     * plain monthly limit.
     */
    suspend fun setDailyBudget(category: String, perDayMinor: Long) {
        val cfg = config.current()
        val updated = if (perDayMinor <= 0) {
            cfg.dailyBudgets - category
        } else {
            cfg.dailyBudgets + (category to perDayMinor)
        }
        config.save(cfg.copy(dailyBudgets = updated))
        noteCategory(category, income = false)
    }

    suspend fun setCategoryLimit(category: String, month: String, limit: Long) {
        val event = log.append(
            EventType.CATEGORY_LIMIT_SET,
            buildJsonObject {
                put("category", category)
                put("month", month)
                put("limit", limit)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * Put the budgets that were written before [setCategoryLimit] reached the
     * log into it, once.
     *
     * Runs before the rebuild on launch, because a rebuild is exactly what
     * would destroy the rows it reads. Closed months are left alone: their
     * figures come from `month_closed`, which is already in the log, and
     * re-emitting them would only say the same thing twice.
     *
     * Guarded by a marker in `meta`, so a second run writes nothing — an
     * un-guarded migration over an append-only log doubles its own work every
     * time the app opens.
     *
     * @return how many events were written.
     */
    suspend fun migrateCategoryLimits(): Int {
        if (db.meta().get(KEY_LIMITS_MIGRATED) == "1") return 0
        val rows = db.money().openLimits().filter { it.limit > 0 }
        for (row in rows) {
            val event = log.append(
                EventType.CATEGORY_LIMIT_SET,
                buildJsonObject {
                    put("category", row.category)
                    put("month", row.month)
                    put("limit", row.limit)
                    put("at", OffsetDateTime.now().toString())
                },
            )
            projector.applyLive(event)
        }
        db.meta().put(MetaEntity(KEY_LIMITS_MIGRATED, "1"))
        return rows.size
    }

    // ------------------------------------------------------------ recurring

    /**
     * P4 — turn active recurring rules into scheduled journals.
     *
     * A scheduled journal is a **template**: it has entries, but its status
     * keeps them out of `cash` (D1) while putting them into `C` (D6). Nothing
     * moves until it is confirmed.
     *
     * Only materialises inside a horizon, and never twice for the same date:
     * `last_materialized` is advanced with each occurrence, so running this on
     * every app open is free after the first.
     *
     * @return how many journals were created.
     */
    suspend fun materialiseRecurring(
        today: LocalDate = LocalDate.now(),
        horizonDays: Long = 60,
    ): Int = withContext(Dispatchers.IO) {
        val through = today.plusDays(horizonDays)
        var created = 0
        pruneStoppedRules(today)

        for (rule in db.money().rulesDueThrough(through.toString())) {
            // A rule with an end date still runs up to and including it.
            val endsOn = rule.activeUntil
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val parsed = RecurrenceRule.parse(rule.rrule) ?: continue
            val amount = rule.amount ?: continue
            val start = runCatching { LocalDate.parse(rule.nextOccurrence) }.getOrNull() ?: continue
            var cursor = start.minusDays(1)

            // Walk forward until the horizon, writing one journal per date.
            while (true) {
                val occurrence = parsed.next(start, cursor) ?: break
                if (occurrence > through) break
                if (endsOn != null && occurrence > endsOn) break
                cursor = occurrence

                val alreadyDone = rule.lastMaterialized
                    ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                if (alreadyDone != null && occurrence <= alreadyDone) continue

                // One journal per rule per occurrence, named after both. The
                // `lastMaterialized` cursor above is an optimisation; this is
                // the guarantee. Without it a projection rebuild, or two
                // screens loading at once, writes the same month's rent twice.
                val journalId = "rec-${rule.id}-$occurrence"
                if (db.money().journal(journalId) != null) continue

                val income = rule.direction == "in"
                ensureAccount(CASH_ACCOUNT_ID, "Nakit", "asset")
                ensureAccount(
                    if (income) REVENUE_ACCOUNT_ID else EXPENSE_ACCOUNT_ID,
                    rule.category,
                    if (income) "revenue" else "expense",
                )
                val signed = if (income) amount else -amount
                val written = writeJournal(
                    kind = if (income) "deposit" else "withdrawal",
                    date = occurrence,
                    status = "scheduled",
                    lines = listOf(
                        JournalLine(CASH_ACCOUNT_ID, signed, rule.category, note = rule.name),
                        JournalLine(
                            if (income) REVENUE_ACCOUNT_ID else EXPENSE_ACCOUNT_ID,
                            -signed,
                            rule.category,
                            note = rule.name,
                        ),
                    ),
                    note = rule.name,
                    flexible = rule.flexible,
                    recurringRuleId = rule.id,
                    id = journalId,
                )
                if (written.isSuccess) created++
            }

            val nextAfter = parsed.next(start, cursor)
            setRule(
                id = rule.id,
                direction = rule.direction,
                category = rule.category,
                amount = rule.amount,
                rrule = rule.rrule,
                nextOccurrence = nextAfter ?: cursor,
                flexible = rule.flexible,
                lastMaterialized = cursor,
                fxCurrency = rule.fxCurrency,
                fxAmount = rule.fxAmount,
                name = rule.name,
            )
        }
        created
    }

    /**
     * Withdraw the charges a stopped rule had already written ahead of itself.
     *
     * Rules are materialised two months out, so a subscription cancelled today
     * has next month's charge sitting on the timeline already. Stopping the
     * rule does not reach it, and the row stays for ever: a payment the user
     * has cancelled, still counted against what they can spend. This is the
     * sweep that takes those away, and it runs at read time so it also clears
     * anything left behind by a cancellation that happened before it existed.
     *
     * Only ever `scheduled` or `due` rows, and only ever ones dated past the
     * rule's last valid day. A skipped occurrence stays — that is the user's
     * own decision on the record, and the row a cancelled subscription leaves
     * behind on purpose. A posted one is history and is never touched.
     */
    suspend fun pruneStoppedRules(today: LocalDate = LocalDate.now()) {
        val cutoffs = db.money().allRulesOnce().mapNotNull { rule ->
            val until = rule.activeUntil?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            when {
                // Ends on a date: everything after that date is stale.
                until != null -> rule.id to until
                // Stopped outright: everything still ahead is stale.
                !rule.active -> rule.id to today
                // Running with no end in sight — nothing to prune.
                else -> null
            }
        }.toMap()
        if (cutoffs.isEmpty()) return

        val stale = db.money().allJournalsOnce().filter { journal ->
            val cutoff = cutoffs[journal.recurringRuleId ?: return@filter false] ?: return@filter false
            journal.status in setOf("scheduled", "due") &&
                runCatching { LocalDate.parse(journal.date) > cutoff }.getOrDefault(false)
        }
        for (journal in stale) deleteJournal(journal.id)
    }

    // ---------------------------------------------------------------- reads

    /**
     * What the committed pile is actually made of.
     *
     * The same rule D6 uses, so the rows add up to the figure above them: every
     * outflow that is neither posted nor skipped, due on or before the end of
     * the horizon. Overdue ones are in it — a bill that was due last week is
     * still a claim on the money, and dropping it would inflate what looks
     * spendable on exactly the day it can least be afforded.
     */
    suspend fun commitmentLines(today: LocalDate = LocalDate.now()): List<CommitmentLine> =
        withContext(Dispatchers.IO) {
            val end = runCatching { LocalDate.parse(state(today).horizonEnd) }.getOrNull()
                ?: return@withContext emptyList()
            val kinds = db.money().accountsOnce().associate { it.id to it.kind }
            db.money().allJournalsOnce()
                .filter { it.status != "posted" && it.status != "skipped" && it.status != "uncovered" }
                .mapNotNull { journal ->
                    val date = runCatching { LocalDate.parse(journal.date) }.getOrNull()
                        ?: return@mapNotNull null
                    val entries = db.money().entriesOf(journal.id)
                    val net = cashDeltaOf(entries, kinds)
                    if (net >= 0) return@mapNotNull null
                    // Beyond the horizon, only the share set aside so far
                    // (D6a) — and a line that says it is a share.
                    var share: Provision? = null
                    if (date > end) {
                        val from = provisionStart(journal) ?: return@mapNotNull null
                        share = provisionOf(-net, from.toString(), date.toString(), today)
                            ?.takeIf { it.counted > 0 } ?: return@mapNotNull null
                    }
                    val label = journal.note?.trim()?.takeIf { it.isNotEmpty() }
                        ?: entries.firstOrNull()?.category
                        ?: journal.kind
                    CommitmentLine(
                        journalId = journal.id,
                        label = share?.let { "$label · ${it.shares}/${it.of} ayrıldı" } ?: label,
                        date = date,
                        amount = share?.counted ?: -net,
                        overdue = date < today,
                        flexible = journal.flexible,
                    )
                }
                .sortedBy { it.date }
        }

    data class CommitmentLine(
        val journalId: String,
        val label: String,
        val date: LocalDate,
        val amount: Long,
        val overdue: Boolean,
        val flexible: Boolean,
    )

    /** Emits whenever the ledger is written to, whoever wrote it. */
    fun ledgerChanges(): Flow<Int> = db.money().journalCount()

    fun journalsBetween(from: LocalDate, to: LocalDate): Flow<List<JournalEntity>> =
        db.money().journalsBetween(from.toString(), to.toString())

    fun buckets(): Flow<List<ReserveBucketEntity>> = db.money().buckets()
    fun funds(): Flow<List<SinkingFundEntity>> = db.money().funds()
    fun debts(): Flow<List<InternalDebtEntity>> = db.money().debts()
    fun openDebtTotal(): Flow<Long> = db.money().openDebtTotal()
    fun accounts(): Flow<List<AccountEntity>> = db.money().accounts()
    fun rules(): Flow<List<RecurringRuleEntity>> = db.money().activeRules()

    suspend fun entriesOf(journalId: String) = db.money().entriesOf(journalId)
    suspend fun overdue(today: LocalDate = LocalDate.now()) = db.money().overdue(today.toString())

    suspend fun ensureAccount(id: String, name: String, kind: String) {
        if (db.money().account(id) != null) return
        val event = log.append(
            EventType.ACCOUNT_CREATED,
            buildJsonObject {
                put("id", id)
                put("name", name)
                put("kind", kind)
            },
        )
        projector.applyLive(event)
    }

    // --------------------------------------------------------- categories

    fun categories(): Flow<List<MoneyCategoryEntity>> = db.money().categories()

    fun allCategories(): Flow<List<MoneyCategoryEntity>> = db.money().allCategories()

    /**
     * Create a category, or move an existing one to a new direction.
     *
     * The name is the key. Renaming is deliberately not offered: entries store
     * the category they were filed under, and an append-only log has no way to
     * rewrite them — so a rename would leave last month's spending filed under a
     * name the picker no longer shows. Archive and create instead.
     */
    suspend fun setCategory(name: String, direction: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val existing = db.money().categoryByName(trimmed)
        val event = log.append(
            EventType.MONEY_CATEGORY_SET,
            buildJsonObject {
                put("name", trimmed)
                put("direction", direction)
                put("useCount", existing?.useCount ?: 0)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    suspend fun archiveCategory(name: String, archived: Boolean = true) {
        val event = log.append(
            EventType.MONEY_CATEGORY_ARCHIVED,
            buildJsonObject {
                put("name", name)
                put("archived", archived)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * Record that a category was used, so the picker orders itself.
     *
     * Also creates it if it is new: a category typed into the field is a
     * category, and making the user declare it somewhere else first is the kind
     * of ceremony that gets things filed under "Diğer".
     */
    suspend fun noteCategory(name: String, income: Boolean) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val existing = db.money().categoryByName(trimmed)
        val direction = when {
            existing == null -> if (income) "in" else "out"
            // Used in both directions now, so it belongs in both lists.
            existing.direction == "in" && !income -> "both"
            existing.direction == "out" && income -> "both"
            else -> existing.direction
        }
        val event = log.append(
            EventType.MONEY_CATEGORY_SET,
            buildJsonObject {
                put("name", trimmed)
                put("direction", direction)
                put("useCount", (existing?.useCount ?: 0) + 1)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * Put a starting set of categories in place, once.
     *
     * Guarded by a marker in the config rather than by the table being empty:
     * a user who archived every default should not get them all back on the
     * next launch. The config is event-sourced, so the marker survives the
     * projection being dropped and replayed.
     */
    suspend fun seedCategories(): Int = withContext(Dispatchers.IO) {
        val cfg = config.load()
        if (cfg.seededCategories) return@withContext 0
        DEFAULT_CATEGORIES.forEach { (name, direction) -> setCategory(name, direction) }
        config.save(config.current().copy(seededCategories = true))
        DEFAULT_CATEGORIES.size
    }

    suspend fun setRule(
        id: String,
        direction: String,
        category: String,
        amount: Long?,
        rrule: String,
        nextOccurrence: LocalDate,
        flexible: Boolean,
        lastMaterialized: LocalDate? = null,
        /** The last date the rule may produce an occurrence on, or null for open-ended. */
        activeUntil: LocalDate? = null,
        /** What the item is priced in, when that is not lira. */
        fxCurrency: String? = null,
        /** The price in [fxCurrency]'s minor unit; [amount] must be its lira value. */
        fxAmount: Long? = null,
        /** The item's own name, when it differs from the category it totals into. */
        name: String? = null,
    ) {
        val event = log.append(
            EventType.RECURRING_RULE_SET,
            buildJsonObject {
                put("id", id)
                put("direction", direction)
                put("category", category)
                amount?.let { put("amount", it) }
                fxCurrency?.let { put("fxCurrency", it) }
                fxAmount?.let { put("fxAmount", it) }
                name?.let { put("name", it) }
                put("rrule", rrule)
                put("nextOccurrence", nextOccurrence.toString())
                put("flexible", flexible)
                lastMaterialized?.let { put("lastMaterialized", it.toString()) }
                activeUntil?.let { put("activeUntil", it.toString()) }
                put("active", true)
            },
        )
        projector.applyLive(event)
    }

    /**
     * The lira value of a price quoted in another currency.
     *
     * [fxAmount] is in the foreign currency's minor unit and [rate] is kuruş
     * per whole unit, so the division by 100 undoes the minor unit — $120,00 at
     * 41,50 ₺ is `12000 * 4150 / 100` = 498000 kuruş.
     */
    fun inLira(fxAmount: Long, rate: Long): Long = fxAmount * rate / 100

    /**
     * Reprice every item billed in [currency] at the new [rate].
     *
     * The dollar figure is what the user agreed to and does not change; the
     * lira figure is a consequence of it and does. Rewriting each rule under
     * its own id keeps the log reading as one item whose lira price moved,
     * rather than a set of items replaced — and occurrences already
     * materialised keep the rate they were materialised at, because that is
     * what was actually paid.
     *
     * @return how many items were repriced
     */
    suspend fun repriceCurrency(currency: String, rate: Long): Int = withContext(Dispatchers.IO) {
        val affected = db.money().activeRulesOnce().filter { it.fxCurrency == currency }
        for (rule in affected) {
            val fx = rule.fxAmount ?: continue
            setRule(
                id = rule.id,
                direction = rule.direction,
                category = rule.category,
                amount = inLira(fx, rate),
                rrule = rule.rrule,
                nextOccurrence = LocalDate.parse(rule.nextOccurrence),
                flexible = rule.flexible,
                lastMaterialized = rule.lastMaterialized?.let { LocalDate.parse(it) },
                activeUntil = rule.activeUntil?.let { LocalDate.parse(it) },
                fxCurrency = currency,
                fxAmount = fx,
                name = rule.name,
            )
        }
        affected.size
    }

    /**
     * P2 — stop a rule from a chosen date, keeping everything it already did.
     *
     * `activeUntil` is inclusive: a subscription cancelled with a last billing
     * date still bills on that date. Passing null stops it immediately, which
     * is the right answer for something that was never going to bill again.
     */
    suspend fun deactivateRule(id: String, activeUntil: LocalDate? = null) {
        val event = log.append(
            EventType.RECURRING_RULE_DEACTIVATED,
            buildJsonObject {
                put("id", id)
                activeUntil?.let { put("activeUntil", it.toString()) }
            },
        )
        projector.applyLive(event)
    }
}

/** The three accounts every simple transaction touches. */
/** Marks the one-shot move of pre-log category limits into the log. */
private const val KEY_LIMITS_MIGRATED = "limits_migrated"

private const val CASH_ACCOUNT_ID = "cash"

/**
 * The credit card, as a liability.
 *
 * Spending on it is spending: it is in the month's report on the day it
 * happens. What it is not is a withdrawal — the cash leaves later, on the
 * statement, and until then this account holds what is owed.
 */
internal const val CARD_ACCOUNT_ID = "card"
private const val EXPENSE_ACCOUNT_ID = "expense"
private const val REVENUE_ACCOUNT_ID = "revenue"

/**
 * A tag as stored: trimmed, without a leading `#`, lower case the Turkish way
 * (İ → i, I → ı), spaces as hyphens — so "#Tatil 2026" and "tatil-2026" are
 * one tag. Null for an empty one.
 */
internal fun normaliseTag(raw: String): String? =
    raw.trim().removePrefix("#").trim()
        .lowercase(java.util.Locale.forLanguageTag("tr"))
        .replace(Regex("\\s+"), "-")
        .takeIf { it.isNotEmpty() }

/** Tags typed as one line: commas, spaces after a `#`, or both. */
internal fun parseTags(line: String): List<String> =
    line.split(',', ';').flatMap { part -> if (part.contains('#')) part.split('#') else listOf(part) }
        .mapNotNull(::normaliseTag)
        .distinct()

/** A person's account id starts with this (D-088). */
internal const val PERSON_PREFIX = "person-"

/**
 * The categories the app starts with.
 *
 * Enough to file a normal month without typing, and short enough to scan. Every
 * one of them can be archived, and anything typed into the field becomes a
 * category of its own.
 */
private val DEFAULT_CATEGORIES = listOf(
    "Market" to "out",
    "Yemek" to "out",
    "Ulaşım" to "out",
    "Fatura" to "out",
    "Abonelik" to "out",
    "Kira" to "out",
    "Sağlık" to "out",
    "Eğitim" to "out",
    "Giyim" to "out",
    "Eğlence" to "out",
    "Maaş" to "in",
    "Burs" to "in",
    "Harçlık" to "in",
    "Serbest iş" to "in",
    "Hediye" to "both",
    "Diğer" to "both",
)

data class JournalLine(
    val accountId: String,
    val amountSigned: Long,
    val category: String,
    val subtype: String? = null,
    val note: String? = null,
)

/** One category's share of a split entry (D-086). */
data class SplitPart(val category: String, val amount: Long)

/**
 * The lines of an entry, one pair per part (D-086).
 *
 * A receipt of 500 ₺ that was 300 of groceries and 200 of cleaning is one
 * journal — one payment, one row on the timeline — with a funding line and a
 * counter line for each part, each pair filed under its own category. The
 * funding lines are what the month's report sums by category, so the pairs
 * are what put 300 under Market and 200 under Temizlik; a single funding line
 * of 500 would file all of it under whichever category it carried.
 *
 * Parts under the same category are merged, and an entry of one part is the
 * ordinary two-line journal.
 */
internal fun splitLines(
    fundingAccount: String,
    counterAccount: String,
    parts: List<SplitPart>,
    income: Boolean,
    note: String?,
): List<JournalLine> {
    val merged = parts.filter { it.amount > 0 }
        .groupBy { it.category.trim() }
        .map { (category, same) -> SplitPart(category, same.sumOf { it.amount }) }
    return merged.flatMap { part ->
        val signed = if (income) part.amount else -part.amount
        listOf(
            JournalLine(fundingAccount, signed, part.category, note = note),
            JournalLine(counterAccount, -signed, part.category, note = note),
        )
    }
}

/**
 * What a journal's parts were, by category — the positive side of it, which
 * for a split entry carries one line per part whichever way the money went.
 */
internal fun partsOf(entries: List<EntryEntity>): List<SplitPart> =
    entries.filter { it.amountSigned > 0 }
        .groupBy { it.category }
        .map { (category, lines) -> SplitPart(category, lines.sumOf { it.amountSigned }) }

/**
 * Map a stored account kind onto the core's enum.
 *
 * An unknown or missing kind is treated as an asset. An account row is written
 * by its own event, and a journal folded before that event arrived would
 * otherwise contribute nothing to `cash` — a figure that is silently too low is
 * worse than one that is briefly too generous, because only the second is
 * noticed.
 */
internal fun accountKindOf(stored: String?): AccountKind = when (stored) {
    "liability" -> AccountKind.LIABILITY
    "receivable" -> AccountKind.RECEIVABLE
    "payable" -> AccountKind.PAYABLE
    "expense" -> AccountKind.EXPENSE
    "revenue" -> AccountKind.REVENUE
    else -> AccountKind.ASSET
}

/**
 * The journal's effect on cash, for the ledger row.
 *
 * Falls back to the negative side when no asset account is involved - a
 * transfer between two non-asset accounts moves no cash, and a journal written
 * before its accounts existed would otherwise vanish from the ledger entirely.
 */
internal fun cashDeltaOf(
    entries: List<EntryEntity>,
    accountKinds: Map<String, String>,
): Long {
    val assetDelta = entries
        .filter { accountKinds[it.accountId] == "asset" }
        .sumOf { it.amountSigned }
    if (assetDelta != 0L) return assetDelta
    // Funded by a card rather than by cash. The row still reads as spending —
    // it was spending — and its sign has to come from the card's own leg, not
    // from "whichever side happens to be negative": that rule reads a reversal
    // as another purchase, because a reversal's expense leg is the negative one.
    val liabilityDelta = entries
        .filter { accountKinds[it.accountId] == "liability" }
        .sumOf { it.amountSigned }
    if (liabilityDelta != 0L) return liabilityDelta
    val negative = entries.filter { it.amountSigned < 0 }.sumOf { it.amountSigned }
    return if (negative != 0L) negative else entries.sumOf { it.amountSigned }
}

/**
 * The statuses of a journal that never reached the ledger.
 *
 * Only these can be withdrawn. The same list is written into the
 * `entries_no_delete` trigger in `TrackerDatabase`, deliberately in two places:
 * the check here is the one that produces a sentence the user can read, and the
 * one in SQL is the one that holds even if this code is wrong.
 */
internal val NEVER_POSTED = setOf("scheduled", "due", "skipped")

/**
 * Rows the app writes and rewrites on its own — the card statement, a bill
 * allowance. Editing one by hand would be undone by the next sync, so the
 * screens do not offer it.
 */
internal fun isSystemJournal(id: String): Boolean = id.startsWith("card-") || id.startsWith("env-")

/**
 * A journal's lines scaled to a new total, every line keeping its account and
 * category.
 *
 * Each side — the lines that add and the lines that take — is scaled on its
 * own and the last line on each side takes the rounding remainder, so both
 * still sum to [newTotal] and the journal still balances. A split journal
 * keeps its proportions. A line that rounds to zero is dropped rather than
 * written: the entries table refuses a zero amount.
 *
 * @return null when the journal has no lines to scale
 */
internal fun rescaleLines(entries: List<EntryEntity>, newTotal: Long): List<JournalLine>? {
    val oldTotal = entries.filter { it.amountSigned > 0 }.sumOf { it.amountSigned }
    if (oldTotal <= 0L || newTotal <= 0L) return null
    val scaled = HashMap<String, Long>()
    for (positive in listOf(true, false)) {
        val side = entries.filter { (it.amountSigned > 0) == positive }
        var left = newTotal
        side.forEachIndexed { index, entry ->
            val part = if (index == side.lastIndex) left else kotlin.math.abs(entry.amountSigned) * newTotal / oldTotal
            left -= part
            scaled[entry.id] = if (positive) part else -part
        }
    }
    return entries.mapNotNull { e ->
        val amount = scaled[e.id] ?: return@mapNotNull null
        if (amount == 0L) null else JournalLine(e.accountId, amount, e.category, e.subtype, e.note)
    }
}

private fun statusOf(wire: String?): JournalStatus = when (wire) {
    "posted" -> JournalStatus.POSTED
    "due" -> JournalStatus.DUE
    "skipped" -> JournalStatus.SKIPPED
    "uncovered" -> JournalStatus.UNCOVERED
    else -> JournalStatus.SCHEDULED
}

private fun ReserveBucketEntity.toCore() = ReserveBucket(
    id = id,
    name = name,
    kind = when (kind) {
        "guarantee" -> BucketKind.GUARANTEE
        "investment" -> BucketKind.INVESTMENT
        else -> BucketKind.SINKING
    },
    pct = pct?.toUInt(),
    held = held,
)

private fun SinkingFundEntity.toCore() = SinkingFund(
    id = id,
    bucketId = bucketId,
    name = name,
    total = total,
    months = months.toUInt(),
    monthsPaid = monthsPaid.toUInt(),
    accrued = accrued,
    dueDate = dueDate,
    status = when (status) {
        "paid" -> SinkingStatus.PAID
        "cancelled" -> SinkingStatus.CANCELLED
        else -> SinkingStatus.OPEN
    },
)

private fun InternalDebtEntity.toCore() = InternalDebt(
    id = id,
    raidId = raidId,
    bucketId = bucketId,
    amount = amount,
    openedAt = openedAt,
    repaidAt = repaidAt,
)
