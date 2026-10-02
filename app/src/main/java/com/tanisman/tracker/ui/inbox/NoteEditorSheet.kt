package com.tanisman.tracker.ui.inbox

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import com.tanisman.tracker.data.repo.Outcome
import com.tanisman.tracker.data.repo.Priority
import com.tanisman.tracker.data.repo.TITLE_MAX
import com.tanisman.tracker.ui.common.FolderPicker
import com.tanisman.tracker.ui.common.Pill
import com.tanisman.tracker.ui.common.SectionCard
import com.tanisman.tracker.ui.common.SheetFrame

/**
 * Writing a note inside the app, in the folder you were looking at.
 *
 * Until now the only ways in were the share sheet and the bubble, both of which
 * start from something in another app. There was nowhere to simply write
 * something down — and a notebook you can only write in by sharing a link from
 * elsewhere is not a notebook.
 *
 * On [SheetFrame], which matters most here: this sheet exists to be typed into,
 * and before the move the keyboard covered Kaydet. The frame pins the footer
 * above the keyboard, and the decisions underneath the note are grouped into
 * cards rather than announced by shouting labels.
 */
@Composable
fun NoteEditorSheet(
    topics: List<String>,
    presetTopic: String?,
    presetSubtopic: String?,
    subtopicsOf: (String) -> List<String>,
    onDismiss: () -> Unit,
    onSave: (
        title: String,
        note: String?,
        topic: String?,
        subtopic: String?,
        outcome: Outcome?,
        priority: Priority?,
        expiry: LocalDate?,
    ) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var topic by remember { mutableStateOf(presetTopic) }
    var subtopic by remember { mutableStateOf(presetSubtopic) }
    var outcome by remember { mutableStateOf<Outcome?>(null) }
    var priority by remember { mutableStateOf<Priority?>(null) }
    var expiry by remember { mutableStateOf<LocalDate?>(null) }

    SheetFrame(
        title = "Yeni not",
        onDismiss = onDismiss,
        tall = true,
        footer = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) { Text("Vazgeç") }
                Button(
                    onClick = {
                        onSave(
                            title.trim(),
                            note.trim().ifEmpty { null },
                            topic,
                            subtopic,
                            outcome,
                            priority,
                            expiry,
                        )
                    },
                    enabled = title.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) { Text("Kaydet") }
            }
        },
    ) {
        OutlinedTextField(
            value = title,
            onValueChange = { if (it.length <= TITLE_MAX) title = it },
            label = { Text("Başlık") },
            supportingText = { Text("${TITLE_MAX - title.length} karakter kaldı") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text("Not") },
            placeholder = { Text("İstediğin kadar uzun") },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
            ),
            minLines = 8,
            modifier = Modifier.fillMaxWidth(),
        )

        // Under the note, in the same screen and the same save. A note written
        // here used to land in "karar bekliyor" and have to be opened again to
        // answer two questions — the same work twice, for something the writer
        // already knew when they wrote it.
        SectionCard(title = "Ne bu?") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Outcome.entries.forEach { option ->
                    Pill(
                        text = when (option) {
                            Outcome.TASK -> "İş"
                            Outcome.REFERENCE -> "Kaynak"
                            Outcome.EVENT -> "Etkinlik"
                            Outcome.IDEA -> "Fikir"
                        },
                        selected = outcome == option,
                    ) { outcome = if (outcome == option) null else option }
                }
            }
        }

        SectionCard(title = "Öncelik") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Priority.entries.forEach { option ->
                    Pill(
                        text = when (option) {
                            Priority.HIGH -> "Yüksek"
                            Priority.MEDIUM -> "Orta"
                            Priority.LOW -> "Düşük"
                        },
                        selected = priority == option,
                    ) { priority = if (priority == option) null else option }
                }
            }
        }

        SectionCard(title = "Ne zamana kadar?") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Pill("Yok", selected = expiry == null) { expiry = null }
                listOf(3L, 7L, 30L).forEach { days ->
                    val date = LocalDate.now().plusDays(days)
                    Pill("$days gün", selected = expiry == date) { expiry = date }
                }
            }
        }

        SectionCard(title = "Klasör") {
            FolderPicker(
                label = "KLASÖR",
                options = topics,
                selected = topic,
                onSelect = { topic = it; subtopic = null },
            )
            if (topic != null) {
                FolderPicker(
                    label = "ALT KLASÖR",
                    options = subtopicsOf(topic!!),
                    selected = subtopic,
                    onSelect = { subtopic = it },
                )
            }
        }
    }
}

/** Naming a folder, or a folder inside one. */
@Composable
fun FolderNameDialog(
    parent: String?,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (parent == null) "Yeni klasör" else "$parent içine klasör") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Ad") },
                singleLine = true,
                // A folder name is a label the whole archive is filed under, so
                // autocorrect does more harm here than a typo would.
                keyboardOptions = KeyboardOptions(
                    autoCorrect = false,
                    capitalization = KeyboardCapitalization.None,
                ),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onCreate(name.trim()) },
                enabled = name.isNotBlank(),
            ) { Text("Oluştur") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Vazgeç") } },
    )
}
