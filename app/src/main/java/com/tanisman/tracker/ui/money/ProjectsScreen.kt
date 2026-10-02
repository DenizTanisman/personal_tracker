package com.tanisman.tracker.ui.money

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate

/**
 * Dağılım → Projeler (D-089, D-091).
 *
 * A project is a tag with a budget: every row tagged with it counts, whatever
 * its category, and refunds of those rows count back. It is opened and read
 * on the same tab — it used to be opened on one screen and counted on another.
 */
@Composable
fun ProjectsContent(
    snackbar: SnackbarHostState,
    viewModel: ProjectsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SectionCard(
                title = "Bir iş için ne harcandı?",
                subtitle = "Tatil, taşınma, doğum günü: proje bir etikettir ve bütçesi vardır. Kayıtları etiketledikçe " +
                    "kategorisi ne olursa olsun buraya toplanır.",
            ) {
                Button(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Yeni proje")
                }
            }
        }

        if (state.running.isNotEmpty()) {
            item { SectionHeader("Süren", count = state.running.size) }
            items(state.running, key = { "r-" + it.project.tag }) { report ->
                ProjectCard(report) { viewModel.open(report) }
            }
        } else if (!state.loading) {
            item { EmptyNote("Süren proje yok.") }
        }

        if (state.closed.isNotEmpty()) {
            item { SectionHeader("Kapanan", count = state.closed.size) }
            items(state.closed, key = { "c-" + it.project.tag }) { report ->
                ProjectCard(report) { viewModel.open(report) }
            }
        }

        if (state.tags.isNotEmpty()) {
            item {
                SectionCard(title = "Diğer etiketler", subtitle = "Projesi olmayan etiketler ve toplamları") {
                    state.tags.forEach { tag ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("#${tag.tag}", style = MaterialTheme.typography.bodyLarge)
                                InfoText(
                                    "${tag.journals} kayıt" + tag.byCategory.take(3).joinToString("") { " · ${it.first} ${Money.format(it.second)}" },
                                )
                            }
                            Text(Money.format(tag.spent), style = MonoNumber)
                        }
                    }
                }
            }
        }
    }

    if (creating) {
        NewProjectSheet(
            onDismiss = { creating = false },
            onCreate = { name, budget, endsOn ->
                viewModel.create(name, budget, endsOn)
                creating = false
            },
        )
    }

    state.open?.let { report ->
        ProjectSheet(
            report = report,
            onDismiss = { viewModel.open(null) },
            onClose = { closed -> viewModel.close(report.project.tag, closed) },
            onBudget = { viewModel.setBudget(report.project.tag, it) },
        )
    }
}

