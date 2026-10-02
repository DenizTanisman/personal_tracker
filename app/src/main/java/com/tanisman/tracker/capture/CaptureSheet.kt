package com.tanisman.tracker.capture

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tanisman.tracker.data.repo.Outcome
import com.tanisman.tracker.data.repo.TITLE_MAX
import com.tanisman.tracker.data.repo.Priority
import com.tanisman.tracker.ui.common.FolderPicker
import com.tanisman.tracker.ui.common.Pill
import java.time.LocalDate

/** What the sheet collected beyond `why`. Every field is optional. */
data class CaptureDetails(
    /**
     * False when the user said the link is not needed.
     *
     * Asked here rather than at triage because it is only answerable here: in
     * three weeks the question "do I need to open this, or was the point of it
     * something I already wrote down?" has no honest answer.
     */
    val keepLink: Boolean = true,
    val from: String? = null,
    val outcome: Outcome? = null,
    val topic: String? = null,
    val subtopic: String? = null,
    val priority: Priority? = null,
    val expiry: LocalDate? = null,
) {
    /**
     * True when the item needs nothing further from triage.
     *
     * Triage asks for an outcome and a priority; anything that already has
     * both has been decided, and sending it round again would be asking a
     * question that has an answer.
     */
    val decided: Boolean get() = outcome != null && priority != null
}

/**
 * The capture sheet (C1, C3).
 *
 * `why` is mandatory and the save button stays disabled while it is blank. That
 * is the entire point of the capture step: a link with no reason attached is
 * indistinguishable from noise three weeks later, and the archive fills with it.
 *
 * Everything else lives under a collapsed "Detaylar". The fast path is still
 * one field and a tap — that speed is why this app exists rather than a chat
 * with oneself. But the context that *decays* is here too: where the link came
 * from, and who sent it. A topic can be assigned in three weeks and a summary
 * fetched by a worker; "Ahmet sent this on WhatsApp" cannot be recovered by
 * anything, so it is asked for while it is still known.
 */
