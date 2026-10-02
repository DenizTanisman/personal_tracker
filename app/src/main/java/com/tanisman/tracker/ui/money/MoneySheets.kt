package com.tanisman.tracker.ui.money

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tanisman.tracker.core.RaidSource
import com.tanisman.tracker.core.SpendCheck
import com.tanisman.tracker.data.repo.SplitPart
import com.tanisman.tracker.data.repo.parseTags
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate

/**
 * How long a repeating entry goes on for.
 *
 * A scholarship runs for eight months and then stops; rent runs until something
 * changes. Both are "her ay tekrarla", and an app that only models the second
 * makes the user remember to switch the first one off — which is exactly the
 * kind of thing nobody remembers, and it quietly corrupts every forecast after
 * the money stopped arriving.
 */
data class RepeatSpan(val months: Int?) {
    val indefinite: Boolean get() = months == null
}

/** A part of a split entry as it is being typed (D-086). */
private data class PartDraft(val category: String = "", val amountText: String = "") {
    val amount: Long? get() = Money.parse(amountText)?.takeIf { it > 0 }
}

/**
 * A transaction (P3, P6).
 *
 * The amount first and largest, the category under it, then one question —
 * when — and everything else folded under "Daha fazla" (D-091). Most entries
 * are a coffee: an amount, a category, Kaydet. The form used to show every
 * option it had to every one of them.
 *
 * The spendability line updates as the amount is typed. It is not a validation
 * message that appears when you get it wrong — it is a running answer to "can
 * I afford this", which is a different and much more useful thing.
 */
