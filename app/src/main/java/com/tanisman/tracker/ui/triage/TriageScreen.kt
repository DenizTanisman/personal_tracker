package com.tanisman.tracker.ui.triage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.repo.Outcome
import com.tanisman.tracker.data.repo.Priority
import com.tanisman.tracker.ui.common.Dates
import com.tanisman.tracker.ui.common.EmptyNote
import com.tanisman.tracker.ui.common.Pill
import com.tanisman.tracker.ui.common.SectionHeader
import java.time.LocalDate

/**
 * Triage (C6).
 *
 * Five decisions per item, and the save button only lights when the two that
 * cannot be inferred — outcome and priority — have been made. Everything else
 * has a sensible absence: no topic, no date, keep the link.
 */
@Composable
fun TriageScreen(
    onFinished: () -> Unit,
    viewModel: TriageViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var newTopic by remember { mutableStateOf("") }
    var showDatePicker by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    val item = state.current
    if (item == null) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            EmptyNote("Triyaj kuyruğu boş.")
            TextButton(onClick = onFinished, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Geri dön")
            }
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${state.index + 1} / ${state.queue.size}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.currentWasSkipped) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "tekrar geldi",
                    style = MaterialTheme.typography.labelSmall,
                    color = com.tanisman.tracker.ui.theme.TrackerColors.Snoozed,
                )
            }
            Spacer(Modifier.weight(1f))
            // C7 — bulk mode for the initial backlog import.
            Pill(
                text = "Toplu mod",
                selected = state.bulkMode,
                onClick = viewModel::toggleBulk,
            )
        }
        LinearProgressIndicator(
            progress = { (state.index.toFloat() / state.queue.size.coerceAtLeast(1)) },
            modifier = Modifier.fillMaxWidth(),
        )

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            Text(item.why, style = MaterialTheme.typography.titleMedium)
            item.summary?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item.url?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.enrichState == "failed") {
                Text(
                    "Sayfa okunamadı — kendi notunla devam et",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (state.bulkMode) {
                SectionHeader("Bu ekrandakiler", state.bulkSelection.size)
                Text(
                    "Aşağıdaki kararlar seçili olanların hepsine uygulanır. " +
                        "Bu ekrana sığmayanlar sırada bekler.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.bulkBatch.forEach { batchItem ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.toggleBulkItem(batchItem.id) },
                    ) {
                        Checkbox(
                            checked = batchItem.id in state.bulkSelection,
                            onCheckedChange = { viewModel.toggleBulkItem(batchItem.id) },
                        )
                        Text(
                            batchItem.why,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            SectionHeader("Ne bu?")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Outcome.entries.forEach { outcome ->
                    Pill(
                        text = when (outcome) {
                            Outcome.TASK -> "İş"
                            Outcome.REFERENCE -> "Kaynak"
                            Outcome.EVENT -> "Etkinlik"
                            Outcome.IDEA -> "Fikir"
                        },
                        selected = state.draft.outcome == outcome,
                        onClick = { viewModel.setOutcome(outcome) },
                    )
                }
            }

            if (item.url != null) {
                SectionHeader("Bağlantı")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Tut", selected = state.draft.keepLink) { viewModel.setKeepLink(true) }
                    Pill("At", selected = !state.draft.keepLink) { viewModel.setKeepLink(false) }
                }
            }

            SectionHeader("Konu")
            FlowRowChips(
                options = state.topicChoices,
                selected = state.draft.topic,
                onSelect = { viewModel.setTopic(if (state.draft.topic == it) null else it) },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newTopic,
                    onValueChange = { newTopic = it },
                    label = { Text("Yeni konu") },
                    singleLine = true,
                    // A predictive keyboard turns "yazilim" into "yazılım
                    // mühendisliği". A topic is a short stable label that the
                    // whole archive is filed under, so autocorrect here does
                    // more harm than a typo would.
                    keyboardOptions = KeyboardOptions(
                        autoCorrect = false,
                        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None,
                    ),
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        viewModel.addTopic(newTopic)
                        newTopic = ""
                        // Adding a topic finishes that sub-task. Leaving the
                        // keyboard up hides the priority chips and the save
                        // button behind it, with nothing to say they are there.
                        focusManager.clearFocus()
                        keyboard?.hide()
                    },
                    enabled = newTopic.isNotBlank(),
                ) { Text("Ekle") }
            }

            if (state.draft.topic != null) {
                SectionHeader("Alt konu")
                FlowRowChips(
                    options = state.subtopics,
                    selected = state.draft.subtopic,
                    onSelect = { viewModel.setSubtopic(if (state.draft.subtopic == it) null else it) },
                )
            }

            SectionHeader("Öncelik")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Priority.entries.forEach { p ->
                    Pill(
                        text = when (p) {
                            Priority.HIGH -> "Yüksek"
                            Priority.MEDIUM -> "Orta"
                            Priority.LOW -> "Düşük"
                        },
                        selected = state.draft.priority == p,
                        onClick = { viewModel.setPriority(p) },
                    )
                }
            }

            SectionHeader("Tarih")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill("Yok", selected = state.draft.expiry == null) { viewModel.setExpiry(null) }
                listOf(3L, 7L, 30L).forEach { days ->
                    val date = LocalDate.now().plusDays(days)
                    Pill(
                        text = "$days gün",
                        selected = state.draft.expiry == date,
                        onClick = { viewModel.setExpiry(date) },
                    )
                }
                TextButton(onClick = { showDatePicker = true }) {
                    Text(state.draft.expiry?.let { Dates.ddmm(it) } ?: "Seç")
                }
            }

            Spacer(Modifier.height(80.dp))
        }

        Surface(tonalElevation = 3.dp) {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.bulkMode) {
                    Button(
                        onClick = viewModel::commitBulk,
                        enabled = state.draft.complete && state.bulkSelection.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) { Text("${state.bulkSelection.size} kalemi kaydet") }
                } else {
                    OutlinedButton(
                        onClick = viewModel::skip,
                        enabled = state.queue.size > 1,
                        modifier = Modifier.weight(1f),
                    ) { Text("Sona at") }
                    Button(
                        onClick = viewModel::commit,
                        enabled = state.draft.complete,
                        modifier = Modifier.weight(2f),
                    ) { Text("Kaydet ve devam") }
                }
            }
        }
    }

    if (showDatePicker) {
        val pickerState = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let {
                        viewModel.setExpiry(
                            java.time.Instant.ofEpochMilli(it)
                                .atZone(java.time.ZoneOffset.UTC)
                                .toLocalDate(),
                        )
                    }
                    showDatePicker = false
                }) { Text("Tamam") }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("Vazgeç") } },
        ) { DatePicker(state = pickerState) }
    }

    state.quotaPrompt?.let { prompt ->
        ModalBottomSheet(onDismissRequest = viewModel::dismissQuota) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
                Text("Yüksek öncelik dolu", style = MaterialTheme.typography.titleLarge)
                Text(
                    "En fazla ${prompt.quota} kalem. Hangisi düşsün?",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                prompt.current.sortedBy { it.lastTouchedAt }.forEach { existing ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable { viewModel.resolveQuota(existing.id) },
                    ) {
                        Text(
                            existing.why,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Chips that wrap. Kept local because it is the only place the app needs one. */
@Composable
private fun FlowRowChips(options: List<String>, selected: String?, onSelect: (String) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (options.isEmpty()) {
            Text(
                "Henüz yok",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        options.forEach { option ->
            Pill(text = option, selected = selected == option, onClick = { onSelect(option) })
        }
    }
}
