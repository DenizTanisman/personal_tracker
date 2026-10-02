package com.tanisman.tracker.debug

import android.content.Context
import com.tanisman.tracker.core.MoneyState
import com.tanisman.tracker.data.contracts.BundledPlans
import com.tanisman.tracker.data.contracts.ParseResult
import com.tanisman.tracker.data.contracts.WeekParser
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.LogPaths
import com.tanisman.tracker.data.repo.JournalLine
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.notify.PlanCoverageWatchdog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.RandomAccessFile
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the money test mode can do to the ledger, shared by the adb receiver
 * (scripts/para-test.sh) and the in-app test panel.
 *
 * Debug builds only. Every command goes through [MoneyRepository] — the calls
 * the screens make — so what it writes is ordinary ledger history, folded and
 * shown the way a hand-entered row would be. A test that took a shortcut into
 * the tables would be testing the shortcut.
 *
 * Replies are `ok` or `error=…`, followed by `;key=value` pairs, because the
 * terminal reads them out of an `am broadcast` line.
 */
@Singleton
class MoneyTestActions @Inject constructor(
    @ApplicationContext private val context: Context,
    private val money: MoneyRepository,
    private val plan: PlanRepository,
    private val watchdog: PlanCoverageWatchdog,
    private val db: TrackerDatabase,
    private val projector: Projector,
    private val logPaths: LogPaths,
) {

    // ── The row buttons, by name (scripts/demo/para_senaryolar.py) ──────
    //
    // Each calls the MoneyRepository function the button calls: the buttons
    // in MoneyViewModel are one line each around these, so a scenario that
    // presses them here measures what a tap measures.

    /** The earliest unpaid row whose note or category contains [query]. */
    suspend fun find(query: String, status: Set<String> = setOf("scheduled", "due")): String {
        val kinds = db.money().accountsOnce().associate { it.id to it.kind }
        val journal = db.money().allJournalsOnce()
            .filter { it.status in status }
            .filter { j ->
                j.note?.contains(query, ignoreCase = true) == true ||
                    db.money().entriesOf(j.id).any { it.category.contains(query, ignoreCase = true) }
            }
            .minByOrNull { it.date } ?: return "error=bulunamadı: $query"
        val net = com.tanisman.tracker.data.repo.cashDeltaOf(db.money().entriesOf(journal.id), kinds)
        return "ok;id=${journal.id};due=${journal.date};status=${journal.status};amount=$net;snoozes=${journal.snoozeCount}"
    }

    suspend fun row(action: String, id: String): String = when (action) {
        "confirm" -> money.confirm(id).fold({ "ok" }, { "error=${it.message}" })
        "skip" -> { money.skip(id); "ok" }
        "snooze" -> money.snooze(id).fold({ "ok;new_due=$it" }, { "error=${it.message}" })
        "cancelsub" -> "ok;rule=${money.cancelSubscription(id)}"
        "reverse" -> money.reverse(id).fold({ "ok;reversal=$it" }, { "error=${it.message}" })
        "delete" -> money.deleteJournal(id)?.let { "error=$it" } ?: "ok"
        else -> "error=bilinmeyen işlem: $action"
    }

    /**
     * The row sheets that take a figure: Düzenle, Farklı tutarla, İade
     * (D-083, D-085). [days] is from today; a negative one on `confirmat`
     * lets the rest go instead of planning it.
     */
    suspend fun rowWith(action: String, id: String, amount: Long, days: Long, today: LocalDate): String = when (action) {
        "edit" -> money.editScheduled(id, amount, today.plusDays(days), null).fold({ "ok" }, { "error=${it.message}" })
        "confirmat" -> money.confirmWithAmount(id, amount, today.plusDays(days).takeIf { days >= 0 })
            .fold({ "ok;rest=$it" }, { "error=${it.message}" })
        "refund" -> money.refund(id, amount, today).fold({ "ok;refund=$it" }, { "error=${it.message}" })
        "refundable" -> "ok;refundable=${money.refundable(id)}"
        else -> "error=bilinmeyen işlem: $action"
    }

    /**
     * A split expense paid today (D-086): [parts] is `Kategori:kuruş,…`, the
     * lines the entry sheet writes for it.
     */
    suspend fun split(parts: String, today: LocalDate): String {
        accounts()
        val split = parts.split(',').mapNotNull { p ->
            val (category, amount) = p.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
            com.tanisman.tracker.data.repo.SplitPart(category.trim(), amount.trim().toLongOrNull() ?: return@mapNotNull null)
        }
        if (split.size < 2) return "error=en az iki parça: Kategori:kuruş,Kategori:kuruş"
        val note = "$TAG bölünmüş"
        val id = money.writeJournal(
            kind = "withdrawal",
            date = today,
            status = "posted",
            lines = com.tanisman.tracker.data.repo.splitLines(CASH, EXPENSE, split, income = false, note = note),
            note = note,
        ).getOrElse { return "error=${it.message}" }
        split.forEach { money.noteCategory(it.category, income = false) }
        return "ok;id=$id"
    }

    /** D17 — the forecast the Nakit akışı screen draws, at last month's pace (D-087). */
    suspend fun forecast(days: Int, today: LocalDate): String {
        prepare(today)
        val pace = money.spendingPace(today)
        val f = money.forecast(days, pace, today)
        return "ok;pace=$pace;start=${f.startCash};end=${f.days.last().balance};lowest=${f.lowestBalance}@${f.lowestDate}" +
            ";floor=${f.floor};below=${f.firstBelowFloor ?: "-"}"
    }

    /**
     * Kişiler (D-088): `people` lists them, `person` adds one, `pmove` moves
     * money ([move] lent / borrowed / theypaid / ipaid / settle, [days] from
     * today), `share` splits a bill with them.
     */
    suspend fun people(): String =
        "ok;people=" + money.people().joinToString("~") { "${it.name}:${it.balance}:${it.planned}" }

    suspend fun person(name: String): String = money.addPerson(name).fold({ "ok;id=$it" }, { "error=${it.message}" })

    private suspend fun personId(name: String): String? =
        money.people().firstOrNull { it.name.equals(name, ignoreCase = true) }?.id

    suspend fun personMove(name: String, move: String, amount: Long, days: Long, today: LocalDate): String {
        val id = personId(name) ?: return "error=kişi yok: $name"
        if (move == "settle") return money.settlePerson(id, today).fold({ "ok" }, { "error=${it.message}" })
        val kind = when (move) {
            "lent" -> MoneyRepository.PersonMove.LENT
            "borrowed" -> MoneyRepository.PersonMove.BORROWED
            "theypaid" -> MoneyRepository.PersonMove.THEY_PAID
            "ipaid" -> MoneyRepository.PersonMove.I_PAID
            else -> return "error=bilinmeyen hareket: $move"
        }
        return money.personMove(id, kind, amount, today.plusDays(days), today = today).fold({ "ok;id=$it" }, { "error=${it.message}" })
    }

    suspend fun share(name: String, total: Long, theirs: Long, category: String, iPaid: Boolean, today: LocalDate): String {
        val id = personId(name) ?: return "error=kişi yok: $name"
        return money.shareBill(id, total, theirs, category, iPaid, today).fold({ "ok;id=$it" }, { "error=${it.message}" })
    }

    /**
     * Etiketler ve projeler (D-089): `tag` sets a journal's tags (`id`, `tags`
     * comma-separated), `project` opens one (`name`, `amount` budget),
     * `projects` reports them, `closeproject` closes one (`name` = its tag).
     */
    suspend fun tag(id: String, tags: String): String {
        money.setTags(id, com.tanisman.tracker.data.repo.parseTags(tags))
        return "ok;tags=${money.tagsOf(id).joinToString(",")}"
    }

    suspend fun project(name: String, budget: Long): String =
        money.setProject(name, budget, null).fold({ "ok;tag=$it" }, { "error=${it.message}" })

    suspend fun projects(): String =
        "ok;projects=" + money.projects().first().mapNotNull { money.projectReport(it.tag) }.joinToString("~") { r ->
            "${r.project.tag}:${r.spent}/${r.project.budget}:${r.journals.size}:" + (if (r.project.closedAt != null) "kapalı" else "açık") +
                r.byCategory.joinToString("") { "|${it.first}=${it.second}" }
        }

    suspend fun closeProject(tag: String): String =
        money.closeProject(tag).fold({ "ok;spent=${it.spent};left=${it.left}" }, { "error=${it.message}" })

    /**
     * A bank statement of the last two weeks, written from the ledger into
     * Downloads as `ornek-ekstre.csv` for the Ekstre screen (D-090) — with
     * the differences a real one has:
     *
     * * two shop payments the ledger never heard of (Migros, Getir);
     * * the nearest planned payment, paid today, days before it was due;
     * * one small expense missing, as if it had been paid in cash;
     * * one payment a day late, the way card payments post.
     *
     * The closing balance is the ledger's cash plus all of that, so once the
     * statement is applied the only difference left is the cash payment.
     */
    suspend fun sampleStatement(today: LocalDate): String = sampleCsv(today).let { (csv, summary) ->
        val resolver = context.contentResolver
        val downloads = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        resolver.delete(downloads, "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf("ornek-ekstre.csv"))
        val uri = resolver.insert(
            downloads,
            android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "ornek-ekstre.csv")
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/csv")
            },
        ) ?: return "error=Downloads'a yazılamadı"
        resolver.openOutputStream(uri)?.use { it.write(csv.toByteArray()) }
        "ok;$summary"
    }

    /**
     * The sample statement, applied the way the Ekstre screen applies it with
     * every proposal left on and no correction (D-090).
     */
    suspend fun reconcileSample(today: LocalDate): String {
        val (csv, summary) = sampleCsv(today)
        val preview = money.previewStatement(csv).getOrElse { return "error=${it.message}" }
        val plan = preview.plan
        val result = money.applyStatement(preview, plan.paid.map { true }, preview.guesses, correctDifference = false)
            .getOrElse { return "error=${it.message}" }
        return "ok;$summary;matched=${plan.matched.size};paid=${plan.paid.size};missing=${plan.missing.size}" +
            ";not_on_statement=${plan.notOnStatement.size};guesses=${preview.guesses.joinToString(",")}" +
            ";added=${result.added};confirmed=${result.confirmed};difference=${preview.difference}"
    }

    private suspend fun sampleCsv(today: LocalDate): Pair<String, String> = withContext(Dispatchers.IO) {
        prepare(today)
        val kinds = db.money().accountsOnce().associate { it.id to it.kind }
        data class Row(val date: LocalDate, val text: String, val amount: Long)
        val from = today.minusDays(14)
        val journals = db.money().allJournalsOnce()
        suspend fun cashOf(id: String) = db.money().entriesOf(id).filter { kinds[it.accountId] == "asset" }.sumOf { it.amountSigned }
        val posted = journals
            .filter { (it.status == "posted" || it.status == "uncovered") && LocalDate.parse(it.date) in from..today }
            .map { it to cashOf(it.id) }
            .filter { it.second != 0L }
        val cashOnly = posted.filter { (j, amount) -> amount in -30_000L..-1L && j.recurringRuleId == null }.maxByOrNull { it.first.date }
        val rows = posted.filter { it != cashOnly }.mapIndexed { i, (j, amount) ->
            val label = (j.note ?: db.money().entriesOf(j.id).first().category).uppercase(java.util.Locale.forLanguageTag("tr"))
            val date = LocalDate.parse(j.date).let { if (i == 1 && it < today) it.plusDays(1) else it }
            Row(date, if (amount < 0) "POS HARCAMA $label" else "GELEN EFT $label", amount)
        }.toMutableList()
        rows += Row(today.minusDays(2), "POS HARCAMA MIGROS 4521 ISTANBUL TR", -24_590)
        rows += Row(today.minusDays(1), "GETIR ISTANBUL 88213", -18_250)
        val planned = journals
            .filter { (it.status == "scheduled" || it.status == "due") && !com.tanisman.tracker.data.repo.isSystemJournal(it.id) }
            .filter { LocalDate.parse(it.date) in today..today.plusDays(9) }
            .map { it to cashOf(it.id) }
            .filter { it.second < 0 }
            .minByOrNull { it.first.date }
        planned?.let { (j, amount) -> rows += Row(today, "OTOMATIK ODEME ${(j.note ?: "FATURA").uppercase(java.util.Locale.forLanguageTag("tr"))}", amount) }
        rows.sortBy { it.date }

        val closing = money.state(today).cash - 24_590 - 18_250 + (planned?.second ?: 0L) - (cashOnly?.second ?: 0L)
        var balance = closing
        val balances = rows.indices.reversed().associateWith { i -> balance.also { balance -= rows[i].amount } }
        fun tr(minor: Long): String {
            val abs = kotlin.math.abs(minor)
            val lira = (abs / 100).toString().reversed().chunked(3).joinToString(".").reversed()
            return (if (minor < 0) "-" else "") + lira + "," + "%02d".format(abs % 100)
        }
        val fmt = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")
        val csv = buildString {
            appendLine("Tarih;Açıklama;Tutar;Bakiye")
            rows.forEachIndexed { i, r -> appendLine("${r.date.format(fmt)};${r.text.replace(';', ' ')};${tr(r.amount)};${tr(balances.getValue(i))}") }
        }

        csv to "rows=${rows.size};closing=$closing;cash_only=${cashOnly?.second ?: 0};planned=${planned?.first?.note ?: "-"}"
    }

    /** This month's spending by category, as the budget lines read it. */
    suspend fun budget(today: LocalDate): String =
        "ok;spent=" + money.budgetLines("%04d-%02d".format(today.year, today.monthValue))
            .filter { it.spent != 0L }
            .joinToString("~") { "${it.category}:${it.spent}" }

    /**
     * The monthly ceilings, which is what a rebuild used to erase.
     *
     * Separate from [budget] because that one reports what was spent: the
     * regression D-102 fixed is invisible there — spending comes from journals,
     * which were always in the log, while the ceiling was not.
     */
    suspend fun limits(today: LocalDate): String =
        "ok;limits=" + money.budgetLines("%04d-%02d".format(today.year, today.monthValue))
            .filter { it.limit != 0L }
            .joinToString("~") { "${it.category}:${it.limit}" }

    /** The Ödenmezler list as Para dağılımı shows it. */
    suspend fun lines(today: LocalDate): String =
        "ok;lines=" + money.commitmentLines(today).joinToString("~") { "${it.label}|${it.date}|${it.amount}" }

    /**
     * What the entry sheet decides for an expense of [amount] paid today: the
     * live check, the raid it would offer, and what could be cut.
     */
    suspend fun spendCheck(amount: Long, today: LocalDate): String {
        val check = money.checkSpend(amount, today)
        if (check.accepted) return "ok;accepted=true;viability=${check.viability};daily_after=${check.dailyCapAfter}"
        val plan = money.planRaid(check.deficit, today)
        val cut = money.sacrificeProposal(check.deficit, today)
        return "ok;accepted=false;deficit=${check.deficit};covered=${plan.covered};uncovered=${plan.uncovered}" +
            ";guarantee_confirm=${plan.requiresGuaranteeConfirmation}" +
            ";steps=" + plan.steps.joinToString("~") { "${it.name}:${it.amount}" } +
            ";locked=" + plan.locked.joinToString("~") { "${it.name}:${it.reason}" } +
            ";cut=" + cut.joinToString("~") { "${it.category}:${it.amount}" }
    }

    /**
     * An expense of [amount] today, the way the entry sheet posts it: plainly
     * when it fits, through the raid the deficit sheet offers when it does
     * not — the same writes MoneyViewModel.performRaid makes.
     */
    suspend fun spend(amount: Long, category: String, today: LocalDate, reason: String?, on: LocalDate = today): String {
        accounts()
        val check = money.checkSpend(amount, today)
        val plan = if (check.accepted) null else money.planRaid(check.deficit, today)
        val status = if ((plan?.uncovered ?: 0L) > 0) "uncovered" else "posted"
        val id = money.writeJournal(
            kind = "withdrawal",
            // D-084 — a payment made on an earlier day is dated that day.
            date = on,
            status = status,
            lines = listOf(
                JournalLine(CASH, -amount, category, note = "$TAG $category"),
                JournalLine(EXPENSE, amount, category, note = "$TAG $category"),
            ),
            note = "$TAG $category",
        ).getOrElse { return "error=${it.message}" }
        money.noteCategory(category, income = false)
        if (plan != null) money.performRaid(plan, id, reason, today).onFailure { return "error=${it.message}" }
        return "ok;id=$id;status=$status;covered=${plan?.covered ?: 0};uncovered=${plan?.uncovered ?: 0}"
    }

    suspend fun bucket(id: String, delta: Long): String {
        money.adjustBucket(id, delta, "$TAG elle")
        return "ok"
    }

    suspend fun reserves(): String {
        val buckets = money.buckets().first().joinToString("~") { "${it.name}:${it.held}" }
        val funds = money.funds().first().joinToString("~") {
            "${it.name}:${it.accrued}/${it.total}:${it.monthsPaid}/${it.months}:${it.status}"
        }
        return "ok;buckets=$buckets;funds=$funds"
    }

    suspend fun fund(action: String, name: String): String {
        val fund = money.funds().first().firstOrNull { it.name == name } ?: return "error=fon yok: $name"
        return when (action) {
            "accrue" -> money.accrueSinking(fund.id).fold({ "ok;accrued=$it" }, { "error=${it.message}" })
            "paid" -> { money.markSinkingPaid(fund.id); "ok" }
            else -> "error=bilinmeyen işlem: $action"
        }
    }

    // ── Checkpoint ──────────────────────────────────────────────────────

    /**
     * A point to come back to: how long each log file was, and the date.
     *
     * The log is append-only and the tables are built from it, so everything
     * done after this point — a payment, a skip, a test row, a rule written
     * by the materialiser — is exactly the lines added to the log since. Going
     * back is cutting them off and building the tables again; nothing is
     * deleted and reloaded, and the three months of history stay where they
     * are. The cutting is done by scripts/para-test.sh with the app stopped
     * (see [rebuild]).
     */
    data class Checkpoint(val label: String, val date: LocalDate, val at: String, val sizes: Map<String, Long>)

    private fun checkpointFile() = File(context.filesDir, "para-bridge/checkpoint")

    suspend fun checkpoint(label: String, today: LocalDate = LocalDate.now()): String =
        withContext(Dispatchers.IO) {
            val sizes = logPaths.allLogs().filter { it.exists() }.associate { it.name to lineEnd(it) }
            val file = checkpointFile().apply { parentFile?.mkdirs() }
            file.writeText(
                buildString {
                    appendLine("label=$label")
                    appendLine("date=$today")
                    appendLine("at=${LocalDateTime.now().withNano(0)}")
                    sizes.forEach { (name, size) -> appendLine("log.$name=$size") }
                },
            )
            "ok;checkpoint=$today"
        }

    suspend fun checkpointInfo(): Pair<Checkpoint, Int>? = withContext(Dispatchers.IO) {
        val lines = runCatching { checkpointFile().readLines() }.getOrNull() ?: return@withContext null
        val fields = lines.mapNotNull { line -> line.split("=", limit = 2).takeIf { it.size == 2 } }
            .associate { (k, v) -> k to v }
        val point = Checkpoint(
            label = fields["label"] ?: return@withContext null,
            date = runCatching { LocalDate.parse(fields["date"]) }.getOrNull() ?: return@withContext null,
            at = fields["at"].orEmpty(),
            sizes = fields.filterKeys { it.startsWith("log.") }
                .mapKeys { it.key.removePrefix("log.") }
                .mapValues { it.value.toLongOrNull() ?: 0L },
        )
        // Lines written since: in files that were there, after their old end;
        // in files that were not, all of them.
        val changes = logPaths.allLogs().filter { it.exists() }.sumOf { log ->
            linesAfter(log, point.sizes[log.name] ?: 0L)
        }
        point to changes
    }

    /** The file's length at the end of its last complete line. */
    private fun lineEnd(file: File): Long = RandomAccessFile(file, "r").use { raf ->
        var n = raf.length()
        while (n > 0) {
            raf.seek(n - 1)
            if (raf.read() == '\n'.code) break
            n--
        }
        n
    }

    private fun linesAfter(file: File, offset: Long): Int = RandomAccessFile(file, "r").use { raf ->
        if (offset >= raf.length()) return@use 0
        raf.seek(offset)
        val rest = ByteArray((raf.length() - offset).toInt())
        raf.readFully(rest)
        rest.count { it == '\n'.code.toByte() }
    }

    /**
     * The tables built again from the log. Run by scripts/para-test.sh after
     * it has cut the log back, with the app stopped and no screen open — a
     * rebuild that races a screen's own writes loses them (docs/DEMO.md).
     */
    suspend fun rebuild(): String {
        val report = projector.rebuild()
        return "ok;applied=${report.applied};skipped=${report.skipped}"
    }

    /** Whether the launch-time rebuild has run; see [MoneyTestReceiver]. */
    suspend fun ready(): Boolean = !projector.needsRebuild()

    /** The figures the Para screen shows, for the in-app panel. */
    suspend fun state(today: LocalDate = LocalDate.now()): MoneyState {
        prepare(today)
        return money.state(today)
    }

    /**
     * What the Para screen does before it reads the state, in the same order.
     * Skipping it after a jump of two months leaves the rules unmaterialised,
     * and the figures here would disagree with the screen about which salary
     * closes the horizon.
     */
    private suspend fun prepare(today: LocalDate) {
        money.materialiseRecurring(today)
        runCatching { money.syncEnvelopes(today) }
        runCatching { money.syncCard(today) }
    }

    suspend fun figures(today: LocalDate): String {
        val s = state(today)
        return listOf(
            "date=$today",
            "cash=${s.cash}",
            "commitments=${s.commitments}",
            "reserves=${s.reservesHeld}",
            "headroom=${s.headroom}",
            "daily=${s.dailyCap}",
            "horizon_end=${s.horizonEnd}",
            "horizon_days=${s.horizonDays}",
            "open_ended=${s.horizonOpenEnded}",
            "debt=${s.debt}",
        ).joinToString(";") + (checkpointInfo()?.let { (point, changes) ->
            ";checkpoint=${point.label}|${point.date}|$changes"
        } ?: "")
    }

    /**
     * What the projection holds, grouped by the prefix of the journal id —
     * `hist`, `rec`, `opening` — with the cash each group moves. For telling a
     * row that never arrived from one that arrived and is not counted.
     */
    suspend fun check(): String {
        val journals = db.money().allJournalsOnce().associateBy { it.id }
        val entries = db.money().allEntries()
        val groups = entries.filter { it.accountId == CASH }.groupBy { it.journalId.substringBefore('-') }
        val categories = db.money().categoriesOnce()
        return "ok;journals=${journals.size};entries=${entries.size};" +
            "categories=${categories.size}(archived=${categories.count { it.archived }});" + groups.entries.joinToString(";") { (prefix, rows) ->
            val statuses = rows.mapNotNull { journals[it.journalId]?.status }.groupingBy { it }.eachCount()
            "$prefix=${rows.size}x${rows.sumOf { it.amountSigned }}$statuses"
        } + ";ids=" + journals.keys.filter { it.startsWith("hist-") }.sorted().joinToString(",")
    }

    /** Ana para up or down: cash that arrives or leaves, marked as a test. */
    suspend fun cash(amount: Long, today: LocalDate): String {
        if (amount == 0L) return "error=tutar 0"
        accounts()
        val income = amount > 0
        val note = "$TAG Ana para ${if (income) "+" else "−"}"
        money.writeJournal(
            kind = if (income) "deposit" else "withdrawal",
            date = today,
            status = "posted",
            lines = listOf(
                JournalLine(CASH, amount, CATEGORY, note = note),
                JournalLine(if (income) REVENUE else EXPENSE, -amount, CATEGORY, note = note),
            ),
            note = note,
        ).getOrElse { return "error=${it.message}" }
        money.noteCategory(CATEGORY, income)
        return "ok"
    }

    /** Ödenmezler up: a payment that is owed on [on] and not yet made. */
    suspend fun commit(amount: Long, on: LocalDate, name: String): String {
        if (amount <= 0L) return "error=tutar pozitif olmalı"
        accounts()
        val note = "$TAG $name"
        money.writeJournal(
            kind = "withdrawal",
            date = on,
            status = "scheduled",
            lines = listOf(
                JournalLine(CASH, -amount, CATEGORY, note = note),
                JournalLine(EXPENSE, amount, CATEGORY, note = note),
            ),
            note = note,
        ).getOrElse { return "error=${it.message}" }
        money.noteCategory(CATEGORY, income = false)
        return "ok"
    }

    /**
     * Ödenmezler down: the test payments that have not been made, newest first.
     * Paid ones stay — they are history, and history is undone by a reversal
     * the app offers on the row itself.
     */
    suspend fun uncommit(all: Boolean): String {
        val open = money.taggedJournals(TAG)
            .filter { it.status == "scheduled" || it.status == "due" }
            .sortedByDescending { it.id }
        if (open.isEmpty()) return "error=kaldırılacak test ödenmezi yok"
        val doomed = if (all) open else open.take(1)
        doomed.forEach { money.deleteJournal(it.id)?.let { reason -> return "error=$reason" } }
        return "ok;removed=${doomed.size}"
    }

    /**
     * The semester that ships in the APK, the way "Tüm dönemi yükle" loads it:
     * every week parsed before any is written.
     *
     * Not for the money tests themselves. Without a plan, CMD-001 announces
     * "Programsız kalma" on every move of the date — a notification with no
     * off switch, by design — and it lands on top of the test bar.
     *
     * @return how many weeks were loaded
     */
    private suspend fun semester(): Int {
        val bundled = BundledPlans.all(context)
        val weeks = bundled.mapNotNull { entry ->
            val text = BundledPlans.read(context, entry) ?: return@mapNotNull null
            (WeekParser.parse(text) as? ParseResult.Ok)?.value
        }
        if (weeks.isEmpty() || weeks.size != bundled.size) return 0
        weeks.forEach { plan.loadWeek(it).getOrThrow() }
        runCatching { watchdog.refresh() }
        return weeks.size
    }

    /**
     * The starting ledger for the tests in docs/PARA_TEST.md, relative to today
     * so a reset on any day gives the same shape:
     *
     * - three months of history behind today — the fixed items' past months,
     *   bills, a season of everyday spending and one large purchase — opening
     *   on a balance chosen so that today's cash is exactly 20.000 ₺
     * - salary on day +10, which closes the horizon
     * - rent (+4), phone (+7) and Netflix (+2) inside it; Spotify (+15) after it
     * - a 9.000 ₺ one-off 90 days out — outside every horizon until it is near
     * - a 6.000 ₺ savings target 90 days out, the app's way of building up
     *   towards a payment month by month
     *
     * The history comes from a fixed seed, so a reset gives the same rows and
     * the figures in the doc stay true.
     */
    suspend fun scenario(today: LocalDate): String {
        val weeks = semester()
        val from = today.minusMonths(3)
        val past = history(from, today)
        // Today's cash is the point of reference for every test, so the
        // opening balance is whatever makes three months of history land on it.
        val opening = TODAY_CASH - past.sumOf { it.signed }
        if (opening <= 0) return "error=geçmiş bugünkü nakdi aşıyor (açılış ${opening / 100} ₺)"
        money.resetLedger(openingBalance = opening, today = from)
        accounts()

        for ((index, row) in past.withIndex()) {
            val income = row.signed > 0
            money.writeJournal(
                kind = if (income) "deposit" else "withdrawal",
                date = row.date,
                status = "posted",
                lines = listOf(
                    JournalLine(CASH, row.signed, row.category, note = row.note),
                    JournalLine(if (income) REVENUE else EXPENSE, -row.signed, row.category, note = row.note),
                ),
                note = row.note,
                recurringRuleId = row.ruleId,
                // Stable ids: a second reset without a reinstall upserts rather
                // than doubling the history.
                id = "hist-${row.date}-$index",
            ).getOrElse { return "error=${it.message}" }
        }
        for ((category, rows) in past.groupBy { it.category }) {
            money.noteCategory(category, income = rows.first().signed > 0)
        }

        // This month's expectation for the everyday categories: what the three
        // months before it averaged, so "beklenen / gerçekleşen" has a figure.
        val month = "%04d-%02d".format(today.year, today.monthValue)
        for (category in listOf("Market", "Yemek", "Ulaşım")) {
            val spent = -past.filter { it.category == category }.sumOf { it.signed }
            money.setCategoryLimit(category, month, (spent / 3 / 100_00) * 100_00)
        }

        for (item in FIXED) monthly(item, today)
        money.materialiseRecurring(today)

        money.writeJournal(
            kind = "withdrawal",
            date = today.plusDays(90),
            status = "scheduled",
            lines = listOf(
                JournalLine(CASH, -9_000_00, "Sigorta", note = "Yıllık sigorta"),
                JournalLine(EXPENSE, 9_000_00, "Sigorta", note = "Yıllık sigorta"),
            ),
            note = "Yıllık sigorta",
        )
        money.noteCategory("Sigorta", income = false)

        // The reserves config.json declares, which Para dağılımı creates the
        // first time it opens — here from the start, so a raid has somewhere
        // to look before anyone has visited that screen.
        money.setBucket("gua", "Garanti", "guarantee", 10)
        money.setBucket("inv", "Yatırım", "investment", 15)
        money.setBucket(SINKING_BUCKET, "Birikimler", "sinking", null)
        money.createSinkingFund(SINKING_BUCKET, "Tatil", 6_000_00, today.plusDays(90), today)
        // What "Değişiklikleri geri al" goes back to until another is taken.
        checkpoint("Başlangıç", today)
        return "ok;history_from=$from;history_count=${past.size};opening=$opening;weeks=$weeks"
    }

    /** One posted row of the history. [signed] is the cash side: + in, − out. */
    private data class Past(
        val date: LocalDate,
        val category: String,
        val note: String,
        val signed: Long,
        val ruleId: String? = null,
    )

    /**
     * Three months as a person on this salary might have lived them: the fixed
     * items on their days, bills that differ month to month, and everyday
     * spending drawn from a fixed seed. Every draw happens whether or not it
     * produces a row, so the sequence — and every amount — is the same for any
     * start date of the same length.
     */
    private fun history(from: LocalDate, today: LocalDate): List<Past> {
        val random = java.util.Random(SEED)
        fun between(min: Long, max: Long): Long {
            val raw = min + (random.nextDouble() * (max - min)).toLong()
            return raw - raw % 5 // receipts end in 0 or 5 kuruş
        }
        val rows = mutableListOf<Past>()

        for (item in FIXED) {
            val next = firstOn(today.plusDays(item.inDays))
            var k = 1L
            while (true) {
                val day = next.minusMonths(k++)
                if (day < from) break
                if (day < today) {
                    val signed = if (item.direction == "in") item.amount else -item.amount
                    rows += Past(day, item.category, item.name, signed, item.id)
                }
            }
        }

        var day = from
        var index = 0
        while (day < today) {
            for (spend in EVERYDAY) {
                val hit = random.nextDouble() < spend.perDay
                val amount = between(spend.min, spend.max)
                val where = spend.places[random.nextInt(spend.places.size)]
                if (hit) rows += Past(day, spend.category, where, -amount)
            }
            // A transit card topped up once a week.
            val topUp = between(300_00, 500_00)
            if (index % 7 == 1) rows += Past(day, "Ulaşım", "İstanbulkart", -topUp)
            // Bills that are never the same twice, which is what a fixed item
            // cannot model and Fatura zarfı exists for.
            val power = between(620_00, 1_150_00)
            val water = between(210_00, 360_00)
            if (day.dayOfMonth == 12) rows += Past(day, "Fatura", "Elektrik", -power)
            if (day.dayOfMonth == 18) rows += Past(day, "Fatura", "Su", -water)
            if (index == 38) rows += Past(day, "Alışveriş", "Laptop", -14_999_00)
            day = day.plusDays(1)
            index++
        }
        return rows.sortedBy { it.date }
    }

    private data class Fixed(
        val id: String,
        val direction: String,
        val category: String,
        val name: String,
        val amount: Long,
        /** Days from today to the next occurrence. */
        val inDays: Long,
    )

    private data class Everyday(
        val category: String,
        val places: List<String>,
        val perDay: Double,
        val min: Long,
        val max: Long,
    )

    /**
     * A monthly fixed item, the way Sabit kalemler creates one: a rule and its
     * category, with the occurrences left to the materialiser.
     */
    private suspend fun monthly(item: Fixed, today: LocalDate) {
        val on = firstOn(today.plusDays(item.inDays))
        money.setRule(
            id = item.id,
            direction = item.direction,
            category = item.category,
            amount = item.amount,
            rrule = "FREQ=MONTHLY;BYMONTHDAY=${on.dayOfMonth}",
            nextOccurrence = on,
            flexible = item.category == "Abonelik",
            name = item.name.takeIf { it != item.category },
        )
        money.noteCategory(item.category, income = item.direction == "in")
    }

    /**
     * Day 29–31 does not exist every month. Moving forward to the 1st rather
     * than back to the 28th keeps the first occurrence from landing in the past
     * when the scenario starts at the end of a month.
     */
    private fun firstOn(day: LocalDate): LocalDate =
        if (day.dayOfMonth > 28) day.plusMonths(1).withDayOfMonth(1) else day

    private suspend fun accounts() {
        money.ensureAccount(CASH, "Nakit", "asset")
        money.ensureAccount(EXPENSE, "Gider", "expense")
        money.ensureAccount(REVENUE, "Gelir", "revenue")
    }

    private companion object {
        const val TODAY_CASH = 20_000_00L
        const val SEED = 20260921L

        val FIXED = listOf(
            Fixed("test-maas", "in", "Maaş", "Maaş", 32_000_00, 10),
            Fixed("test-kira", "out", "Kira", "Kira", 12_000_00, 4),
            Fixed("test-telefon", "out", "Fatura", "Telefon", 450_00, 7),
            Fixed("test-netflix", "out", "Abonelik", "Netflix", 149_99, 2),
            Fixed("test-spotify", "out", "Abonelik", "Spotify", 59_99, 15),
        )

        val EVERYDAY = listOf(
            Everyday("Market", listOf("Migros", "A101", "BİM", "Şok", "Getir Büyük"), 0.32, 120_00, 850_00),
            Everyday("Yemek", listOf("Yemeksepeti", "Simit Sarayı", "Burger King", "Dürümcü", "Pideci"), 0.22, 95_00, 420_00),
            Everyday("Yemek", listOf("Kahve Dünyası", "Starbucks", "Espresso Lab"), 0.18, 65_00, 155_00),
            Everyday("Ulaşım", listOf("BiTaksi", "Uber"), 0.05, 160_00, 420_00),
            Everyday("Sağlık", listOf("Eczane"), 0.03, 90_00, 650_00),
            Everyday("Giyim", listOf("LC Waikiki", "Koton", "Decathlon"), 0.025, 450_00, 2_400_00),
            Everyday("Eğlence", listOf("Cinemaximum", "Biletix", "Steam"), 0.035, 150_00, 900_00),
            Everyday("Eğitim", listOf("D&R", "Udemy"), 0.02, 120_00, 750_00),
        )

        const val TAG = "[test]"
        const val CATEGORY = "Test"
        const val CASH = "cash"
        const val EXPENSE = "expense"
        const val REVENUE = "revenue"
        const val SINKING_BUCKET = "snk"
    }
}
