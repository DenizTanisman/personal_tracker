package com.tanisman.tracker.ui.day

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tanisman.tracker.data.repo.OffplanCategory
import com.tanisman.tracker.ui.common.EmptyNote
import com.tanisman.tracker.ui.common.Pill
import com.tanisman.tracker.ui.common.hhmm
import com.tanisman.tracker.ui.common.minutesToLabel

/**
 * Off-plan logging (C15).
 *
 * Durations are chips at fifteen-minute resolution and there is deliberately no
 * free-text duration field. Asked to type a number, people write 47; asked to
 * pick, they pick 45, and the week's totals stay comparable.
 *
 * When the log displaces a block, the block being given up is named **before**
 * the save, not after.
 */
@Composable
fun OffplanSheet(
    displacingBlockTitle: String?,
    /**
     * Pre-filled duration, in minutes. When a block is being displaced this is
     * how long it has been running, rounded to the chip resolution — the work
     * being logged has most likely been going on for about that long, and a
     * value the user confirms beats one they have to compute.
     */
    initialMinutes: Int = 30,
    onDismiss: () -> Unit,
    onSave: (minutes: Int, category: OffplanCategory, note: String?) -> Unit,
) {
    var minutes by remember(initialMinutes) { mutableIntStateOf(initialMinutes) }
    var category by remember { mutableStateOf(OffplanCategory.REST) }
    var note by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Plan dışı", style = MaterialTheme.typography.titleLarge)

            if (displacingBlockTitle != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                    shape = MaterialTheme.shapes.small,
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Bu bloktan vazgeçiyorsun", style = MaterialTheme.typography.labelSmall)
                        Text(displacingBlockTitle, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            Text("Süre", style = MaterialTheme.typography.labelLarge)
            // Wraps rather than overflowing: six chips do not fit one line on a
            // 1440px screen, and the last one was rendering its label a letter
            // per row.
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                listOf(15, 30, 45, 60, 90, 120).forEach { option ->
                    Pill(
                        text = minutesToLabel(option),
                        selected = minutes == option,
                        onClick = { minutes = option },
                    )
                }
            }

            Text("Kategori", style = MaterialTheme.typography.labelLarge)
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OffplanCategory.entries.forEach { option ->
                    Pill(
                        text = option.label,
                        selected = category == option,
                        onClick = { category = option },
                    )
                }
            }

            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Not (isteğe bağlı)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = { onSave(minutes, category, note.trim().ifEmpty { null }) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Kaydet") }
        }
    }
}

/**
 * The end-of-day gap fill (C16).
 *
 * Every unlogged interval is closable in one tap, and the whole screen is
 * skippable. A mandatory end-of-day ritual is one that gets abandoned in week
 * three, and an abandoned ritual leaves worse data than no ritual.
 */
@Composable
fun GapFillSheet(
    gaps: List<IntRange>,
    onDismiss: () -> Unit,
    onFill: (IntRange, OffplanCategory) -> Unit,
) {
    val filled = remember { mutableStateListOf<Int>() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Günü kapat", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Boş bırak") }
            }
            Spacer(Modifier.height(8.dp))

            if (gaps.isEmpty()) {
                EmptyNote("Kayıtsız aralık yok.")
            } else {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(gaps) { gap ->
                        val done = gap.first in filled
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(
                                "${hhmm(gap.first)} – ${hhmm(gap.last + 1)}  ·  ${minutesToLabel(gap.last - gap.first + 1)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (done) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OffplanCategory.entries.forEach { option ->
                                    Pill(
                                        text = option.label,
                                        selected = false,
                                        onClick = {
                                            if (!done) {
                                                onFill(gap, option)
                                                filled += gap.first
                                            }
                                        },
                                    )
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
