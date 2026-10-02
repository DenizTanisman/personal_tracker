package com.tanisman.tracker.ui.money

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.South
import androidx.compose.material.icons.outlined.North
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.db.entity.RecurringRuleEntity
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.data.repo.RecurrenceRule
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate

/**
 * The inventory (P1, P2) and the monthly close (P18).
 *
 * Every rule is shown with its monthly equivalent, because a yearly
 * subscription and a monthly one are not comparable until they are expressed
 * the same way — and "keep or cut" is a comparison.
 *
 * Each part is a card, and each thing that asks a question opens a sheet
 * (D-091): the budgets used to be fourteen rows each with its own field and
 * button, and a date was a text box that wanted "2026-09-22".
 */
@Composable
fun InventoryScreen(
    onBack: () -> Unit,
    viewModel: InventoryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var showAdd by remember { mutableStateOf(false) }
    var cutting by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<RecurringRuleEntity?>(null) }
    var pasting by remember { mutableStateOf(false) }
    var budget by remember { mutableStateOf<MoneyRepository.BudgetLine?>(null) }
    var showIdle by rememberSaveable { mutableStateOf(false) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(viewModel::importFixedItemsFrom) }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    SubScreen(
        "Sabit kalemler",
        onBack,
        snackbar = snackbar,
        actions = {
            TextButton(onClick = viewModel::toggleReview) { Text(if (state.reviewMode) "Bitir" else "Gözden geçir") }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showAdd = true },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Kalem ekle") },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Figure("Aylık giren", Money.format(state.monthlyIn), TrackerColors.Income, modifier = Modifier.weight(1f))
                        Figure("Aylık çıkan", Money.format(state.monthlyOut), modifier = Modifier.weight(1f))
                        Figure(
                            "Net",
                            Money.format(state.monthlyNet),
                            if (state.monthlyNet < 0) TrackerColors.Deficit else TrackerColors.Done,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (state.monthlyNet < 0) {
                        InfoText("Sabit kalemler geliri aşıyor: her ay ${Money.format(-state.monthlyNet)} açık.", TrackerColors.Deficit)
                    }
                }
            }

            if (state.reviewMode) {
                item {
                    WarningBanner(
                        title = "Gözden geçirme",
                        body = "Her kalem için tut ya da kes. Kesmek geçmişi silmez, yalnızca gelecekteki tekrarları durdurur.",
                        tone = TrackerColors.Primary,
                        inset = false,
                    )
                }
            }

            item {
                SectionCard(title = "Kalemler", subtitle = "${state.rules.size} kalem · dokununca düzenlenir") {
                    if (state.rules.isEmpty()) {
                        InfoText("Tanımlı sabit kalem yok. Maaş, kira ve abonelikleri Kalem ekle ile gir.")
                    }
                    state.rules.forEachIndexed { index, row ->
                        RuleRowView(
                            row = row,
                            review = state.reviewMode,
                            onClick = { editing = row.rule },
                            onCut = { cutting = row.rule.id },
                        )
                        if (index < state.rules.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        }
                    }
                }
            }

            item {
                SectionCard(title = "Toplu ekle", subtitle = "Bir listeyi tek seferde al: satır başına bir kalem") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pasting = true }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Liste yapıştır")
                        }
                        // The same list, when it lives in a file rather than the
                        // clipboard: a list written on a computer is already a file.
                        OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Outlined.FileOpen, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Dosyadan al")
                        }
                    }
                }
            }

            /*
             * The rate, once, for everything priced in that currency. Only for
             * currencies something is actually billed in: a page of rates
             * nobody uses is how the one that matters gets lost.
             */
            val usedCurrencies = state.rules.mapNotNull { it.rule.fxCurrency }.distinct().sorted()
            if (usedCurrencies.isNotEmpty()) {
                item {
                    SectionCard(title = "Kur", subtitle = "Döviz fiyatlı kalemlerin ₺ karşılığı buna göre hesaplanır") {
                        usedCurrencies.forEach { code ->
                            RateRow(code = code, rate = state.rates[code], onSet = { viewModel.setRate(code, it) })
                        }
                    }
                }
            }

            item {
                SectionCard(
                    title = "Bu ay · beklenen ve harcanan",
                    subtitle = "Bir kategoriye dokun, aylık ya da günlük bütçe koy",
                ) {
                    // What has a budget or has been spent on first; the rest —
                    // a dozen "beklenti yok" rows — folded until wanted.
                    val (active, idle) = state.budgets.partition { it.spent != 0L || it.limit > 0 }
                    if (active.isEmpty()) InfoText("Bu ay henüz harcama yok.")
                    active.forEach { line -> BudgetRow(line) { budget = line } }
                    if (idle.isNotEmpty()) {
                        TextButton(onClick = { showIdle = !showIdle }) {
                            Text(if (showIdle) "Diğerlerini gizle" else "Diğer kategoriler (${idle.size})")
                        }
                        if (showIdle) idle.forEach { line -> BudgetRow(line) { budget = line } }
                    }
                }
            }

            item {
                val lastMonth = LocalDate.now().minusMonths(1)
                val monthId = "%04d-%02d".format(lastMonth.year, lastMonth.monthValue)
                SectionCard(title = "Ay kapanışı", subtitle = "Limiti aşan tutar bir sonraki ayın limitinden düşer") {
                    OutlinedButton(onClick = { viewModel.closeMonth(monthId) }, modifier = Modifier.fillMaxWidth()) {
                        Text("${monthLabelOf(lastMonth)} ayını kapat")
                    }
                    state.closeResult?.forEach { close ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(close.category, style = MaterialTheme.typography.bodyMedium)
                                InfoText("harcanan ${Money.format(close.spent)} / limit ${Money.format(close.limit)}")
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                if (close.overrun > 0) {
                                    Text("aşım ${Money.format(close.overrun)}", style = MaterialTheme.typography.labelSmall, color = TrackerColors.Deficit)
                                }
                                Text("yeni limit ${Money.format(close.nextLimit)}", style = MonoNumber)
                            }
                        }
                    }
                }
            }
        }
    }

    editing?.let { rule ->
        AddRuleSheet(
            existing = rule,
            rates = state.rates,
            onDismiss = { editing = null },
            onCut = { cutting = rule.id; editing = null },
            onAdd = { direction, category, amount, recurrence, first, flex, until, fx, fxAmount ->
                viewModel.updateRule(rule.id, direction, category, amount, recurrence, first, flex, until, fx, fxAmount)
                editing = null
            },
        )
    }

    if (showAdd) {
        AddRuleSheet(
            rates = state.rates,
            onDismiss = { showAdd = false },
            onAdd = { direction, category, amount, rule, first, flexible, until, fx, fxAmount ->
                viewModel.addRule(direction, category, amount, rule, first, flexible, until, fx, fxAmount)
                showAdd = false
            },
        )
    }

    cutting?.let { ruleId ->
        CutSheet(
            onDismiss = { cutting = null },
            onCut = { until ->
                viewModel.cut(ruleId, until)
                cutting = null
            },
        )
    }

    if (pasting) {
        PasteSheet(onDismiss = { pasting = false }, onImport = { viewModel.importFixedItems(it); pasting = false })
    }

    budget?.let { line ->
        BudgetSheet(
            line = line,
            onDismiss = { budget = null },
            onSetMonthly = { viewModel.setLimit(line.category, state.month, it); budget = null },
            onSetDaily = { viewModel.setDailyBudget(line.category, it); budget = null },
            onClear = {
                if (line.daily != null) viewModel.setDailyBudget(line.category, 0L)
                viewModel.setLimit(line.category, state.month, 0L)
                budget = null
            },
        )
    }
}