@Composable
fun TransactionSheet(
    spendCheck: SpendCheck?,
    blockers: List<com.tanisman.tracker.data.repo.MoneyRepository.Commitment> = emptyList(),
    /**
     * The picker's contents per direction. Two lists rather than one filtered
     * outside, because the sheet owns the gider/gelir toggle.
     */
    expenseCategories: List<String> = emptyList(),
    incomeCategories: List<String> = emptyList(),
    onCreateCategory: (String) -> Unit = {},
    /** The amount typed, and the due date when it is scheduled ahead. */
    onAmountChanged: (Long?, LocalDate?) -> Unit,
    onDismiss: () -> Unit,
    onSubmit: (
        amountMinor: Long,
        category: String,
        income: Boolean,
        date: LocalDate,
        note: String?,
        scheduled: Boolean,
        flexible: Boolean,
        recurring: Boolean,
        repeatMonths: Int?,
        onCard: Boolean,
        /** D-086 — the parts when the entry is split, empty otherwise. */
        parts: List<SplitPart>,
        /** D-089 — the tags typed or picked. */
        tags: List<String>,
    ) -> Unit,
    /** Whether a card has been set up; the choice is hidden until one has. */
    cardEnabled: Boolean = false,
    /** D-089 — open projects first, then the tags already in use. */
    tagChoices: List<String> = emptyList(),
) {
    val today = LocalDate.now()
    var amountText by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var income by remember { mutableStateOf(false) }
    // D-084 — made today, on an earlier day, or planned for a later one.
    var scheduled by remember { mutableStateOf(false) }
    var madeOn by remember { mutableStateOf(today) }
    var dueOn by remember { mutableStateOf(today.plusMonths(1)) }
    var flexible by remember { mutableStateOf(false) }
    var recurring by remember { mutableStateOf(false) }
    var repeat by remember { mutableStateOf(RepeatSpan(null)) }
    var onCard by remember { mutableStateOf(false) }
    var creatingCategory by remember { mutableStateOf(false) }
    var newCategory by remember { mutableStateOf("") }
    // D-086 — the chosen category takes whatever the other parts leave.
    var split by remember { mutableStateOf(false) }
    val extra = remember { mutableStateListOf<PartDraft>() }
    var tagsText by remember { mutableStateOf("") }
    var more by remember { mutableStateOf(false) }
    var pickPast by remember { mutableStateOf(false) }
    var pickFuture by remember { mutableStateOf(false) }

    val date = if (scheduled) dueOn else madeOn
    val amount = Money.parse(amountText)
    val splitting = split && !recurring && extra.isNotEmpty()
    val rest = (amount ?: 0L) - extra.sumOf { it.amount ?: 0L }
    val partsValid = !splitting || (rest > 0 && extra.all { it.category.isNotBlank() && it.amount != null })
    val canSave = amount != null && amount > 0 && category.isNotBlank() && partsValid
    val blocked = !income && !scheduled && !onCard && spendCheck?.accepted == false

    LaunchedEffect(amountText, income, scheduled, date) {
        onAmountChanged(if (income) null else amount, date.takeIf { scheduled })
    }

    SheetFrame(
        title = if (income) "Yeni gelir" else "Yeni harcama",
        onDismiss = onDismiss,
        tall = true,
        footer = {
            PrimaryButton(
                text = when {
                    amount != null && amount > 0 && category.isBlank() -> "Önce kategori seç"
                    blocked -> "Yetersiz — seçenekleri gör"
                    scheduled -> "Planla · ${spokenDate(dueOn)}"
                    income -> "Geliri kaydet"
                    else -> "Kaydet"
                },
                enabled = canSave,
                tone = if (blocked) TrackerColors.Deficit else null,
                onClick = {
                    onSubmit(
                        amount ?: 0L,
                        category.trim(),
                        income,
                        date,
                        note.trim().ifEmpty { null },
                        scheduled,
                        flexible && scheduled,
                        recurring,
                        if (recurring) repeat.months else null,
                        onCard && !income,
                        if (splitting) {
                            listOf(SplitPart(category.trim(), rest)) + extra.map { SplitPart(it.category.trim(), it.amount!!) }
                        } else {
                            emptyList()
                        },
                        parseTags(tagsText),
                    )
                },
            )
        },
    ) {
        Segmented(
            options = listOf(false, true),
            selected = income,
            label = { if (it) "Gelir" else "Gider" },
            onSelect = { income = it },
        )
        AmountField(
            amountText,
            { amountText = it },
            tone = if (income) TrackerColors.Income else MaterialTheme.colorScheme.onSurface,
            autoFocus = true,
        )
        if (!income && spendCheck != null) SpendabilityLine(spendCheck, blockers)

        // Categories as chips, the most used first: one tap, and nothing that
        // scrolls under the finger while the form is being scrolled. (The
        // wheel this replaces turned every drag across it into a new
        // category.)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Kategori", style = MaterialTheme.typography.labelLarge)
            if (creatingCategory) {
                OutlinedTextField(
                    value = newCategory,
                    onValueChange = { newCategory = it },
                    label = { Text("Yeni kategori") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { creatingCategory = false; newCategory = "" }, modifier = Modifier.weight(1f)) {
                        Text("Vazgeç")
                    }
                    Button(
                        onClick = {
                            val name = newCategory.trim()
                            if (name.isNotEmpty()) {
                                onCreateCategory(name)
                                category = name
                            }
                            creatingCategory = false
                            newCategory = ""
                        },
                        enabled = newCategory.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    ) { Text("Ekle") }
                }
            } else {
                CategoryChips(
                    options = if (income) incomeCategories else expenseCategories,
                    selected = category,
                    onSelect = { category = it },
                    onNew = { creatingCategory = true },
                )
            }
        }

        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text("Açıklama (isteğe bağlı)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        // When: one question, four answers. The past for a payment forgotten
        // yesterday, the future for one that has not happened yet.
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Ne zaman", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !scheduled && madeOn == today, onClick = { scheduled = false; madeOn = today }, label = { Text("Bugün") })
                FilterChip(
                    selected = !scheduled && madeOn == today.minusDays(1),
                    onClick = { scheduled = false; madeOn = today.minusDays(1) },
                    label = { Text("Dün") },
                )
                val earlier = !scheduled && madeOn < today.minusDays(1)
                FilterChip(
                    selected = earlier,
                    onClick = { pickPast = true },
                    label = { Text(if (earlier) spokenDate(madeOn) else "Başka gün…") },
                )
                FilterChip(
                    selected = scheduled,
                    onClick = { scheduled = true },
                    leadingIcon = { Icon(Icons.Outlined.Event, null, Modifier.size(18.dp)) },
                    label = { Text("İleri tarih") },
                )
            }
            if (scheduled) {
                val presets = listOf(
                    "Yarın" to today.plusDays(1),
                    "+1 hafta" to today.plusWeeks(1),
                    "+1 ay" to today.plusMonths(1),
                    "+3 ay" to today.plusMonths(3),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { (label, day) ->
                        FilterChip(selected = dueOn == day, onClick = { dueOn = day }, label = { Text(label) })
                    }
                    val custom = presets.none { it.second == dueOn }
                    FilterChip(
                        selected = custom,
                        onClick = { pickFuture = true },
                        label = { Text(if (custom) spokenDate(dueOn) else "Gün seç…") },
                    )
                }
                InfoText("${spokenDate(dueOn, withYear = true)} tarihine planlanır; o gün gelince satırdaki ✓ ile ödersin.")
                ToggleRow(
                    "Esnek",
                    flexible,
                    { flexible = it },
                    subtitle = "Para yetmezse kesilmesi önerilebilir",
                )
            }
        }

        MoreOptions(
            open = more || split || recurring || tagsText.isNotBlank() || onCard,
            onToggle = { more = !more },
            summary = listOfNotNull(
                "her ay".takeIf { recurring },
                "${extra.size + 1} parça".takeIf { splitting },
                parseTags(tagsText).joinToString(" ") { "#$it" }.takeIf { it.isNotEmpty() },
                "kartla".takeIf { onCard && !income },
            ).joinToString(" · ").ifEmpty { "Tekrar, bölme, etiket" + if (cardEnabled && !income) ", kart" else "" },
        ) {
            // Present on income and expense alike: a salary repeats as surely
            // as rent does (MON-03). Not with a split — a rule has one category.
            if (!split) {
                ToggleRow(
                    "Her ay tekrarla",
                    recurring,
                    { recurring = it },
                    subtitle = if (recurring) "Bu kayıt şimdi işlenir; sonraki aylar onay bekler." else null,
                )
                if (recurring) {
                    DropdownField(
                        label = "Ne kadar sürecek",
                        value = repeat,
                        options = listOf(RepeatSpan(null)) + listOf(2, 3, 5, 6, 8, 12, 24).map { RepeatSpan(it) },
                        optionLabel = { span -> span.months?.let { "$it ay" } ?: "Belirsiz — iptal edilene kadar" },
                        onSelect = { repeat = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (!recurring) {
                ToggleRow(
                    "Böl — birden çok kategori",
                    split,
                    {
                        split = it
                        if (it && extra.isEmpty()) extra.add(PartDraft())
                    },
                    subtitle = "Tek fiş: 300 market + 200 temizlik",
                )
                if (split) {
                    Text(
                        "${category.ifBlank { "Seçili kategori" }}: kalan ${Money.format(rest)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (rest > 0) MaterialTheme.colorScheme.onSurface else TrackerColors.Deficit,
                    )
                    val options = if (income) incomeCategories else expenseCategories
                    extra.forEachIndexed { index, part ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DropdownField(
                                label = "Parça ${index + 1}",
                                value = part.category,
                                options = options,
                                onSelect = { extra[index] = part.copy(category = it) },
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = part.amountText,
                                onValueChange = { extra[index] = part.copy(amountText = it) },
                                label = { Text("Tutar") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                textStyle = MonoNumber,
                                modifier = Modifier.width(110.dp),
                            )
                            IconButton(onClick = { extra.removeAt(index) }) { Icon(Icons.Outlined.Delete, "Sil") }
                        }
                    }
                    TextButton(onClick = { extra.add(PartDraft()) }) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Parça ekle")
                    }
                    if (rest <= 0 && amount != null) {
                        InfoText("Parçalar toplamı tutarı aşıyor", TrackerColors.Deficit)
                    }
                }
            }
            TagField(tagsText, { tagsText = it }, tagChoices)
            // How it was paid, not whether it counts. A card purchase is in the
            // month's report the moment it happens; what the card changes is
            // that the cash leaves later, on the statement (D-075).
            if (!income && cardEnabled) {
                Text("Nasıl ödendi", style = MaterialTheme.typography.labelLarge)
                Segmented(listOf(false, true), onCard, { if (it) "Kredi kartı" else "Nakit" }, { onCard = it })
                if (onCard) {
                    InfoText(
                        "Harcama olarak kaydedilir ama ana paradan düşmez — tutar karta yazılır ve " +
                            "ödenmezlerde bekler.",
                    )
                }
            }
        }
    }

    if (pickPast) {
        DatePickerPopup(madeOn, { scheduled = false; madeOn = it }, { pickPast = false }, latest = today)
    }
    if (pickFuture) {
        DatePickerPopup(dueOn, { dueOn = it }, { pickFuture = false }, earliest = today.plusDays(1))
    }
}

/**
 * The categories as chips, most used first. The first [shown] are always
 * there; the rest behind "Tümü", and the chosen one is never hidden.
 */
@Composable
private fun CategoryChips(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    onNew: () -> Unit,
    shown: Int = 9,
) {
    var all by remember { mutableStateOf(false) }
    val visible = if (all) options else (options.take(shown) + listOfNotNull(selected.takeIf { it.isNotBlank() && it !in options.take(shown) }))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        visible.forEach { option ->
            FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(option) })
        }
        if (options.size > shown) {
            AssistChip(onClick = { all = !all }, label = { Text(if (all) "Daha az" else "Tümü (${options.size})") })
        }
        AssistChip(
            onClick = onNew,
            label = { Text("Yeni") },
            leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) },
        )
    }
}

