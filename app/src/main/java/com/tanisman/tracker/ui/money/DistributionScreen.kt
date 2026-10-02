package com.tanisman.tracker.ui.money

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate

/**
 * Dağılım (D-091): where the money is now, where it is going day by day, and
 * what it is being kept for.
 *
 * Three screens before — Para dağılımı, Nakit akışı and Projeler — each a
 * button on the Para screen, and a project created on one screen and counted
 * on another. They are one subject, the money that is not simply spendable
 * today, so they are one screen with three tabs.
 */
@Composable
fun DistributionScreen(
    onBack: () -> Unit,
    onOpenInventory: () -> Unit,
    /** 0 Şimdi, 1 Akış, 2 Projeler. */
    initialTab: Int = 0,
) {
    var tab by rememberSaveable { mutableIntStateOf(initialTab) }
    val snackbar = remember { SnackbarHostState() }
    val tabs = listOf("Şimdi", "Akış", "Projeler")
    SubScreen("Dağılım", onBack, snackbar = snackbar) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.surface) {
                tabs.forEachIndexed { index, label ->
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(label) })
                }
            }
            when (tab) {
                0 -> AllocationContent(onOpenInventory)
                1 -> ForecastContent()
                else -> ProjectsContent(snackbar)
            }
        }
    }
}

/**
 * Where the money is, and how the next lot of it is divided.
 *
 * The piles at the top always add up to cash — headroom, the commitments and
 * every reserve account for every kuruş exactly once (D7) — and the split
 * underneath is the rule that fills them.
 */
