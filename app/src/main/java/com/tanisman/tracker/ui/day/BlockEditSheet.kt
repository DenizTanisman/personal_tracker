package com.tanisman.tracker.ui.day

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tanisman.tracker.data.contracts.WeekParser
import com.tanisman.tracker.data.db.entity.BlockEntity
import com.tanisman.tracker.data.repo.TimeWindow
import com.tanisman.tracker.ui.common.Pill
import com.tanisman.tracker.ui.theme.TrackerColors

/**
 * Edit one block by hand.
 *
 * Everything the file owns about a block — when it runs, for how long, what it
 * is called, what kind of thing it is, whether it notifies — with one thing
 * deliberately missing: the state. A block is not marked done from here,
 * because "done" is something that happened and this sheet is about what the
 * block *is*.
 *
 * The window, when there is one, is shown before anything is typed rather than
 * as an error afterwards. A sheet that lets you enter 22:00 for lunch and then
 * refuses it has wasted the typing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockEditSheet(
    block: BlockEntity,
    /** The range this block has to stay inside, if it has one. */
    window: TimeWindow?,
    onDismiss: () -> Unit,
    onSave: (title: String, startMinutes: Int, durationMinutes: Int, type: String, notify: String) -> Unit,
    /** Null for a block that cannot be deleted — a computed prayer. */
    onDelete: (() -> Unit)?,
) {
    var title by remember(block.id) { mutableStateOf(block.title) }
    var hour by remember(block.id) { mutableStateOf(block.start.substringBefore(':')) }
    var minute by remember(block.id) { mutableStateOf(block.start.substringAfter(':')) }
    var duration by remember(block.id) { mutableStateOf(block.durMin.toString()) }
    var type by remember(block.id) { mutableStateOf(block.type) }
    var notify by remember(block.id) { mutableStateOf(block.notify) }
    var confirmingDelete by remember(block.id) { mutableStateOf(false) }

    val startMinutes = (hour.toIntOrNull() ?: -1) * 60 + (minute.toIntOrNull() ?: -1)
    val durationMinutes = duration.toIntOrNull() ?: 0
    val validTime = (hour.toIntOrNull() ?: -1) in 0..23 && (minute.toIntOrNull() ?: -1) in 0..59
    val valid = validTime && durationMinutes > 0 && title.isNotBlank()

    /*
     * Opened at full height, not half.
     *
     * A window note, a title, three number fields, three notification chips,
     * the actions and a delete do not fit in half a screen — and what fell
     * below the fold was Kaydet, so the sheet looked like it had no way to
     * accept the edit.
     */
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Bloğu düzenle", style = MaterialTheme.typography.titleMedium)

            window?.let {
                // Stated up front, not as a refusal afterwards.
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            "${it.label} · ${hhmmOf(it.fromMin)}–${hhmmOf(it.toMin)} arasında olmalı",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "en az ${it.minDurationMin} dakika",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Başlık") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NumberBox(hour, { hour = it.take(2) }, "Saat", Modifier.weight(1f))
                NumberBox(minute, { minute = it.take(2) }, "Dakika", Modifier.weight(1f))
                NumberBox(duration, { duration = it.take(3) }, "Süre (dk)", Modifier.weight(1.3f))
            }

            if (validTime && durationMinutes > 0) {
                Text(
                    "${hhmmOf(startMinutes)} – ${hhmmOf(startMinutes + durationMinutes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // A prayer's type is not a choice — it is computed, and calling it
            // something else would take it out of the window that governs it.
            if (!block.computed) {
                Text("Tür", style = MaterialTheme.typography.labelMedium)
                // Each pill carries the colour that type draws on the day
                // screen, so this doubles as the legend for the stripe beside
                // every row — in the one place where the question comes up.
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    WeekParser.VALID_TYPES.sorted().chunked(3).forEach { rowTypes ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            rowTypes.forEach { candidate ->
                                Pill(
                                    text = typeLabel(candidate),
                                    selected = type == candidate,
                                    tone = typeColor(candidate),
                                ) { type = candidate }
                            }
                        }
                    }
                }
            }

            Text("Bildirim", style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("default" to "Varsayılan", "off" to "Kapalı", "T-10" to "10 dk önce")
                    .forEach { (wire, label) ->
                        Pill(label, selected = notify == wire) { notify = wire }
                    }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Vazgeç") }
                Button(
                    onClick = { onSave(title, startMinutes, durationMinutes, type, notify) },
                    enabled = valid,
                    modifier = Modifier.weight(1f),
                ) { Text("Kaydet") }
            }

            if (!valid) {
                Text(
                    "Saat 00:00–23:59, süre sıfırdan büyük olmalı",
                    style = MaterialTheme.typography.labelSmall,
                    color = TrackerColors.Imminent,
                )
            }

            /*
             * Delete, behind a confirmation.
             *
             * A block removed here does not come back, unless the week is
             * re-imported and the file still declares it — the file owns a
             * block's shape (D-022). That is worth saying before the tap, not
             * after, and it is the sentence the confirmation carries.
             */
            onDelete?.let { delete ->
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                if (!confirmingDelete) {
                    TextButton(onClick = { confirmingDelete = true }) {
                        Text("Bloğu sil", color = TrackerColors.Imminent)
                    }
                } else {
                    Text(
                        "Silinsin mi? Hafta yeniden yüklenirse dosyada duruyorsa geri gelir.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { confirmingDelete = false },
                            modifier = Modifier.weight(1f),
                        ) { Text("Vazgeç") }
                        Button(
                            onClick = delete,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = TrackerColors.Imminent,
                            ),
                            modifier = Modifier.weight(1f),
                        ) { Text("Sil") }
                    }
                }
            }
        }
    }
}

@Composable
private fun NumberBox(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { text -> onChange(text.filter { it.isDigit() }) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

private fun hhmmOf(minutes: Int): String {
    val m = ((minutes % 1440) + 1440) % 1440
    return "%02d:%02d".format(m / 60, m % 60)
}
