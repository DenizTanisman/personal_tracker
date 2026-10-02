package com.tanisman.tracker.ui.contracts

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.contracts.BundledPlans
import com.tanisman.tracker.ui.common.Pill
import com.tanisman.tracker.ui.common.SectionHeader
import com.tanisman.tracker.ui.common.WarningBanner
import com.tanisman.tracker.ui.theme.TrackerColors

@Composable
fun ImportScreen(
    onBack: () -> Unit,
    viewModel: ImportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var pasted by remember { mutableStateOf("") }
    var weeksShown by rememberSaveable { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.loadFrom(it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sözleşme yükle") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Geri") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(
                    "quarter.yaml",
                    selected = state.kind == ImportViewModel.Kind.QUARTER,
                ) { viewModel.setKind(ImportViewModel.Kind.QUARTER) }
                Pill(
                    "week.yaml",
                    selected = state.kind == ImportViewModel.Kind.WEEK,
                ) { viewModel.setKind(ImportViewModel.Kind.WEEK) }
                Pill(
                    "WhatsApp",
                    selected = state.kind == ImportViewModel.Kind.BACKLOG,
                ) { viewModel.setKind(ImportViewModel.Kind.BACKLOG) }
            }

            if (state.kind == ImportViewModel.Kind.BACKLOG) {
                Text(
                    "WhatsApp sohbetini dışa aktar ve buraya yükle. Bağlantının yanındaki " +
                        "mesaj sebep olarak kullanılır; sebebi olmayanlar varsayılan olarak atlanır.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            /*
             * The semester, already written and already validated.
             *
             * Above the file picker because it is the shorter path, and one
             * button rather than nineteen because nineteen rounds of
             * preview-and-confirm is how a plan written in advance ends up
             * never loaded. The weeks are still listed underneath for the
             * evening when only one of them needs reloading. Bundled or
             * picked, they go through the same parser and the same rules.
             */
            if (state.kind == ImportViewModel.Kind.WEEK) {
                val bundled = BundledPlans.all(LocalContext.current)
                SectionHeader("Hazır plan", bundled.size)
                Button(
                    onClick = { viewModel.loadAllBundled() },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Tüm dönemi yükle") }
                Text(
                    BundledPlans.span(LocalContext.current),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { weeksShown = !weeksShown }) {
                    Text(if (weeksShown) "Haftaları gizle" else "Tek hafta yükle")
                }
                if (weeksShown) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.animateContentSize(),
                    ) {
                        bundled.forEach { entry ->
                            OutlinedButton(
                                onClick = { viewModel.loadBundled(entry) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(entry.week)
                                    if (entry.note.isNotEmpty()) {
                                        Text(
                                            entry.note,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { picker.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f),
                ) { Text("Dosya seç") }
                OutlinedButton(
                    onClick = { viewModel.parse(pasted) },
                    enabled = pasted.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) { Text("Metni doğrula") }
            }

            OutlinedTextField(
                value = pasted,
                onValueChange = { pasted = it },
                label = { Text("Ya da buraya yapıştır") },
                minLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )

            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            // Every failing rule at once (§2.2).
            if (state.errors.isNotEmpty()) {
                SectionHeader("Reddedildi", state.errors.size)
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        state.errors.forEach { error ->
                            Text(
                                "• ${error.field}: ${error.message}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
                Text(
                    "Dosya bütün olarak reddedildi; hiçbir şey yazılmadı.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            state.quarterDiff?.let { diff ->
                SectionHeader("Önizleme")
                DiffLine("Çeyrek", diff.contract.quarter)
                DiffLine("Aralık", "${diff.contract.start} → ${diff.contract.end}")
                DiffLine("Ders", "${diff.subjectCount}")
                DiffLine("Kilometre taşı", "${diff.milestoneCount}")
                DiffLine("Tahmini saat", "%.1f / %.1f".format(diff.estimatedHours, diff.budgetHours))
                // C12's open question, settled: a file that fits with nothing
                // to spare gets a warning, not a rejection. Overhead, illness
                // and the weeks that simply go wrong all come out of the same
                // hours, and a plan that consumes the entire budget on paper
                // has already failed by the first bad week. It is still the
                // user's quarter to load.
                if (diff.budgetHours > 0 && diff.estimatedHours / diff.budgetHours > BUDGET_WARN_RATIO) {
                    WarningBanner(
                        // Phrased without a suffix on the number: Turkish
                        // attaches one by how the digits are *read*, and %96
                        // takes "sı" where %90 takes "ı".
                        title = "Bütçe kullanımı %${(diff.estimatedHours / diff.budgetHours * 100).toInt()}",
                        body = "Aksama payı kalmıyor — bir kötü hafta planı geçersiz kılar",
                        tone = TrackerColors.Snoozed,
                    )
                }
                if (diff.replacesQuarter != null) {
                    WarningBanner(
                        title = "Mevcut çeyreğin üzerine yazılacak",
                        tone = TrackerColors.Snoozed,
                    )
                }
                if (diff.completedMilestonesAtRisk > 0) {
                    WarningBanner(
                        title = "${diff.completedMilestonesAtRisk} tamamlanmış kilometre taşı yeni dosyada yok",
                        body = "Yüklersen bu ilerleme görünmez olur",
                        tone = TrackerColors.Deficit,
                    )
                }
                Button(onClick = viewModel::commit, modifier = Modifier.fillMaxWidth()) {
                    Text("Yükle")
                }
            }

            state.weekDiff?.let { diff ->
                SectionHeader("Önizleme")
                DiffLine("Hafta", diff.contract.week)
                DiffLine("Blok", "${diff.blockCount} (mevcut ${diff.existingBlocks})")
                DiffLine("Kesim seviyesi", "${diff.contract.cutLevel}")
                Text(
                    "Namaz blokları dosyadan okunmaz; cihazda hesaplanıp eklenir.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!diff.quarterMatches) {
                    WarningBanner(
                        title = "quarter_ref mevcut çeyrekle eşleşmiyor",
                        tone = TrackerColors.Snoozed,
                    )
                }
                if (diff.unknownRefs.isNotEmpty()) {
                    WarningBanner(
                        title = "${diff.unknownRefs.size} blok bilinmeyen bir ref'e bağlı",
                        body = "Bunlar ilerleme üretmez: ${diff.unknownRefs.take(4).joinToString(", ")}",
                        tone = TrackerColors.Snoozed,
                    )
                }
                Button(onClick = viewModel::commit, modifier = Modifier.fillMaxWidth()) {
                    Text("Yükle")
                }
            }

            state.backlog?.let { backlog ->
                var includeWithoutReason by remember { mutableStateOf(false) }
                var fallback by remember { mutableStateOf("") }

                SectionHeader("Önizleme")
                DiffLine("Mesaj", "${backlog.totalMessages}")
                DiffLine("Aday kalem", "${backlog.candidates.size}")
                DiffLine("Sistem satırı atlandı", "${backlog.skippedSystem}")
                DiffLine("Zaten arşivde", "${backlog.alreadyPresent}")
                DiffLine("Sebebi yok", "${backlog.needingReason}")

                if (backlog.needingReason > 0) {
                    WarningBanner(
                        title = "${backlog.needingReason} kalemin sebebi yok",
                        body = "Sebepsiz bir bağlantı üç hafta sonra gürültüden ayırt edilemez. " +
                            "Varsayılan olarak atlanırlar.",
                        tone = TrackerColors.Snoozed,
                    )
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(
                            checked = includeWithoutReason,
                            onCheckedChange = { includeWithoutReason = it },
                        )
                        Text("Yine de al", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (includeWithoutReason) {
                        OutlinedTextField(
                            value = fallback,
                            onValueChange = { fallback = it },
                            label = { Text("Hepsi için ortak sebep") },
                            placeholder = { Text("WhatsApp arşivi — triyajda karar verilecek") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                backlog.candidates.take(5).forEach { candidate ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text(
                                candidate.text.ifBlank { "(sebep yok)" },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (candidate.needsReason) {
                                    TrackerColors.Snoozed
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            candidate.url?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
                if (backlog.candidates.size > 5) {
                    Text(
                        "… ve ${backlog.candidates.size - 5} tane daha",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Button(
                    onClick = { viewModel.commitBacklog(includeWithoutReason, fallback.trim()) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("İçe aktar") }
            }

            state.committed?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = TrackerColors.Done)
            }
        }
    }
}

@Composable
private fun DiffLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Above this share of the study budget the quarter is flagged as having no slack. */
private const val BUDGET_WARN_RATIO = 0.9