@Composable
private fun AllocationContent(
    onOpenInventory: () -> Unit,
    viewModel: AllocationViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var adjusting by remember { mutableStateOf<AllocationViewModel.Part?>(null) }
    var addingPart by remember { mutableStateOf(false) }
    var showNewFund by remember { mutableStateOf(false) }
    var showNewEnvelope by remember { mutableStateOf(false) }
    var showCommitments by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SectionCard {
                Text("Toplam nakit", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    Money.format(state.cash),
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
                AllocationBar(state.parts)
                InfoText("Aşağıdaki parçalar toplamı verir: harcanabilir + ödenmezler + her rezerv.")
            }
        }

        item {
            SectionCard(title = "Para nerede duruyor") {
                state.parts.forEachIndexed { index, part ->
                    val committed = part.kind == AllocationViewModel.Part.Kind.COMMITTED
                    PartRow(
                        part = part,
                        // The committed pile is not adjusted by hand — it is the
                        // sum of what is scheduled — so it opens what that sum
                        // is made of instead.
                        onClick = when {
                            committed -> ({ showCommitments = true })
                            part.adjustable -> ({ adjusting = part })
                            else -> null
                        },
                    )
                    if (index < state.parts.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                }
            }
        }

        item {
            SectionCard(title = "Yeni ekle") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    NavTile(Icons.Outlined.Savings, "Bölüm", { addingPart = true }, Modifier.weight(1f))
                    NavTile(Icons.Outlined.Flag, "Birikim hedefi", { showNewFund = true }, Modifier.weight(1f))
                    NavTile(Icons.Outlined.ReceiptLong, "Fatura zarfı", { showNewEnvelope = true }, Modifier.weight(1f))
                }
                InfoText("Bölüm: ayrı tutulan para · Birikim hedefi: vadeli bir ödemeye aylık taksit · Fatura zarfı: tutarı belirsiz faturalar için aylık pay.")
            }
        }

        /*
         * Allowances for bills whose amounts are not known in advance (D-073).
         * Their figure moves on its own as the bills arrive — it is not
         * somewhere money was put, it is what is still being held back.
         */
        if (state.envelopes.isNotEmpty()) {
            item {
                SectionCard(title = "Fatura zarfları") {
                    state.envelopes.forEach { envelope ->
                        EnvelopeRow(envelope, onRemove = { viewModel.removeEnvelope(envelope.envelope.id) })
                    }
                }
            }
        }

        item {
            SectionCard(
                title = "Gelen paranın dağılımı",
                subtitle = "Bir gelir onaylandığında önce iç borç kapanır, kalan bu paylara bölünür.",
            ) {
                state.shares.forEach { share ->
                    ShareRow(share = share, baseline = state.baselineIncome, onChange = { viewModel.setShare(share.id, it) })
                }
                ShareRow(
                    share = AllocationViewModel.Share(id = "__free", name = "Serbest", pct = state.freeShare, editable = false),
                    baseline = state.baselineIncome,
                    onChange = {},
                )
                state.message?.let { InfoText(it, TrackerColors.Deficit) }
            }
        }

        if (state.funds.isNotEmpty()) {
            item {
                SectionCard(title = "Birikim hedefleri") {
                    state.funds.forEachIndexed { index, row ->
                        FundRow(
                            row = row,
                            onAccrue = { viewModel.accrue(row.fund.id) },
                            onPaid = { viewModel.markPaid(row.fund.id) },
                            onCancel = { viewModel.cancel(row.fund.id) },
                        )
                        if (index < state.funds.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        }
                    }
                }
            }
        }

        val open = state.debts.filter { it.repaidAt == null }
        if (open.isNotEmpty()) {
            item {
                SectionCard(title = "Açık iç borçlar", subtitle = "Bir rezervden alınan para. Gelen gelirden önce bunlar kapanır.") {
                    open.forEach { debt ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(state.parts.firstOrNull { it.id == debt.bucketId }?.name ?: debt.bucketId, style = MaterialTheme.typography.bodyMedium)
                                debt.reason?.let { InfoText(it) }
                            }
                            Text(Money.format(debt.amount), style = MonoNumber, color = TrackerColors.Debt)
                        }
                    }
                }
            }
        }

        state.ceiling?.takeIf { it.suspended }?.let {
            item {
                WarningBanner(
                    title = "Rezerv katkıları askıda",
                    body = "İç borç ${Money.format(it.debt)}, aylık katkı ${Money.format(it.monthlyReserveContribution)} — gelen para borca gidiyor",
                    tone = TrackerColors.Debt,
                    inset = false,
                )
            }
        }
    }

    adjusting?.let { part ->
        AdjustSheet(
            part = part,
            onDismiss = { adjusting = null },
            onApply = { delta ->
                viewModel.adjust(part.id, delta)
                adjusting = null
            },
            onRemove = {
                viewModel.removePart(part.id)
                adjusting = null
            },
        )
    }

    if (showCommitments) {
        CommitmentsSheet(
            lines = state.commitments,
            total = state.parts.firstOrNull { it.kind == AllocationViewModel.Part.Kind.COMMITTED }?.amount ?: 0L,
            onDismiss = { showCommitments = false },
            onOpenInventory = { showCommitments = false; onOpenInventory() },
        )
    }

    if (addingPart) {
        NewPartSheet(
            onDismiss = { addingPart = false },
            onCreate = { name, pct, kind ->
                viewModel.addPart(name, pct, kind)
                addingPart = false
            },
        )
    }

    if (showNewEnvelope) {
        NewEnvelopeSheet(
            onDismiss = { showNewEnvelope = false },
            onCreate = { name, monthly, members ->
                viewModel.setEnvelope(null, name, monthly, members)
                showNewEnvelope = false
            },
        )
    }

    if (showNewFund) {
        NewFundSheet(
            buckets = state.parts
                .filter { it.kind == AllocationViewModel.Part.Kind.SINKING }
                .map { it.id to it.name }
                .ifEmpty { listOf("snk" to "Birikimler") },
            onDismiss = { showNewFund = false },
            onCreate = { bucketId, name, total, due, renews ->
                viewModel.createFund(bucketId, name, total, due, renews)
                showNewFund = false
            },
        )
    }
}