@Composable
private fun NewProjectSheet(onDismiss: () -> Unit, onCreate: (name: String, budget: Long, endsOn: LocalDate?) -> Unit) {
    var name by remember { mutableStateOf("") }
    var budgetText by remember { mutableStateOf("") }
    var hasEnd by remember { mutableStateOf(false) }
    var endsOn by remember { mutableStateOf(LocalDate.now().plusMonths(1)) }
    val tag = com.tanisman.tracker.data.repo.normaliseTag(name)

    SheetFrame(
        title = "Yeni proje",
        onDismiss = onDismiss,
        footer = {
            PrimaryButton(
                "Projeyi aç",
                { onCreate(name, Money.parse(budgetText) ?: 0L, endsOn.takeIf { hasEnd }) },
                enabled = name.isNotBlank(),
            )
        },
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Ad") },
            placeholder = { Text("Tatil 2026") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        tag?.let { InfoText("Kayıtları #$it etiketiyle işaretle; bu projeye toplanır.") }
        AmountField(budgetText, { budgetText = it }, label = "Bütçe (isteğe bağlı)")
        ToggleRow("Bitiş tarihi var", hasEnd, { hasEnd = it })
        if (hasEnd) DateField("Bitiş", endsOn, { endsOn = it }, Modifier.fillMaxWidth(), earliest = LocalDate.now())
    }
}

@Composable
private fun ProjectCard(report: MoneyRepository.ProjectReport, onClick: () -> Unit) {
    val p = report.project
    val over = p.budget > 0 && report.spent > p.budget
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    InfoText(
                        "#${p.tag} · ${report.journals.size} kayıt" +
                            (p.endsOn?.let { " · bitiş ${Dates.ddmm(LocalDate.parse(it))}" } ?: "") +
                            (p.closedAt?.let { " · kapandı ${Dates.ddmm(LocalDate.parse(it))}" } ?: ""),
                    )
                }
                Text(
                    Money.format(report.spent),
                    style = MonoNumber.copy(fontWeight = FontWeight.SemiBold),
                    color = if (over) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurface,
                )
            }
            if (p.budget > 0) {
                LinearProgressIndicator(
                    progress = { (report.spent.toFloat() / p.budget).coerceIn(0f, 1f) },
                    color = if (over) TrackerColors.Deficit else TrackerColors.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "bütçe ${Money.format(p.budget)} · " + if (over) "${Money.format(-report.left)} aşıldı" else "${Money.format(report.left)} kaldı",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (over) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ProjectSheet(
    report: MoneyRepository.ProjectReport,
    onDismiss: () -> Unit,
    onClose: (Boolean) -> Unit,
    onBudget: (Long) -> Unit,
) {
    val p = report.project
    var budgetText by remember(p.budget) { mutableStateOf(if (p.budget > 0) Money.format(p.budget).removeSuffix(" ₺") else "") }
    val budget = Money.parse(budgetText)?.takeIf { it >= 0 }

    SheetFrame(
        title = p.name,
        subtitle = "#${p.tag} · ${report.journals.size} kayıt" + (p.closedAt?.let { " · kapandı" } ?: ""),
        onDismiss = onDismiss,
        tall = true,
        footer = {
            if (p.closedAt == null) {
                PrimaryButton("Projeyi kapat", { onClose(true) })
            } else {
                OutlinedButton(onClick = { onClose(false) }, modifier = Modifier.fillMaxWidth()) { Text("Yeniden aç") }
            }
        },
    ) {
        SectionCard {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Figure("Harcanan", Money.format(report.spent), modifier = Modifier.weight(1f))
                if (p.budget > 0) {
                    Figure("Bütçe", Money.format(p.budget), modifier = Modifier.weight(1f))
                    Figure(
                        if (report.left >= 0) "Kalan" else "Aşım",
                        Money.format(kotlin.math.abs(report.left)),
                        tone = if (report.left >= 0) TrackerColors.Income else TrackerColors.Deficit,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        if (report.byCategory.isNotEmpty()) {
            SectionCard(title = "Kategoriye göre") {
                report.byCategory.forEach { (category, spent) ->
                    Row {
                        Text(category, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(Money.format(spent), style = MonoNumber)
                    }
                }
            }
        }
        SectionCard(title = "Bütçe") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AmountField(budgetText, { budgetText = it }, Modifier.weight(1f), label = "Bütçe")
                FilledTonalButton(onClick = { onBudget(budget ?: 0L) }, enabled = (budget ?: 0L) != p.budget) { Text("Kaydet") }
            }
        }
        if (report.journals.isNotEmpty()) {
            SectionCard(title = "Kayıtlar", subtitle = "İadeler eksi olarak görünür") {
                report.journals.forEach { j ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(Dates.ddmm(LocalDate.parse(j.date)), style = MonoNumber, modifier = Modifier.width(60.dp))
                        OneLine(j.note ?: j.kind, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        if (j.status == "scheduled" || j.status == "due") StatusChip("planlı", TrackerColors.Snoozed)
                        report.spentBy[j.id]?.takeIf { it != 0L }?.let {
                            Text(
                                " " + Money.format(it),
                                style = MonoNumber,
                                color = if (it < 0) TrackerColors.Income else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}
