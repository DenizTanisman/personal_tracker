package com.tanisman.tracker.ui.money

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tanisman.tracker.data.repo.isSystemJournal
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate

/**
 * The sheets a ledger row opens: first what can be done to it, then one
 * question each about the thing chosen.
 *
 * Kept apart from the entry sheet, which asks about a row that does not exist
 * yet — the two share fields but not their answers.
 */

/**
 * A row, tapped (D-091): what it is, in large type, and what can be done to
 * it as a list — the answer most rows get as the one button, the rest below
 * it with a word each on when to use them, and the two that cannot be taken
 * back in red and asked about first.
 */
@Composable
fun RowSheet(
    row: MoneyViewModel.LedgerRow,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onConfirmAtAmount: () -> Unit,
    onEdit: () -> Unit,
    onSnooze: () -> Unit,
    onSkip: () -> Unit,
    onStopRule: () -> Unit,
    onTag: () -> Unit,
    onRefund: () -> Unit,
    onReverse: () -> Unit,
) {
    val j = row.journal
    val pending = j.status in setOf("scheduled", "due")
    val posted = j.status == "posted" || j.status == "uncovered"
    val system = isSystemJournal(j.id)
    val date = LocalDate.parse(j.date)
    var askReverse by remember { mutableStateOf(false) }
    var askStop by remember { mutableStateOf(false) }
    val isSubscription = row.category == "Abonelik"

    val (status, tone) = when {
        j.status == "uncovered" -> "Karşılıksız" to TrackerColors.Deficit
        j.status == "skipped" -> "Atlandı" to MaterialTheme.colorScheme.onSurfaceVariant
        j.reversesJournalId != null -> "İade" to TrackerColors.Income
        row.overdue -> "Gecikmiş" to TrackerColors.Deficit
        pending -> "Planlı" to TrackerColors.Snoozed
        row.isIncome -> "Geldi" to TrackerColors.Income
        else -> "Ödendi" to TrackerColors.Done
    }
    val title = j.note?.takeIf { it.startsWith(row.category) } ?: row.category
    val note = j.note?.takeIf { !it.startsWith(row.category) }

    SheetFrame(title = title, subtitle = spokenDate(date, withYear = true), onDismiss = onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                Money.format(row.net, withSign = row.isIncome),
                style = MonoNumber.copy(fontSize = 32.sp, fontWeight = FontWeight.SemiBold),
                color = if (row.isIncome) TrackerColors.Income else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            StatusChip(status, tone)
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }

        val facts = buildList {
            row.tags.forEach { add("#$it") }
            if (row.reconciled) add("bankada görüldü ✓")
            if (j.flexible) add("esnek")
            if (j.snoozeCount > 0) add("${j.snoozeCount} kez ertelendi")
            if (j.recurringRuleId != null) add("tekrarlanan")
        }
        if (facts.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                facts.forEach { StatusChip(it, MaterialTheme.colorScheme.primary) }
            }
        }
        // D-086 — what the one payment was made of.
        if (row.isSplit) {
            SectionCard(title = "Parçalar") {
                row.parts.forEach { part ->
                    Row {
                        Text(part.category, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(Money.format(part.amount), style = MonoNumber)
                    }
                }
            }
        }
        if (j.status == "uncovered") {
            InfoText("Rezervler yetmediği için sistem dışı borçla ödendi.", TrackerColors.Deficit)
        }

        if (pending) {
            PrimaryButton(
                when {
                    j.recurringRuleId != null -> "Ödendi · sonraki ay planlanır"
                    row.isIncome -> "Geldi"
                    else -> "Ödendi"
                },
                onConfirm,
            )
        }

        Column {
            if (pending && !system) {
                ActionItem(
                    Icons.Outlined.Tune,
                    if (row.isIncome) "Farklı tutar geldi" else "Farklı tutarla öde",
                    "Beklenenden az ya da çok; kalanı sonraya planla",
                    onClick = onConfirmAtAmount,
                )
                ActionItem(Icons.Outlined.Edit, "Düzenle", "Tutar, tarih, açıklama ya da sil", onClick = onEdit)
            }
            if (row.canSnooze) {
                ActionItem(Icons.Outlined.Snooze, "Ertele", "Bir gün ileri · ${3 - j.snoozeCount} hak kaldı", onClick = onSnooze)
            }
            if (pending) {
                ActionItem(Icons.Outlined.SkipNext, "Atla", "Bu sefer olmayacak; Ödenmezler'den çıkar", onClick = onSkip)
            }
            if (posted && j.reversesJournalId == null && j.kind != "transfer") {
                ActionItem(Icons.AutoMirrored.Outlined.Undo, "İade", "Bir kısmı ya da tamamı geri geldi", onClick = onRefund)
            }
            if (!system) {
                ActionItem(Icons.Outlined.Sell, "Etiketle", "Bir projeye ya da yolculuğa bağla", onClick = onTag)
            }
            if (pending && j.recurringRuleId != null) {
                ActionItem(
                    Icons.Outlined.EventBusy,
                    if (isSubscription) "Aboneliği iptal et" else "Tekrarı durdur",
                    "Bu ay ve sonrası planlanmaz; geçmiş kalır",
                    tone = TrackerColors.Deficit,
                    danger = true,
                    onClick = { askStop = true },
                )
            }
            if (posted) {
                ActionItem(
                    Icons.Outlined.Replay,
                    "Ters kayıt",
                    "Kaydı tamamen geri al (silinmez, karşılığı yazılır)",
                    tone = TrackerColors.Deficit,
                    danger = true,
                    onClick = { askReverse = true },
                )
            }
        }
    }

    if (askReverse) {
        ConfirmDialog(
            title = "Ters kayıt yazılsın mı?",
            text = "${row.category} · ${Money.format(kotlin.math.abs(row.net))}. Kayıt silinmez; karşılığı yazılır " +
                "ve bakiye eski haline döner.",
            confirm = "Ters kayıt",
            onConfirm = onReverse,
            onDismiss = { askReverse = false },
        )
    }
    if (askStop) {
        ConfirmDialog(
            title = if (isSubscription) "Abonelik iptal edilsin mi?" else "Tekrar durdurulsun mu?",
            text = "Bu ayki ödeme atlanır ve sonraki aylar planlanmaz. Ödenmiş aylar kayıtta kalır.",
            confirm = if (isSubscription) "İptal et" else "Durdur",
            onConfirm = onStopRule,
            onDismiss = { askStop = false },
        )
    }
}

