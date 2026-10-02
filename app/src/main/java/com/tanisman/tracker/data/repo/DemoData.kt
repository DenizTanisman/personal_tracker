package com.tanisman.tracker.data.repo

import com.tanisman.tracker.data.db.entity.RecurringRuleEntity
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A few realistic rows to try the app against.
 *
 * Everything here goes through the ordinary repository calls and the ordinary
 * event log — nothing is written straight into the projection. That matters:
 * demo data that took a shortcut would exercise a path the real app never
 * takes, and would prove nothing about the paths it does.
 *
 * Every row is tagged so it can all be taken away again. Trying the app should
 * not mean living with the leftovers.
 */
@Singleton
class DemoData @Inject constructor(
    private val money: MoneyRepository,
    private val items: ItemRepository,
) {
    /**
     * What each sample is for, so the result can be read back as a checklist
     * rather than as a pile of rows.
     */
    data class Seeded(val label: String, val detail: String)

    suspend fun seed(today: LocalDate = LocalDate.now()): List<Seeded> {
        // Adding twice should not mean having twice. Everything tagged goes
        // first, so the button is idempotent rather than cumulative.
        remove()
        val out = mutableListOf<Seeded>()
        money.ensureAccount(CASH, "Nakit", "asset")
        money.ensureAccount(EXPENSE, "Gider", "expense")
        money.ensureAccount(REVENUE, "Gelir", "revenue")

        // 1. A subscription renewing in three days — the day the warnings start.
        val renews = today.plusDays(3)
        subscription(
            id = "${RULE_PREFIX}netflix",
            category = "Abonelik",
            note = "$TAG Netflix",
            amount = 149_99,
            on = renews,
        )
        out += Seeded(
            "Abonelik · Netflix",
            "${renews.dayOfMonth}.${renews.monthValue} · bugünden itibaren 6 uyarı",
        )

        // 2. A subscription renewing in ten days, so the warnings are still
        //    silent — the contrast is the point.
        val later = today.plusDays(10)
        subscription("${RULE_PREFIX}spotify", "Abonelik", "$TAG Spotify", 59_99, later)
        out += Seeded(
            "Abonelik · Spotify",
            "${later.dayOfMonth}.${later.monthValue} · henüz uyarı yok",
        )

        // 3. A subscription renewing *today*, which is the only way to see the
        //    decision itself: "İptal <ad>" sits on the day it renews, and a
        //    sample that renews next week shows the warnings but never the
        //    thing they are warning about.
        subscription(
            id = "${RULE_PREFIX}youtube",
            category = "Abonelik",
            note = "$TAG YouTube Premium",
            amount = 79_99,
            on = today,
        )
        out += Seeded(
            "Abonelik · YouTube Premium",
            "bugün · programda \"İptal\" kararı çıkar",
        )

        // 4. An income five days out. This is what closes the horizon: the daily
        //    cap divides by the days until it, not by the days left in the month.
        val payday = today.plusDays(5)
        scheduled("Maaş", "$TAG Maaş", 32_000_00, payday, income = true)
        out += Seeded("Gelir · Maaş", "${payday.dayOfMonth}.${payday.monthValue} · ufku kapatır")

        // 5. A bounded recurring income — the eight-month scholarship.
        money.setRule(
            id = "${RULE_PREFIX}burs",
            direction = "in",
            category = "Burs",
            amount = 3_500_00,
            rrule = "FREQ=MONTHLY;BYMONTHDAY=${today.dayOfMonth}",
            nextOccurrence = today.plusMonths(1),
            flexible = false,
            activeUntil = today.plusMonths(8),
        )
        out += Seeded("Gelir · Burs", "8 ay sürer, sonra kendiliğinden durur")

        // 6. An ordinary bill, so there is something to try Ödendi / Ertele /
        //    Atla on that is not a subscription.
        val bill = today.plusDays(2)
        scheduled("Fatura", "$TAG Elektrik", 780_00, bill, income = false)
        out += Seeded("Gider · Elektrik", "${bill.dayOfMonth}.${bill.monthValue} · Ödendi/Ertele/Atla")

        // 7. Two captures already filed, so the inbox has folders with
        //    something in them and the wheel has categories with a use count.
        items.capture(
            kind = "note",
            url = null,
            why = "$TAG Transformer mimarisi tekrar",
            source = SOURCE_MANUAL,
            note = "Attention bloklarını yeniden çiz.",
            topic = "yazilim",
            priority = Priority.HIGH,
            expiry = today.plusDays(7),
            outcome = Outcome.TASK,
        )
        items.capture(
            kind = "note",
            url = null,
            why = "$TAG Sınav deneme analizi",
            source = SOURCE_MANUAL,
            note = "Yanlışları konu bazında ayır.",
            topic = "deneme",
            priority = Priority.MEDIUM,
            outcome = Outcome.REFERENCE,
        )
        out += Seeded("Kutu · 2 kalem", "Kararları verilmiş — hiçbiri beklemede değil")

        return out
    }

    /**
     * Take every sample back out.
     *
     * Two things have to go, not one. The rows the seeder wrote carry the tag
     * and are easy to find; the rows their *rules* have since materialised —
     * next month's Netflix, October's scholarship — carry no tag at all, and
     * leaving them is how "Kaldır" ends up with samples still on the timeline a
     * month out. They are found by the rule id instead, which is why the demo
     * rules are named rather than generated.
     *
     * A sample that was actually paid is reversed rather than deleted: by then
     * it is ledger history, and history is corrected with a reversing journal.
     * The pair nets to zero, so trying "+1 ay" costs nothing in the end.
     *
     * @return how many rows were taken out
     */
    suspend fun remove(): Int {
        var removed = 0
        val doomed = (money.taggedJournals(TAG) + money.journalsOfRulePrefix(RULE_PREFIX))
            .distinctBy { it.id }
        // Rules first: stopping them before the occurrences go means nothing
        // re-materialises between the two loops. Found by their own id rather
        // than through the doomed journals, because a rule that has not been
        // materialised yet — the scholarship, seeded a month before its first
        // payment — owns no journal to be found through.
        for (rule in money.allRules()) {
            if (rule.active && isSample(rule)) money.deactivateRule(rule.id)
        }
        for (journal in doomed) {
            if (journal.status == "posted" || journal.status == "uncovered") {
                // A sample that was actually paid — someone tried "+1 ay" — is
                // ledger history now, and history is undone by a reversing
                // journal, never by a delete. The pair nets to zero, so the
                // money is right and the audit trail says what happened.
                if (money.reverse(journal.id).isSuccess) removed++
            } else if (money.deleteJournal(journal.id) == null) {
                removed++
            }
        }
        // A stopped rule can still have written next month's charge before it
        // was stopped. This is the sweep that takes those with it.
        money.pruneStoppedRules()
        for (item in items.taggedItems(TAG)) {
            items.delete(item.id)
            removed++
        }
        return removed
    }

    /**
     * Is this rule one of ours?
     *
     * Normally the id says so. The fallback is for samples seeded before the
     * rules were named, which carry a generated id and would otherwise go on
     * charging the user for a Netflix they never had: those are recognised by
     * exactly what the seeder writes — direction, category and amount together
     * — which is specific enough that nothing entered by hand collides with it.
     */
    private fun isSample(rule: RecurringRuleEntity): Boolean =
        rule.id.startsWith(RULE_PREFIX) ||
            Triple(rule.direction, rule.category, rule.amount) in SAMPLE_RULES

    /** A monthly charge, plus the occurrence that sits on the calendar. */
    private suspend fun subscription(
        id: String,
        category: String,
        note: String,
        amount: Long,
        on: LocalDate,
    ) {
        val ruleId = id
        money.setRule(
            id = ruleId,
            direction = "out",
            category = category,
            amount = amount,
            rrule = "FREQ=MONTHLY;BYMONTHDAY=${on.dayOfMonth}",
            // The month *after* the occurrence written below. Pointing the rule
            // at the same date produces the charge twice: once here, and again
            // the next time the rule is materialised — which is what put two
            // Netflix rows on the same day the first time this ran.
            nextOccurrence = on.plusMonths(1),
            flexible = true,
        )
        // The occurrence has to carry the rule id: that is what makes the row
        // offer "Aboneliği iptal et", and what the warnings are keyed on.
        money.writeJournal(
            kind = "withdrawal",
            date = on,
            status = "scheduled",
            lines = listOf(
                JournalLine(CASH, -amount, category, note = note),
                JournalLine(EXPENSE, amount, category, note = note),
            ),
            note = note,
            flexible = true,
            recurringRuleId = ruleId,
        )
        money.noteCategory(category, income = false)
    }

    private suspend fun scheduled(
        category: String,
        note: String,
        amount: Long,
        on: LocalDate,
        income: Boolean,
    ) {
        val signed = if (income) amount else -amount
        money.writeJournal(
            kind = if (income) "deposit" else "withdrawal",
            date = on,
            status = "scheduled",
            lines = listOf(
                JournalLine(CASH, signed, category, note = note),
                JournalLine(if (income) REVENUE else EXPENSE, -signed, category, note = note),
            ),
            note = note,
            flexible = false,
        )
        money.noteCategory(category, income)
    }

    companion object {
        /**
         * Prefixed on every note so the samples can be found and removed.
         *
         * A visible marker rather than a hidden flag: if a row shows up in a
         * month's spending, the user should be able to see at a glance that it
         * was a sample and not something they forgot about.
         */
        const val TAG = "[örnek]"

        /**
         * Demo rules are named, not generated.
         *
         * A ULID would make every seeding a new rule and every removal a
         * guess. A fixed id means seeding twice replaces the rule rather than
         * adding a second one, and removal can find both the rule and
         * everything it has materialised by prefix alone.
         */
        const val RULE_PREFIX = "demo-"

        /** The (direction, category, amount) of every rule [seed] writes. */
        private val SAMPLE_RULES = setOf(
            Triple("out", "Abonelik", 149_99L),
            Triple("out", "Abonelik", 59_99L),
            Triple("out", "Abonelik", 79_99L),
            Triple("in", "Burs", 3_500_00L),
        )

        private const val CASH = "cash"
        private const val EXPENSE = "expense"
        private const val REVENUE = "revenue"
    }
}