/** Options most entries do not need, folded, with what is set shown on the fold. */
@Composable
private fun MoreOptions(open: Boolean, onToggle: () -> Unit, summary: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Daha fazla", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (open) "Kapat" else "Aç")
            }
            if (open) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * Tags as one line of text, with the ones already in use as chips (D-089).
 *
 * Typed, because a new trip is a new word; offered, because the second entry
 * for the same trip should not be a chance to spell it differently.
 */
@Composable
fun TagField(text: String, onText: (String) -> Unit, choices: List<String>) {
    val current = parseTags(text)
    OutlinedTextField(
        value = text,
        onValueChange = onText,
        label = { Text("Etiketler (isteğe bağlı)") },
        placeholder = { Text("tatil, doğum-günü") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    if (choices.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choices.take(10).forEach { tag ->
                val on = tag in current
                FilterChip(
                    selected = on,
                    onClick = { onText((if (on) current - tag else current + tag).joinToString(", ")) },
                    label = { Text("#$tag") },
                )
            }
        }
    }
}

/** D8/D9 rendered: the answer, the remaining headroom, and the cost per day. */
@Composable
private fun SpendabilityLine(
    check: SpendCheck,
    blockers: List<com.tanisman.tracker.data.repo.MoneyRepository.Commitment>,
) {
    val ok = check.accepted
    val tone = if (ok) TrackerColors.Done else TrackerColors.Deficit
    Surface(color = tone.copy(alpha = 0.12f), shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(if (ok) "Bu harcanabilir" else "Bu harcanamaz", style = MaterialTheme.typography.titleSmall, color = tone)
            Text(
                if (ok) {
                    "Sonra kalan ${Money.format(check.viability)} · günlük ${Money.format(check.dailyCapAfter)}"
                } else {
                    "Açık ${Money.format(check.deficit)}"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            // Why. A total nobody can trace back to something they recognise is
            // a total they argue with, so the answer names the bills it is made
            // of — in red when they are the reason the answer is no.
            if (blockers.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    if (ok) "Gelire kadar ayrılmış olanlar:" else "Bu para şunlara ayrılmış:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                blockers.forEach { c ->
                    Text(
                        "· ${c.category} ${Money.format(c.amountMinor)} (${c.dueDate.substring(8, 10)}.${c.dueDate.substring(5, 7)})",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ok) MaterialTheme.colorScheme.onSurfaceVariant else TrackerColors.Deficit,
                    )
                }
            }
        }
    }
}