/** D-083 — a payment not yet made: its amount, its date, its note, or gone. */
@Composable
fun EditScheduledSheet(
    row: MoneyViewModel.LedgerRow,
    onDismiss: () -> Unit,
    onSave: (amount: Long, date: LocalDate, note: String?) -> Unit,
    onDelete: () -> Unit,
) {
    var amountText by remember { mutableStateOf(Money.format(kotlin.math.abs(row.net)).removeSuffix(" ₺")) }
    var date by remember { mutableStateOf(LocalDate.parse(row.journal.date)) }
    var note by remember { mutableStateOf(row.journal.note.orEmpty()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val amount = Money.parse(amountText)?.takeIf { it > 0 }

    SheetFrame(
        title = "Planlı kaydı düzenle",
        subtitle = row.category,
        onDismiss = onDismiss,
        footer = {
            PrimaryButton("Kaydet", { onSave(amount!!, date, note) }, enabled = amount != null)
            TextButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Bu planı sil", color = TrackerColors.Deficit)
            }
        },
    ) {
        AmountField(amountText, { amountText = it })
        DateField("Tarih", date, { date = it }, Modifier.fillMaxWidth())
        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text("Açıklama") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (row.journal.recurringRuleId != null) {
            InfoText("Yalnız bu ayki ödeme değişir. Sonraki aylar için Sabit kalemler'den kalemin kendisini düzenle.")
        }
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = "Bu planlı kayıt silinsin mi?",
            text = "${row.category} · ${Money.format(kotlin.math.abs(row.net))} · " +
                "${spokenDate(LocalDate.parse(row.journal.date))}. Ödenmemiş bir plan olduğu için iz bırakmadan kalkar.",
            confirm = "Sil",
            onConfirm = onDelete,
            onDismiss = { confirmDelete = false },
        )
    }
}

/**
 * D-085 — paid, but not at the amount expected.
 *
 * Less than expected asks what happens to the rest: another plan on a day of
 * its own, or let go. More than expected needs no question; the row is paid
 * at what was paid.
 */