/**
 * The committed pile, itemised: every row D6 counted, in the order they fall
 * due, so the total can be read back rather than taken on trust. Overdue ones
 * are in it and marked — a bill due last week is still a claim on the money.
 */
@Composable
private fun CommitmentsSheet(
    lines: List<MoneyRepository.CommitmentLine>,
    total: Long,
    onDismiss: () -> Unit,
    onOpenInventory: () -> Unit,
) {
    SheetFrame(
        title = "Ödenmezler",
        subtitle = "Gelire kadar ödenecek olanlar · ${Money.format(total)}",
        onDismiss = onDismiss,
        footer = {
            OutlinedButton(onClick = onOpenInventory, modifier = Modifier.fillMaxWidth()) { Text("Sabit kalemleri aç") }
        },
    ) {
        if (lines.isEmpty()) InfoText("Bu ufukta ödenecek bir şey yok.")
        lines.forEach { line ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    Dates.ddmm(line.date),
                    style = MonoNumber,
                    color = if (line.overdue) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = 60.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(line.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (line.overdue || line.flexible) {
                        Text(
                            listOfNotNull("gecikti".takeIf { line.overdue }, "esnek".takeIf { line.flexible }).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (line.overdue) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(Money.format(line.amount), style = MonoNumber)
            }
        }
        InfoText("\"1/3 ayrıldı\" yazanlar aylar sonraki ödemeler: her ay bir payı ayrılır.")
    }
}

/**
 * The whole balance as one bar. A column of figures says how much is in each
 * pile; the bar says how the piles compare, which the column makes you work out.
 */
@Composable
private fun AllocationBar(parts: List<AllocationViewModel.Part>) {
    val positive = parts.filter { it.amount > 0 }
    val total = positive.sumOf { it.amount }.coerceAtLeast(1)
    Row(
        Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        positive.forEach { part ->
            val share by animateFloatAsState(targetValue = part.amount.toFloat() / total, label = "share")
            Box(Modifier.weight(share.coerceAtLeast(0.001f)).fillMaxHeight().background(toneOf(part.kind)))
        }
    }
}

@Composable
private fun PartRow(part: AllocationViewModel.Part, onClick: (() -> Unit)?) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 4.dp, height = 34.dp).clip(RoundedCornerShape(2.dp)).background(toneOf(part.kind)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(part.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            part.note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Text(
            Money.format(part.amount),
            style = MonoNumber,
            color = if (part.amount < 0) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurface,
        )
        if (onClick != null) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
        } else {
            Spacer(Modifier.width(24.dp))
        }
    }
}

@Composable
private fun ShareRow(share: AllocationViewModel.Share, baseline: Long, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(share.name, style = MaterialTheme.typography.bodyLarge)
            if (baseline > 0) {
                // What the percentage is worth, when the app knows a typical
                // income. A share means nothing until it is a figure.
                Text(
                    "aylık ${Money.format(baseline * share.pct / 100)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (share.editable) {
            FilledTonalIconButton(onClick = { onChange((share.pct - STEP).coerceAtLeast(0)) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Remove, "${share.name} azalt", modifier = Modifier.size(18.dp))
            }
        }
        Text(
            "%${share.pct}",
            style = MonoNumber.copy(fontWeight = FontWeight.SemiBold),
            color = if (share.editable) MaterialTheme.colorScheme.onSurface else TrackerColors.Income,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.widthIn(min = 56.dp),
        )
        if (share.editable) {
            FilledTonalIconButton(onClick = { onChange((share.pct + STEP).coerceAtMost(100)) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Add, "${share.name} artır", modifier = Modifier.size(18.dp))
            }
        } else {
            Spacer(Modifier.width(36.dp))
        }
    }
}