private fun monthLabelOf(date: LocalDate): String =
    date.month.getDisplayName(java.time.format.TextStyle.FULL, TR).replaceFirstChar { it.titlecase(TR) }

@Composable
private fun RuleRowView(row: InventoryViewModel.RuleRow, review: Boolean, onClick: () -> Unit, onCut: () -> Unit) {
    val income = row.rule.direction == "in"
    val tone = if (income) TrackerColors.Income else MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(tone.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) { Icon(if (income) Icons.Outlined.South else Icons.Outlined.North, null, tint = tone, modifier = Modifier.size(18.dp)) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                // The item's own name, with the group it totals into beside it —
                // three rows all called "Faturalar" would say nothing.
                Text(row.rule.name ?: row.rule.category, style = MaterialTheme.typography.bodyLarge)
                Text(
                    buildString {
                        row.rule.name?.let { append(row.rule.category).append(" · ") }
                        append(describe(row.rule.rrule))
                        row.nextDate?.let { append(" · sıradaki ${Dates.ddmm(it)}") }
                        if (row.rule.flexible) append(" · esnek")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    Money.format(row.rule.amount ?: 0),
                    style = MonoNumber,
                    color = if (income) TrackerColors.Income else MaterialTheme.colorScheme.onSurface,
                )
                Text("aylık ${Money.compact(row.monthlyEquivalent)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (review) {
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { }, modifier = Modifier.weight(1f)) { Text("Tut") }
                OutlinedButton(onClick = onCut, modifier = Modifier.weight(1f)) { Text("Kes", color = TrackerColors.Deficit) }
            }
        }
    }
}