@Composable
fun ConfirmAtAmountSheet(
    row: MoneyViewModel.LedgerRow,
    onDismiss: () -> Unit,
    onConfirm: (actual: Long, remainderOn: LocalDate?) -> Unit,
) {
    val expected = kotlin.math.abs(row.net)
    var amountText by remember { mutableStateOf(Money.format(expected).removeSuffix(" ₺")) }
    var keepRest by remember { mutableStateOf(true) }
    val due = LocalDate.parse(row.journal.date)
    var restOn by remember { mutableStateOf(if (due > LocalDate.now()) due else LocalDate.now().plusDays(7)) }
    val actual = Money.parse(amountText)?.takeIf { it > 0 }
    val short = actual != null && actual < expected

    SheetFrame(
        title = if (row.isIncome) "Farklı tutar geldi" else "Farklı tutarla öde",
        subtitle = "${row.category} · beklenen ${Money.format(expected)}",
        onDismiss = onDismiss,
        footer = {
            PrimaryButton("Onayla", { onConfirm(actual!!, if (short && keepRest) restOn else null) }, enabled = actual != null)
        },
    ) {
        AmountField(
            amountText,
            { amountText = it },
            label = if (row.isIncome) "Gelen tutar" else "Ödenen tutar",
            autoFocus = true,
        )
        if (actual != null && actual > expected) {
            InfoText("Beklenenden ${Money.format(actual - expected)} fazla; kayıt ödenen tutarla kapanır.")
        }
        if (short) {
            SectionCard(title = "Kalan ${Money.format(expected - actual!!)}") {
                Segmented(
                    options = listOf(true, false),
                    selected = keepRest,
                    label = { if (it) (if (row.isIncome) "Sonra gelecek" else "Sonra ödenecek") else "Kalanı kapat" },
                    onSelect = { keepRest = it },
                )
                if (keepRest) {
                    DateField("Kalanın tarihi", restOn, { restOn = it }, Modifier.fillMaxWidth(), earliest = LocalDate.now())
                } else {
                    InfoText("Fark bekleniyor olmaktan çıkar; kayıt ödenen tutarla kapanır.")
                }
            }
        }
    }
}

/** D-089 — the tags on one row, the whole set. */
@Composable
fun TagSheet(
    row: MoneyViewModel.LedgerRow,
    choices: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    var text by remember { mutableStateOf(row.tags.joinToString(", ")) }
    SheetFrame(
        title = "Etiketle",
        subtitle = "${row.category} · ${Money.format(kotlin.math.abs(row.net))} · ${spokenDate(LocalDate.parse(row.journal.date))}",
        onDismiss = onDismiss,
        footer = { PrimaryButton("Kaydet", { onSave(com.tanisman.tracker.data.repo.parseTags(text)) }) },
    ) {
        TagField(text, { text = it }, (choices + row.tags).distinct())
        InfoText("Bir projenin etiketini seçersen bu kayıt o projenin toplamına girer (Dağılım → Projeler).")
    }
}

/** D-085 — part of a paid row back, never more than is left of it. */
@Composable
fun RefundSheet(
    row: MoneyViewModel.LedgerRow,
    refundable: Long?,
    onDismiss: () -> Unit,
    onRefund: (amount: Long, on: LocalDate) -> Unit,
) {
    var amountText by remember { mutableStateOf("") }
    var on by remember { mutableStateOf(LocalDate.now()) }
    val amount = Money.parse(amountText)?.takeIf { it > 0 }
    val tooMuch = amount != null && refundable != null && amount > refundable

    SheetFrame(
        title = "İade",
        subtitle = "${row.category} · ${Money.format(kotlin.math.abs(row.net))}" +
            (refundable?.let { " · iade edilebilir ${Money.format(it)}" } ?: ""),
        onDismiss = onDismiss,
        footer = { PrimaryButton("İade et", { onRefund(amount!!, on) }, enabled = amount != null && !tooMuch) },
    ) {
        AmountField(
            amountText,
            { amountText = it },
            label = "İade tutarı",
            autoFocus = true,
            isError = tooMuch,
            supporting = if (tooMuch) "Kalan iade edilebilir tutarı aşıyor" else null,
        )
        refundable?.takeIf { it > 0 }?.let { left ->
            OutlinedButton(onClick = { amountText = Money.format(left).removeSuffix(" ₺") }, modifier = Modifier.fillMaxWidth()) {
                Text("Tamamını iade et (${Money.format(left)})")
            }
        }
        DateField("İade tarihi", on, { on = it }, Modifier.fillMaxWidth(), latest = LocalDate.now())
        InfoText("İade, kaydın kategorisinden ve etiketli olduğu projeden düşer.")
    }
}