@Composable
private fun FundRow(
    row: AllocationViewModel.FundRow,
    onAccrue: () -> Unit,
    onPaid: () -> Unit,
    onCancel: () -> Unit,
) {
    var askCancel by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(row.fund.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    "${row.fund.monthsPaid}/${row.fund.months} taksit · vade ${Dates.ddmm(LocalDate.parse(row.fund.dueDate))}" +
                        if (row.lockedInHorizon) " · ufuk içinde, dokunulamaz" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (row.lockedInHorizon) TrackerColors.Reserve else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(Money.format(row.fund.accrued), style = MonoNumber)
                Text("/ ${Money.format(row.fund.total)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        LinearProgressIndicator(
            progress = { (row.fund.accrued.toFloat() / row.fund.total.coerceAtLeast(1)).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        if (row.fund.status == "open") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = onAccrue) { Text("Taksit yatır") }
                TextButton(onClick = onPaid) { Text("Ödendi") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { askCancel = true }) { Text("İptal", color = TrackerColors.Deficit) }
            }
        } else {
            InfoText(if (row.fund.status == "paid") "Ödendi" else "İptal edildi")
        }
    }
    if (askCancel) {
        ConfirmDialog(
            title = "${row.fund.name} iptal edilsin mi?",
            text = "Biriken ${Money.format(row.fund.accrued)} rezervden çıkar ve harcanabilire döner.",
            confirm = "İptal et",
            onConfirm = onCancel,
            onDismiss = { askCancel = false },
        )
    }
}