@Composable
fun CaptureSheet(
    url: String?,
    initialWhy: String,
    saving: Boolean,
    error: String?,
    /** Folders already in use, most used first. */
    topics: List<String> = emptyList(),
    /** Sub-folders of a chosen folder. */
    subtopicsOf: (String) -> List<String> = { emptyList() },
    /** The app the share came from, e.g. "WhatsApp". Pre-fills the from field. */
    sharedFrom: String? = null,
    /**
     * A shared image already copied into app storage, relative to the files
     * directory. Shown so the capture says what it kept: an image with no line
     * about it looks exactly like an image that was dropped.
     */
    attachment: String? = null,
    /** The reason this same link was kept last time, when it was kept before. */
    alreadySavedWhy: String? = null,
    alreadySavedWhen: String? = null,
    onSave: (String, CaptureDetails) -> Unit,
    onCancel: () -> Unit,
) {
    // The caret starts at the end of the pre-filled text. Focusing a field that
    // already has content puts it at position 0 by default, so the first thing
    // the user types lands *before* the shared title: "rustRust in 100 Seconds".
    var why by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialWhy, TextRange(initialWhy.length)))
    }
    var keepLink by rememberSaveable { mutableStateOf(true) }
    var from by rememberSaveable { mutableStateOf(sharedFrom.orEmpty()) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var outcome by rememberSaveable { mutableStateOf<Outcome?>(null) }
    var topic by rememberSaveable { mutableStateOf<String?>(null) }
    var subtopic by rememberSaveable { mutableStateOf<String?>(null) }
    var newTopic by rememberSaveable { mutableStateOf("") }
    var priority by rememberSaveable { mutableStateOf<Priority?>(null) }
    var expiry by rememberSaveable { mutableStateOf<LocalDate?>(null) }

    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val canSave = why.text.isNotBlank() && !saving

    fun details() = CaptureDetails(
        keepLink = keepLink,
        from = from.trim().ifEmpty { null },
        outcome = outcome,
        topic = topic,
        subtopic = subtopic,
        priority = priority,
        expiry = expiry,
    )

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboard?.show()
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            // Short while collapsed, because the fast path interrupts whatever
            // the user was reading and the host app has to stay visible behind
            // it. Opening "Detaylar" is a decision to spend time, so the sheet
            // is allowed the room that decision needs — four sections inside a
            // 420 dp window is a keyhole.
            .heightIn(max = if (expanded) 680.dp else 420.dp),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Only the content scrolls. The action row below is outside the
            // scroll so Save is always one tap away — capture has to finish in
            // about a second, and a sheet that hides its own button behind the
            // keyboard cannot.
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
            Text("Kaydet", style = MaterialTheme.typography.titleLarge)

            if (alreadySavedWhy != null) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Column(Modifier.padding(10.dp).fillMaxWidth()) {
                        Text(
                            "Bunu daha önce kaydetmiştin" +
                                (alreadySavedWhen?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                        Text(
                            alreadySavedWhy,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (attachment != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = "Görsel kaydedildi: ${attachment.substringAfterLast('/')}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                            .fillMaxWidth(),
                    )
                }
            }

            if (url != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 10.dp, end = 4.dp).fillMaxWidth(),
                    ) {
                        Text(
                            text = url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textDecoration = if (keepLink) {
                                null
                            } else {
                                androidx.compose.ui.text.style.TextDecoration.LineThrough
                            },
                            modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                        )
                        TextButton(onClick = { keepLink = !keepLink }) {
                            Text(if (keepLink) "Gerekmez" else "Geri al")
                        }
                    }
                }
                if (!keepLink) {
                    Text(
                        "Bağlantı kaydedilmeyecek — yazdığın başlık ve not kalır.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            OutlinedTextField(
                value = why,
                onValueChange = { if (it.text.length <= TITLE_MAX) why = it },
                label = { Text("Başlık") },
                placeholder = { Text("Okuyunca ne olduğunu anlayacağın tek satır") },
                supportingText = {
                    Text(
                        if (why.text.isBlank()) {
                            "Zorunlu — sebepsiz bağlantı kaydedilmez"
                        } else {
                            "${TITLE_MAX - why.text.length} karakter kaldı"
                        },
                    )
                },
                isError = error != null,
                singleLine = false,
                minLines = 2,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = { if (canSave) onSave(why.text.trim(), details()) },
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            )

            // Straight under the title, not behind a fold. These are the two
            // answers that finish an item, and an item that leaves here with
            // both never has to be looked at again.
            Text("NE BU?", style = MaterialTheme.typography.labelSmall)
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Outcome.entries.forEach { option ->
                    Pill(
                        text = outcomeLabel(option),
                        selected = outcome == option,
                    ) { outcome = if (outcome == option) null else option }
                }
            }

            Text("ÖNCELİK", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Priority.entries.forEach { option ->
                    Pill(
                        text = priorityLabel(option),
                        selected = priority == option,
                    ) { priority = if (priority == option) null else option }
                }
            }

            if (outcome != null && priority != null) {
                Text(
                    "Karar verildi — bu kalem karar bekleyenlere düşmeyecek.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            OutlinedTextField(
                value = from,
                onValueChange = { from = it },
                label = { Text("Kimden / nereden") },
                supportingText = {
                    Text("Üç hafta sonra hatırlanmayan tek şey bu")
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            // Filing is not a detail. It used to sit behind a fold nobody
            // opened, so a link arrived with a title, a decision and no idea
            // where it belonged — and the fold was the only place a folder
            // could be made at all.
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

            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "▾ Tarih" else "▸ Tarih")
            }
            if (expanded) {
                androidx.compose.foundation.layout.FlowRow(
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

            if (error != null) {
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.align(Alignment.End),
            ) {
                TextButton(onClick = onCancel, enabled = !saving) { Text("Vazgeç") }
                Button(onClick = { onSave(why.text.trim(), details()) }, enabled = canSave) {
                    if (saving) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text("Kaydet", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

private fun outcomeLabel(outcome: Outcome): String = when (outcome) {
    Outcome.TASK -> "İş"
    Outcome.REFERENCE -> "Kaynak"
    Outcome.EVENT -> "Etkinlik"
    Outcome.IDEA -> "Fikir"
}

private fun priorityLabel(priority: Priority): String = when (priority) {
    Priority.HIGH -> "Yüksek"
    Priority.MEDIUM -> "Orta"
    Priority.LOW -> "Düşük"
}