/**
 * The deficit sheet (P7, P8, §4.4).
 *
 * Three things are shown together and none of them happen on their own: what
 * could be cut, what a raid would cost, and whether the raid would push the
 * daily cap below the survival floor. A raid that happened without being seen
 * is exactly how a deficit grows unnoticed.
 */
@Composable
fun DeficitSheet(
    options: MoneyViewModel.DeficitOptions,
    onDismiss: () -> Unit,
    onRaid: (reason: String?) -> Unit,
) {
    var reason by remember { mutableStateOf("") }
    val needsReason = options.raid.requiresGuaranteeConfirmation
    var confirmedGuarantee by remember { mutableStateOf(false) }

    SheetFrame(
        title = "Açık ${Money.format(options.deficit)}",
        subtitle = "${options.category} · ${Money.format(options.amount)} harcanabilirden fazla",
        onDismiss = onDismiss,
        tall = true,
        footer = {
            PrimaryButton(
                when {
                    options.raid.steps.isEmpty() -> "Yine de kaydet (karşılıksız)"
                    options.raid.exceedsReserves -> "Rezervden al, kalanı karşılıksız kaydet"
                    else -> "Rezervden al ve kaydet"
                },
                { onRaid(reason.trim().ifEmpty { null }) },
                enabled = !needsReason || (reason.isNotBlank() && confirmedGuarantee),
                tone = if (options.raid.exceedsReserves) TrackerColors.Deficit else null,
            )
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Vazgeç") }
        },
    ) {
        if (options.raid.exceedsReserves) {
            WarningBanner(
                title = "Rezervler yetmiyor",
                body = "Karşılanamayan ${Money.format(options.raid.uncovered)} sistem dışı borç olur",
                tone = TrackerColors.Deficit,
                inset = false,
            )
        }

        SectionCard(title = "Neyi kesebilirsin", subtitle = "Ufuk içindeki esnek ödemeler") {
            if (options.sacrifice.isEmpty()) InfoText("Ufuk içinde kesilebilecek bir taahhüt yok.")
            options.sacrifice.take(6).forEach { candidate ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (candidate.flexible) TrackerColors.Snoozed else TrackerColors.Outline)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        OneLine(candidate.category, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            spokenDate(LocalDate.parse(candidate.dueDate)) + when (candidate.daysAway.toLong()) {
                                0L, 1L -> ""
                                else -> " · ${candidate.daysAway} gün sonra"
                            } + if (candidate.coversDeficit) " · bunu kesersen yeter" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (candidate.coversDeficit) TrackerColors.Done else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(Money.format(candidate.amount), style = MonoNumber)
                }
            }
        }

        SectionCard(title = "Rezervden al", subtitle = "Bu sırayla alınır; sonra gelen gelirden geri ödenir") {
            if (options.raid.steps.isEmpty()) InfoText("Alınabilecek rezerv yok.")
            options.raid.steps.forEach { step ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(
                        when (step.source) {
                            RaidSource.INVESTMENT -> TrackerColors.Reserve
                            RaidSource.SINKING -> TrackerColors.Snoozed
                            RaidSource.GUARANTEE -> TrackerColors.Deficit
                        },
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        OneLine(step.name, style = MaterialTheme.typography.bodyMedium)
                        step.catchUp?.let { catchUp ->
                            Text(
                                "+${Money.format(catchUp.delta)} aylık telafi · ${catchUp.monthsRemaining} ay",
                                style = MaterialTheme.typography.labelSmall,
                                color = TrackerColors.Snoozed,
                            )
                        }
                    }
                    Text(Money.format(step.amount), style = MonoNumber)
                }
            }
            options.raid.locked.takeIf { it.isNotEmpty() }?.let { locked ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Text("Dokunulamaz", style = MaterialTheme.typography.labelLarge)
                locked.forEach { fund ->
                    InfoText(
                        "${fund.name} — " + when (fund.reason) {
                            com.tanisman.tracker.core.LockReason.DUE_INSIDE_HORIZON -> "vadesi bu ufuk içinde, zaten taahhüde geçti"
                            com.tanisman.tracker.core.LockReason.NO_MONTHS_REMAINING -> "yayacak ay kalmadı"
                            com.tanisman.tracker.core.LockReason.EMPTY -> "boş"
                        },
                    )
                }
            }
        }

        if (options.survival.belowFloor) {
            WarningBanner(
                title = "Hayatta kalma eşiğinin altında",
                body = "Kalan ${options.survival.daysRemaining} gün için ${Money.format(options.survival.shortfall)} eksik kalır",
                tone = TrackerColors.Deficit,
                inset = false,
            )
        }

        if (needsReason) {
            SectionCard(title = "Garanti kovasından alıyorsun") {
                InfoText("Bunun bir sebebi yazılmalı.", TrackerColors.Deficit)
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("Sebep") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ToggleRow("Garantiden almayı onaylıyorum", confirmedGuarantee, { confirmedGuarantee = it })
            }
        }
    }
}