/** Putting money into a pile, taking it back out, or removing the pile. */
@Composable
private fun AdjustSheet(
    part: AllocationViewModel.Part,
    onDismiss: () -> Unit,
    onApply: (Long) -> Unit,
    onRemove: () -> Unit,
) {
    var amountText by remember { mutableStateOf("") }
    var takingOut by remember { mutableStateOf(false) }
    var askRemove by remember { mutableStateOf(false) }
    val amount = Money.parse(amountText)?.takeIf { it > 0 }
    val after = amount?.let { if (takingOut) part.amount - it else part.amount + it }

    SheetFrame(
        title = part.name,
        subtitle = "Şu an ${Money.format(part.amount)}" + (part.pct?.let { " · gelirin %$it kadarı" } ?: ""),
        onDismiss = onDismiss,
        footer = {
            PrimaryButton(
                if (takingOut) "Çıkar" else "Ekle",
                { onApply(if (takingOut) -amount!! else amount!!) },
                enabled = amount != null && (!takingOut || amount <= part.amount),
            )
            TextButton(onClick = { askRemove = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Bu bölümü kaldır", color = TrackerColors.Deficit)
            }
        },
    ) {
        Segmented(listOf(false, true), takingOut, { if (it) "Çıkar" else "Ekle" }, { takingOut = it })
        AmountField(amountText, { amountText = it }, autoFocus = true)
        after?.let {
            Text(
                "Sonra: ${Money.format(it)}",
                style = MaterialTheme.typography.bodyLarge,
                color = if (it < 0) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurface,
            )
        }
        InfoText(
            "Buraya konan para harcanabilirden düşer, çıkarılan para harcanabilire döner. Nakit değişmez; " +
                "yalnızca paranın neye ayrıldığı değişir.",
        )
    }
    if (askRemove) {
        ConfirmDialog(
            title = "${part.name} kaldırılsın mı?",
            text = "İçindeki ${Money.format(part.amount)} harcanabilire döner ve bu bölüm gelirden pay almayı bırakır. " +
                "Geçmiş kayıtlar silinmez.",
            confirm = "Kaldır",
            onConfirm = onRemove,
            onDismiss = { askRemove = false },
        )
    }
}

/** A new pile, named and given a share. */
@Composable
private fun NewPartSheet(onDismiss: () -> Unit, onCreate: (name: String, pct: Int, kind: String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var pct by remember { mutableIntStateOf(0) }
    var kind by remember { mutableStateOf("guarantee") }

    SheetFrame(
        title = "Yeni bölüm",
        subtitle = "Paranın bir kısmını ayrı tutmak için",
        onDismiss = onDismiss,
        footer = { PrimaryButton("Oluştur", { onCreate(name.trim(), pct, kind) }, enabled = name.isNotBlank()) },
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Ad") },
            placeholder = { Text("Acil durum, araba…") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Türü", style = MaterialTheme.typography.labelLarge)
        Segmented(listOf("guarantee", "investment"), kind, { if (it == "guarantee") "Zorunlu" else "Yatırım" }, { kind = it })
        InfoText(
            if (kind == "guarantee") {
                "Zorunlu: son çare. Harcanamayan bir harcama için en son buradan alınır ve sebep sorulur."
            } else {
                "Yatırım: açık verildiğinde ilk buradan alınır."
            },
        )
        Text("Gelirden payı", style = MaterialTheme.typography.labelLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = { pct = (pct - STEP).coerceAtLeast(0) }) { Icon(Icons.Default.Remove, "Azalt") }
            Text(
                "%$pct",
                style = MonoNumber.copy(fontWeight = FontWeight.SemiBold),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.widthIn(min = 64.dp),
            )
            FilledTonalIconButton(onClick = { pct = (pct + STEP).coerceAtMost(100) }) { Icon(Icons.Default.Add, "Artır") }
            Spacer(Modifier.width(12.dp))
            InfoText(if (pct == 0) "Pay almaz; yalnızca elle koyduğunu tutar." else "Her gelirin %$pct kadarı buraya gider.")
        }
    }
}

private const val STEP = 5

private fun toneOf(kind: AllocationViewModel.Part.Kind): Color = when (kind) {
    AllocationViewModel.Part.Kind.FREE -> TrackerColors.Income
    AllocationViewModel.Part.Kind.COMMITTED -> TrackerColors.Snoozed
    AllocationViewModel.Part.Kind.GUARANTEE -> TrackerColors.Deficit
    AllocationViewModel.Part.Kind.INVESTMENT -> TrackerColors.Reserve
    AllocationViewModel.Part.Kind.SINKING -> TrackerColors.TypePrayer
}

/** A dated payment split across the months to it (D11). */
@Composable
private fun NewFundSheet(
    buckets: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onCreate: (bucketId: String, name: String, totalMinor: Long, due: LocalDate, renewsYearly: Boolean) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var totalText by remember { mutableStateOf("") }
    var due by remember { mutableStateOf(LocalDate.now().plusMonths(3)) }
    var bucketId by remember { mutableStateOf(buckets.firstOrNull()?.first ?: "") }
    var renewsYearly by remember { mutableStateOf(false) }

    val total = Money.parse(totalText)?.takeIf { it > 0 }
    // D11 counts the current month *and* the payment month, so a bill due in
    // three months is saved for across four of them.
    val instalments = java.time.temporal.ChronoUnit.MONTHS.between(
        java.time.YearMonth.now(),
        java.time.YearMonth.from(due),
    ).toInt() + 1
    val instalment = total?.let { it / instalments }
    val lastInstalment = total?.let { it - instalment!! * (instalments - 1) }

    SheetFrame(
        title = "Yeni birikim hedefi",
        subtitle = "Vadesi belli bir ödemeyi aylara böler",
        onDismiss = onDismiss,
        tall = true,
        footer = {
            PrimaryButton(
                "Oluştur",
                { onCreate(bucketId, name.trim(), total!!, due, renewsYearly) },
                enabled = name.isNotBlank() && total != null && bucketId.isNotEmpty(),
            )
        },
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Ad") },
            placeholder = { Text("Tatil, araç sigortası…") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        AmountField(totalText, { totalText = it }, label = "Toplam")
        Text("Vade", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1, 2, 3, 6, 12).forEach { months ->
                val day = LocalDate.now().plusMonths(months.toLong())
                FilterChip(selected = due == day, onClick = { due = day }, label = { Text("$months ay") })
            }
        }
        DateField("Vade günü", due, { due = it }, Modifier.fillMaxWidth(), earliest = LocalDate.now().plusDays(1))
        ToggleRow("Her yıl yenilensin", renewsYearly, { renewsYearly = it }, subtitle = "Ödendiğinde gelecek yılın hedefi kendiliğinden kurulur")
        if (buckets.size > 1) {
            DropdownField(
                label = "Hangi bölümde",
                value = bucketId,
                options = buckets.map { it.first },
                optionLabel = { id -> buckets.first { it.first == id }.second },
                onSelect = { bucketId = it },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (instalment != null) {
            // D11 previewed before anything is written: the instalment is the
            // number the user actually has to live with.
            SectionCard {
                Text("$instalments taksit × ${Money.format(instalment)}", style = MaterialTheme.typography.titleMedium)
                InfoText(
                    "Her ay Taksit yatır'a basınca bu kadar kenara ayrılır ve harcanabilirden düşer; " +
                        "vade günü ${spokenDate(due, withYear = true)}." +
                        if (lastInstalment != null && lastInstalment != instalment) " Son taksit ${Money.format(lastInstalment)}." else "",
                )
            }
        }
    }
}

/**
 * One bill allowance: what it holds now, and which of its bills have arrived.
 * The member list is the explanation — "su ✓ · elektrik ✓ · gaz —" says why
 * the figure is what it is, and what has to happen for the rest to be released.
 */
@Composable
private fun EnvelopeRow(state: MoneyRepository.EnvelopeState, onRemove: () -> Unit) {
    var askRemove by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(state.envelope.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (state.settled) {
                        "hepsi geldi · kalan serbest bırakıldı"
                    } else {
                        "aylık ${Money.format(state.envelope.monthly)} · gelen ${Money.format(state.spent)}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                Money.format(state.reserved),
                style = MonoNumber,
                color = if (state.settled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            TextButton(onClick = { askRemove = true }) { Text("Kaldır") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            state.envelope.memberList.forEach { member ->
                val paid = member in state.paidMembers
                StatusChip(if (paid) "$member ✓" else member, if (paid) TrackerColors.Done else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (askRemove) {
        ConfirmDialog(
            title = "${state.envelope.name} kaldırılsın mı?",
            text = "Zarfın ayırdığı ${Money.format(state.reserved)} harcanabilire döner.",
            confirm = "Kaldır",
            onConfirm = onRemove,
            onDismiss = { askRemove = false },
        )
    }
}

/**
 * Creating one. The members are typed rather than picked from the existing
 * categories, because the first water bill is what creates "su", and the
 * envelope is set up before it.
 */
@Composable
private fun NewEnvelopeSheet(onDismiss: () -> Unit, onCreate: (name: String, monthlyMinor: Long, members: List<String>) -> Unit) {
    var name by remember { mutableStateOf("") }
    var amountText by remember { mutableStateOf("") }
    var membersText by remember { mutableStateOf("") }
    val monthly = Money.parse(amountText)?.takeIf { it > 0 }
    val members = membersText.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    SheetFrame(
        title = "Yeni fatura zarfı",
        subtitle = "Tutarı önceden belli olmayan faturalar için aylık pay",
        onDismiss = onDismiss,
        footer = {
            PrimaryButton("Oluştur", { onCreate(name.trim(), monthly!!, members) }, enabled = name.isNotBlank() && monthly != null && members.isNotEmpty())
        },
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Ad") },
            placeholder = { Text("Su · elektrik · gaz") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        AmountField(amountText, { amountText = it }, label = "Aylık pay")
        OutlinedTextField(
            value = membersText,
            onValueChange = { membersText = it },
            label = { Text("Kapsadığı kategoriler, virgülle") },
            placeholder = { Text("su, elektrik, gaz") },
            modifier = Modifier.fillMaxWidth(),
        )
        InfoText(
            "Gelen her fatura zarftan düşer; hepsi geldiğinde kalan kısım serbest bırakılır, çünkü artık ödenecek bir şey yoktur." +
                if (members.isNotEmpty() && monthly != null) " (${members.size} kalem · ${Money.format(monthly)} aylık)" else "",
        )
    }
}
