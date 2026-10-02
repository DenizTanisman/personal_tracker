package com.tanisman.tracker.ui.money

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.repo.merchantName
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate

/**
 * Banka ekstresi (D-090), under Ayarlar → Para (D-091).
 *
 * The statement is read, then shown as four answers — already there, paid
 * plans, missing, and in the app but not at the bank — before anything is
 * written. Every change it proposes can be switched off line by line.
 */
@Composable
fun StatementScreen(
    onBack: () -> Unit,
    viewModel: StatementViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var pasting by remember { mutableStateOf(false) }
    var showAllMatched by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
                .getOrNull()?.let(viewModel::loadBytes)
        }
    }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    SubScreen("Banka ekstresi", onBack, snackbar = snackbar) { padding ->
        val preview = state.preview
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (preview == null) {
                item {
                    SectionCard(
                        title = "Ekstreyi aç",
                        subtitle = "Bankanın CSV ekstresi uygulamadaki kayıtlarla tek tek eşleştirilir: eksikler eklenir, " +
                            "ödenmiş planlı ödemeler onaylanır. Hiçbir şey sen onaylamadan yazılmaz.",
                    ) {
                        Button(
                            onClick = { picker.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel", "application/octet-stream")) },
                            enabled = !state.working,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Outlined.FileOpen, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Dosya seç")
                        }
                        OutlinedButton(onClick = { pasting = true }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Metin yapıştır")
                        }
                        InfoText("Sütunlar adlarından tanınır (Tarih, Açıklama, Tutar ya da Borç/Alacak, Bakiye); ; ve , ayraçları, iki sayı yazımı da okunur.")
                    }
                }
                if (history.isNotEmpty()) {
                    item {
                        SectionCard(title = "Önceki mutabakatlar") {
                            history.forEach { s ->
                                Column {
                                    Text(
                                        "${Dates.ddmm(LocalDate.parse(s.from))}–${Dates.ddmm(LocalDate.parse(s.to))} · ${s.lines} satır",
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    InfoText(
                                        "${s.matched} eşleşti · ${s.added} eklendi · ${s.confirmed} onaylandı" +
                                            (s.difference?.let { d -> " · fark ${Money.format(d)}" + if (s.corrected) " (düzeltildi)" else "" } ?: ""),
                                    )
                                }
                            }
                        }
                    }
                }
                return@LazyColumn
            }

            val plan = preview.plan
            item {
                SectionCard(
                    title = "${preview.parsed.lines.size} satır · ${Dates.ddmm(preview.parsed.from!!)}–${Dates.ddmm(preview.parsed.to!!)}",
                    subtitle = if (preview.parsed.skipped.isNotEmpty()) "${preview.parsed.skipped.size} satır okunamadı" else null,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Figure("Eşleşti", "${plan.matched.size}", TrackerColors.Done, modifier = Modifier.weight(1f))
                        Figure("Ödenmiş plan", "${plan.paid.size}", TrackerColors.Primary, modifier = Modifier.weight(1f))
                        Figure("Eksik", "${plan.missing.size}", TrackerColors.Snoozed, modifier = Modifier.weight(1f))
                        Figure("Bankada yok", "${plan.notOnStatement.size}", MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    }
                }
            }

            if (plan.paid.isNotEmpty()) {
                item {
                    SectionCard(title = "Planlı ödeme ödenmiş", subtitle = "Bankanın tarihiyle Ödendi olarak işaretlenir") {
                        plan.paid.forEachIndexed { i, m ->
                            CheckLine(
                                checked = state.confirm.getOrElse(i) { true },
                                onChecked = { viewModel.setConfirm(i, it) },
                                title = "${m.candidate.label} · vadesi ${Dates.ddmm(m.candidate.date)}",
                                detail = "Bankada ${Dates.ddmm(m.line.date)}: ${m.line.description}",
                                amount = m.line.amount,
                            )
                        }
                    }
                }
            }

            item {
                SectionCard(title = "Uygulamada yok", subtitle = "İşaretliler eklenir; kategori tahmin edildi, değiştirebilirsin") {
                    if (plan.missing.isEmpty()) InfoText("Yok — ekstredeki her şey uygulamada var.")
                    plan.missing.forEachIndexed { i, line ->
                        val category = state.categories.getOrNull(i)
                        CheckLine(
                            checked = category != null,
                            onChecked = { on -> viewModel.setCategory(i, if (on) preview.guesses[i] else null) },
                            title = "${Dates.ddmm(line.date)} · ${merchantName(line.description)}",
                            detail = line.description,
                            amount = line.amount,
                        )
                        if (category != null) {
                            DropdownField(
                                "Kategori",
                                category,
                                (categories + category).distinct(),
                                { viewModel.setCategory(i, it) },
                                Modifier.fillMaxWidth().padding(start = 48.dp),
                            )
                        }
                    }
                }
            }

            item {
                SectionCard(title = "Eşleşti", subtitle = "Uygulamada zaten var; dokunulmaz") {
                    val shown = if (showAllMatched) plan.matched else plan.matched.take(6)
                    shown.forEach { m ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("✓", color = TrackerColors.Done, modifier = Modifier.width(24.dp))
                            OneLine("${Dates.ddmm(m.line.date)} · ${m.candidate.label}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Text(Money.format(m.line.amount, withSign = true), style = MonoNumber)
                        }
                    }
                    if (plan.matched.size > 6) {
                        TextButton(onClick = { showAllMatched = !showAllMatched }) {
                            Text(if (showAllMatched) "Daha az" else "Tümünü göster (${plan.matched.size})")
                        }
                    }
                }
            }

            if (plan.notOnStatement.isNotEmpty()) {
                item {
                    SectionCard(title = "Ekstrede yok", subtitle = "Uygulamada var, bankada yok: elden ödemeler ya da yanlış kayıtlar. Değiştirilmez.") {
                        plan.notOnStatement.forEach { c ->
                            Row {
                                OneLine("${Dates.ddmm(c.date)} · ${c.label}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Text(Money.format(c.amount, withSign = true), style = MonoNumber)
                            }
                        }
                    }
                }
            }

            preview.parsed.closingBalance?.let { closing ->
                item {
                    val diff = closing - preview.afterApply
                    SectionCard(title = "Bakiye") {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Figure("Ekstre", Money.format(closing), modifier = Modifier.weight(1f))
                            Figure("Uygulama", Money.format(preview.afterApply), modifier = Modifier.weight(1f))
                            Figure("Fark", Money.format(diff, withSign = true), if (diff == 0L) TrackerColors.Done else TrackerColors.Snoozed, modifier = Modifier.weight(1f))
                        }
                        if (diff != 0L) {
                            InfoText("Uygulamadaki nakit bu hesaptan fazlasını tutuyorsa (cüzdan, başka hesap) fark normaldir.")
                            ToggleRow("Farkı düzeltme kaydıyla kapat", state.correct, viewModel::setCorrect)
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton("Mutabakatı tamamla", viewModel::apply, enabled = !state.working)
                    TextButton(onClick = viewModel::discard, modifier = Modifier.fillMaxWidth()) { Text("Vazgeç") }
                }
            }
        }
    }

    if (pasting) {
        var text by remember { mutableStateOf("") }
        SheetFrame(
            title = "Ekstre metni",
            subtitle = "Bankadan kopyaladığın satırları yapıştır",
            onDismiss = { pasting = false },
            tall = true,
            footer = { PrimaryButton("Oku", { pasting = false; viewModel.load(text) }, enabled = text.isNotBlank()) },
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("Tarih;Açıklama;Tutar;Bakiye\n20.09.2026;MIGROS;-245,90;19.754,10") },
                minLines = 10,
                textStyle = MonoNumber,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun CheckLine(checked: Boolean, onChecked: (Boolean) -> Unit, title: String, detail: String, amount: Long) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChecked)
        Column(Modifier.weight(1f)) {
            OneLine(title, style = MaterialTheme.typography.bodyLarge)
            OneLine(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            Money.format(amount, withSign = true),
            style = MonoNumber.copy(fontWeight = FontWeight.SemiBold),
            color = if (amount > 0) TrackerColors.Income else MaterialTheme.colorScheme.onSurface,
        )
    }
}