/** One category's month: what was spent against what was expected. */
@Composable
private fun BudgetRow(line: MoneyRepository.BudgetLine, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(line.category, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                Money.format(line.spent) + if (line.limit > 0) " / ${Money.format(line.limit)}" else "",
                style = MonoNumber,
                color = if (line.over) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurface,
            )
        }
        if (line.limit > 0) {
            LinearProgressIndicator(
                progress = { (line.spent.toFloat() / line.limit).coerceIn(0f, 1f) },
                color = if (line.over) TrackerColors.Deficit else TrackerColors.Primary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Text(
            when {
                line.limit == 0L -> "beklenti yok"
                line.over -> "${Money.format(-line.remaining)} aşım"
                else -> "${Money.format(line.remaining)} kaldı"
            } + (line.daily?.let { " · günlük ${Money.format(it)}" } ?: ""),
            style = MaterialTheme.typography.labelSmall,
            color = if (line.over) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A category's budget, by the month or by the day. Food is thought about
 * daily and rent monthly; making both use one unit means one of them is
 * always a figure the user has to work out.
 */
@Composable
private fun BudgetSheet(
    line: MoneyRepository.BudgetLine,
    onDismiss: () -> Unit,
    onSetMonthly: (Long) -> Unit,
    onSetDaily: (Long) -> Unit,
    onClear: () -> Unit,
) {
    var perDay by rememberSaveable { mutableStateOf(line.daily != null) }
    var text by remember(perDay) {
        mutableStateOf(((if (perDay) line.daily else line.limit.takeIf { it > 0 }) ?: 0L).takeIf { it > 0 }?.let { Money.format(it).removeSuffix(" ₺") }.orEmpty())
    }
    val amount = Money.parse(text)?.takeIf { it > 0 }
    SheetFrame(
        title = "${line.category} bütçesi",
        subtitle = "Bu ay harcanan ${Money.format(line.spent)}",
        onDismiss = onDismiss,
        footer = {
            PrimaryButton("Kaydet", { if (perDay) onSetDaily(amount!!) else onSetMonthly(amount!!) }, enabled = amount != null)
            if (line.limit > 0 || line.daily != null) {
                TextButton(onClick = onClear, modifier = Modifier.fillMaxWidth()) { Text("Bütçeyi kaldır", color = TrackerColors.Deficit) }
            }
        },
    ) {
        Segmented(listOf(false, true), perDay, { if (it) "Günlük" else "Aylık" }, { perDay = it })
        AmountField(text, { text = it }, label = if (perDay) "Günlük bütçe" else "Aylık bütçe", autoFocus = true)
        if (perDay && amount != null) {
            val days = LocalDate.now().lengthOfMonth()
            InfoText("Bu ay $days gün × ${Money.format(amount)} = ${Money.format(amount * days)}")
        }
    }
}

/**
 * When a cut rule stops applying. A cancelled subscription usually has a last
 * billing date, so the choice is offered as dates — "when does it actually
 * stop?" is the question being answered (P2).
 */
@Composable
private fun CutSheet(onDismiss: () -> Unit, onCut: (LocalDate?) -> Unit) {
    val today = LocalDate.now()
    val options = listOf<Triple<String, String, LocalDate?>>(
        Triple("Hemen", "Bundan sonra hiç planlanmaz", null),
        Triple("Bu ay sonu", "Bu ay son kez", today.withDayOfMonth(today.lengthOfMonth())),
        Triple("Gelecek ay sonu", "Bir ay daha sürer", today.plusMonths(1).let { it.withDayOfMonth(it.lengthOfMonth()) }),
        Triple("3 ay sonra", "Üç ay daha sürer", today.plusMonths(3).let { it.withDayOfMonth(it.lengthOfMonth()) }),
    )
    SheetFrame(title = "Ne zaman dursun?", subtitle = "Kesmek geçmişi silmez; o tarihe kadar olanlar kalır", onDismiss = onDismiss) {
        Column {
            options.forEach { (label, hint, date) ->
                ActionItem(
                    Icons.Outlined.North,
                    label,
                    hint + (date?.let { " · ${spokenDate(it)}" } ?: ""),
                    tone = TrackerColors.Deficit,
                    onClick = { onCut(date) },
                )
            }
        }
    }
}

/**
 * A whole list of fixed items at once (D-070). Twelve subscriptions through a
 * form with eight fields is ninety-six fields, which is how a ledger ends up
 * half entered; the list already exists somewhere as text.
 */
@Composable
private fun PasteSheet(onDismiss: () -> Unit, onImport: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    SheetFrame(
        title = "Liste yapıştır",
        subtitle = "Satır başına bir kalem",
        onDismiss = onDismiss,
        tall = true,
        footer = { PrimaryButton("Kalemleri al", { onImport(text) }, enabled = text.isNotBlank()) },
    ) {
        SectionCard {
            Text("tür | ad | tutar | ne zaman | başlangıç | bitiş", style = MonoNumber)
            InfoText(
                "tür: gelir ya da gider · ne zaman: ayın günü (6), ya da günlük, haftalık, yıllık, ay sonu · " +
                    "tutar: 4.000 ya da 120 USD · son iki sütun boş bırakılabilir",
            )
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("gelir | KYK | 4000 | 6 | | 2027-05-31") },
            minLines = 8,
            maxLines = 20,
            textStyle = MonoNumber,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** One currency's rate, editable in place. */
@Composable
private fun RateRow(code: String, rate: Long?, onSet: (Long) -> Unit) {
    var text by remember(rate) { mutableStateOf(rate?.let { Money.format(it).removeSuffix(" ₺") }.orEmpty()) }
    val parsed = Money.parse(text)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("1 $code", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.width(64.dp))
        AmountField(text, { text = it }, Modifier.weight(1f), label = "₺ karşılığı")
        FilledTonalButton(onClick = { parsed?.let(onSet) }, enabled = parsed != null && parsed > 0 && parsed != rate) { Text("Uygula") }
    }
}

@Composable
private fun AddRuleSheet(
    existing: RecurringRuleEntity? = null,
    rates: Map<String, Long> = emptyMap(),
    onDismiss: () -> Unit,
    onCut: () -> Unit = {},
    onAdd: (
        direction: String,
        category: String,
        amountMinor: Long,
        rule: RecurrenceRule,
        firstDate: LocalDate,
        flexible: Boolean,
        activeUntil: LocalDate?,
        fxCurrency: String?,
        fxAmount: Long?,
    ) -> Unit,
) {
    // Editing reuses this sheet: a fixed item is described the same way whether
    // it is being created or corrected, and two forms for one shape drift apart.
    val parsed = existing?.let { RecurrenceRule.parse(it.rrule) }
    var income by remember { mutableStateOf(existing?.direction == "in") }
    var category by remember { mutableStateOf(existing?.category.orEmpty()) }
    var amountText by remember {
        mutableStateOf((existing?.fxAmount ?: existing?.amount)?.let { Money.format(it).removeSuffix(" ₺") }.orEmpty())
    }
    var period by remember {
        mutableStateOf(
            when {
                parsed == null -> Period.MONTHLY_DAY
                parsed.freq == RecurrenceRule.Freq.WEEKLY -> Period.WEEKLY
                parsed.freq == RecurrenceRule.Freq.DAILY -> Period.DAILY
                parsed.freq == RecurrenceRule.Freq.YEARLY -> Period.YEARLY
                parsed.byMonthDay.firstOrNull() == -1 -> Period.MONTHLY_END
                else -> Period.MONTHLY_DAY
            },
        )
    }
    /*
     * When it starts and when it stops. A rule that starts on 19 October has to
     * be able to say so, and a scholarship that runs to May has to be able to
     * say that when it is created — cutting it afterwards relies on remembering.
     */
    var start by remember { mutableStateOf(existing?.nextOccurrence?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()) }
    var end by remember { mutableStateOf(existing?.activeUntil?.let { runCatching { LocalDate.parse(it) }.getOrNull() }) }
    var currency by remember { mutableStateOf(existing?.fxCurrency ?: LIRA) }
    var dayOfMonth by remember { mutableIntStateOf(parsed?.byMonthDay?.firstOrNull()?.takeIf { it > 0 } ?: LocalDate.now().dayOfMonth) }
    var flexible by remember { mutableStateOf(existing?.flexible ?: false) }

    val amount = Money.parse(amountText)?.takeIf { it > 0 }
    val rule = when (period) {
        Period.MONTHLY_DAY -> RecurrenceRule.monthlyOn(dayOfMonth)
        Period.MONTHLY_END -> RecurrenceRule.monthlyAtEnd()
        Period.WEEKLY -> RecurrenceRule(RecurrenceRule.Freq.WEEKLY)
        Period.DAILY -> RecurrenceRule(RecurrenceRule.Freq.DAILY)
        Period.YEARLY -> RecurrenceRule(RecurrenceRule.Freq.YEARLY)
    }

    SheetFrame(
        title = if (existing == null) "Yeni sabit kalem" else "Kalemi düzenle",
        subtitle = if (existing == null) "Her ay (ya da hafta, yıl) tekrar eden gelir ya da gider" else "Değişiklik bir sonraki tekrardan başlar",
        onDismiss = onDismiss,
        tall = true,
        footer = {
            PrimaryButton(
                if (existing == null) "Ekle" else "Kaydet",
                {
                    val fx = currency.takeIf { it != LIRA }
                    onAdd(
                        if (income) "in" else "out",
                        category.trim(),
                        // The ledger is kept in lira. A price quoted in another
                        // currency is converted here and again whenever the rate
                        // changes; the quoted figure is stored alongside.
                        if (fx == null) amount!! else (amount!! * (rates[fx] ?: 0L)) / 100,
                        rule,
                        start,
                        flexible && !income,
                        end,
                        fx,
                        fx?.let { amount },
                    )
                },
                enabled = category.isNotBlank() && amount != null,
            )
            if (existing != null) {
                TextButton(onClick = onCut, modifier = Modifier.fillMaxWidth()) { Text("Bu kalemi durdur", color = TrackerColors.Deficit) }
            }
        },
    ) {
        Segmented(listOf(false, true), income, { if (it) "Gelir" else "Gider" }, { income = it })
        OutlinedTextField(
            value = category,
            onValueChange = { category = it },
            label = { Text("Ad") },
            placeholder = { Text(if (income) "Maaş, burs" else "Kira, Netflix") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        AmountField(
            amountText,
            { amountText = it },
            tone = if (income) TrackerColors.Income else MaterialTheme.colorScheme.onSurface,
            suffix = symbolOf(currency),
        )
        Segmented(CURRENCIES, currency, { symbolOf(it) }, { currency = it })
        if (currency != LIRA) {
            val rate = rates[currency]
            InfoText(
                if (rate == null) {
                    "$currency kuru henüz girilmedi — listedeki Kur kartından gir, yoksa ₺ karşılığı sıfır olur."
                } else {
                    "1 $currency = ${Money.format(rate)} · ₺ karşılığı ${Money.format(((amount ?: 0L) * rate) / 100)}"
                },
            )
        }

        Text("Ne sıklıkla", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Period.entries.forEach { option ->
                FilterChip(selected = period == option, onClick = { period = option }, label = { Text(option.label) })
            }
        }
        if (period == Period.MONTHLY_DAY) {
            Text("Ayın kaçı", style = MaterialTheme.typography.labelLarge)
            // Every day, not a convenient six: rent falls on the day the
            // contract says, and offering 1, 5, 10… asks the user to lie.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                (1..31).forEach { day -> DayPill("$day", selected = dayOfMonth == day) { dayOfMonth = day } }
            }
            if (dayOfMonth >= 29) {
                InfoText("Şubat gibi kısa aylarda bu tekrar atlanır. Her ay olsun istiyorsan \"Aylık, ay sonu\" seç.", TrackerColors.Snoozed)
            }
        }

        DateField("Başlangıç", start, { start = it }, Modifier.fillMaxWidth())
        ToggleRow(
            "Bitiş tarihi var",
            end != null,
            { end = if (it) (end ?: LocalDate.now().plusMonths(8)) else null },
            subtitle = "Burs gibi belli bir süre sonra bitenler için",
        )
        end?.let { e -> DateField("Bitiş", e, { end = it }, Modifier.fillMaxWidth(), earliest = start) }
        if (!income) {
            ToggleRow("Esnek", flexible, { flexible = it }, subtitle = "Para yetmediğinde kesilmesi önerilebilir")
        }
    }
}

/** Lira, and the currencies an item may actually be billed in. */
private const val LIRA = "TRY"
private val CURRENCIES = listOf(LIRA, "USD", "EUR")

private fun symbolOf(code: String): String = when (code) {
    LIRA -> "₺"
    "USD" -> "$"
    "EUR" -> "€"
    else -> code
}

private enum class Period(val label: String) {
    MONTHLY_DAY("Aylık, sabit gün"),
    MONTHLY_END("Aylık, ay sonu"),
    WEEKLY("Haftalık"),
    // Food and water are spent every day, not monthly.
    DAILY("Günlük"),
    YEARLY("Yıllık"),
}

/** A rule in one readable line. */
private fun describe(rrule: String): String {
    val parsed = RecurrenceRule.parse(rrule) ?: return rrule
    val every = if (parsed.interval > 1) "${parsed.interval} " else ""
    val unit = when (parsed.freq) {
        RecurrenceRule.Freq.DAILY -> "günde bir"
        RecurrenceRule.Freq.WEEKLY -> "haftada bir"
        RecurrenceRule.Freq.MONTHLY -> "ayda bir"
        RecurrenceRule.Freq.YEARLY -> "yılda bir"
    }
    val day = parsed.byMonthDay.firstOrNull()?.let { if (it == -1) ", ay sonu" else ", ayın $it'i" }.orEmpty()
    return "$every$unit$day"
}

/**
 * A number cell, sized so thirty-one of them fit without wrapping into a wall.
 * The general-purpose chip pads for words; a two-digit day inside that padding
 * makes a grid that reads like a keypad nobody laid out.
 */
@Composable
private fun DayPill(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.size(42.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
