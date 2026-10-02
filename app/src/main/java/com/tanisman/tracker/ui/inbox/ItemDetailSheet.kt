package com.tanisman.tracker.ui.inbox

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.repo.LinkRepository
import com.tanisman.tracker.data.repo.Outcome
import com.tanisman.tracker.data.repo.Priority
import com.tanisman.tracker.data.repo.TITLE_MAX
import com.tanisman.tracker.ui.common.ConfirmDialog
import com.tanisman.tracker.ui.common.Dates
import com.tanisman.tracker.ui.common.InfoText
import com.tanisman.tracker.ui.common.Pill
import com.tanisman.tracker.ui.common.SectionCard
import com.tanisman.tracker.ui.common.SheetFrame
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate

/**
 * Reading and editing one item.
 *
 * The old sheet was a strip at the bottom holding three buttons: enough to
 * change a priority, not enough to read a note or write one. Reading is the
 * thing the archive exists for, so it gets the room — and editing happens in
 * the same place, because switching to a different screen to fix a typo is how
 * typos stay.
 *
 * On [SheetFrame] since the note screens were brought onto the kit: the title
 * and the close button come with the frame, the footer is pinned rather than
 * scrolling away, and `imePadding` means the keyboard no longer covers Kaydet —
 * which it did, in the one sheet whose whole purpose is typing.
 *
 * The link is one blue line rather than the raw URL. A hundred-character
 * address tells the reader nothing they wanted to know and pushes everything
 * that does off the screen.
 */
@Composable
fun ItemDetailSheet(
    item: ItemEntity,
    onDismiss: () -> Unit,
    onSave: (title: String, note: String) -> Unit,
    onPriority: (Priority) -> Unit,
    /** Finish an undecided item without entering a triage session. */
    onDecide: (outcome: Outcome, keepLink: Boolean) -> Unit,
    onTouch: () -> Unit,
    onDelete: () -> Unit,
    /** The second brain, when the caller has it (ÜR-08). */
    links: LinkRepository.Neighbourhood? = null,
    suggestions: List<LinkRepository.Suggestion> = emptyList(),
    onOpenLinked: (ItemEntity) -> Unit = {},
    onUnlink: (String) -> Unit = {},
    onAcceptSuggestion: (ItemEntity, LinkRepository.Relation) -> Unit = { _, _ -> },
    onDismissSuggestion: (String) -> Unit = {},
    onAddLink: () -> Unit = {},
) {
    val context = LocalContext.current
    var editing by remember(item.id) { mutableStateOf(false) }
    var title by remember(item.id) { mutableStateOf(item.why) }
    var note by remember(item.id) { mutableStateOf(item.note.orEmpty()) }
    var outcome by remember(item.id) { mutableStateOf<Outcome?>(null) }
    var confirmDelete by remember(item.id) { mutableStateOf(false) }
    val currentOutcome = Outcome.entries.firstOrNull { it.wire == item.outcome }
    var keepLink by remember(item.id) { mutableStateOf(true) }
    val undecided = item.triageState != "triaged"

    if (confirmDelete) {
        ConfirmDialog(
            title = "Bu not silinsin mi?",
            text = "\"${item.why}\" arşivden kalkar.",
            confirm = "Sil",
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            onDismiss = { confirmDelete = false },
        )
    }

    SheetFrame(
        title = if (editing) "Notu düzenle" else item.why,
        subtitle = if (editing) null else metaLine(item),
        onDismiss = onDismiss,
        tall = true,
        footer = {
            // Destructive and routine actions are no longer neighbours. "Sil"
            // sat eight density-independent pixels from "Dokundum", with no
            // confirmation and nothing to undo it: the two most different
            // things this screen can do, side by side.
            when {
                editing -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            title = item.why
                            note = item.note.orEmpty()
                            editing = false
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Vazgeç") }
                    Button(
                        onClick = { onSave(title, note); editing = false },
                        enabled = title.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    ) { Text("Kaydet") }
                }
                // An undecided item finishes here. Entering a session to answer
                // two questions about one item is a trip, not a workflow — the
                // session is for the pile, not the stray.
                undecided -> Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = { editing = true },
                        modifier = Modifier.weight(1f),
                    ) { Text("Düzenle") }
                    Button(
                        onClick = { onDecide(outcome!!, keepLink) },
                        enabled = outcome != null && item.priority != null,
                        modifier = Modifier.weight(1f),
                    ) { Text("Bitir") }
                }
                outcome != null && outcome != currentOutcome -> Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { outcome = null },
                        modifier = Modifier.weight(1f),
                    ) { Text("Vazgeç") }
                    Button(
                        onClick = { onDecide(outcome!!, true) },
                        modifier = Modifier.weight(1f),
                    ) { Text("Değiştir") }
                }
                else -> Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onTouch,
                        modifier = Modifier.weight(1f),
                    ) { Text("Dokundum", maxLines = 1) }
                    Button(
                        onClick = { editing = true },
                        modifier = Modifier.weight(1f),
                    ) { Text("Düzenle") }
                }
            }
        },
    ) {
        // The link, as one line you can tap.
        item.url?.let { url ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Outlined.OpenInNew,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                TextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                ) { Text("Bağlantıyı aç") }
            }
        }

        if (editing) {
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
            return@SheetFrame
        }

        if (!item.note.isNullOrBlank()) {
            Text(item.note, style = MaterialTheme.typography.bodyLarge)
        }

        // A summary that merely repeats the title is what the heuristic engine
        // produces for a note with no page. Showing it twice makes the screen
        // look broken.
        item.summary?.takeIf { it.trim() != item.why.trim() }?.let {
            SectionCard(title = "Özet") {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (item.note.isNullOrBlank() &&
            item.summary?.trim().orEmpty() == item.why.trim()
        ) {
            InfoText("Henüz not yok. Düzenle'ye dokunup yazabilirsin.")
        }

        if (links != null) {
            LinksPanel(
                neighbourhood = links,
                suggestions = suggestions,
                onOpen = onOpenLinked,
                onUnlink = onUnlink,
                onAccept = onAcceptSuggestion,
                onDismissSuggestion = onDismissSuggestion,
                onAddLink = onAddLink,
            )
        }

        // Shown whether or not the item is decided: "what is this" is the
        // answer most likely to be wrong later, once the summary has arrived
        // and the thing turns out to be a task rather than a link worth keeping.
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
                        selected = (outcome ?: currentOutcome) == option,
                    ) { outcome = if (outcome == option) null else option }
                }
            }
            if (item.url != null && undecided) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = !keepLink,
                        onCheckedChange = { keepLink = !it },
                    )
                    Text(
                        "Bağlantı gerekmiyor, özet yeter",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (undecided && item.priority == null) {
                InfoText("Bitirmek için bir öncelik de seç.")
            }
        }

        SectionCard(title = "Öncelik") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Priority.entries.forEach { p ->
                    Pill(
                        text = when (p) {
                            Priority.HIGH -> "Yüksek"
                            Priority.MEDIUM -> "Orta"
                            Priority.LOW -> "Düşük"
                        },
                        selected = item.priority == p.wire,
                        onClick = { onPriority(p) },
                    )
                }
            }
        }

        // Last, and on its own. Deleting is not one of the things you came here
        // to do, and it now asks before it happens.
        TextButton(onClick = { confirmDelete = true }) {
            Text("Bu notu sil", color = TrackerColors.Deficit)
        }
    }
}

/** The line under the title: where it came from, its folder, when it expires. */
private fun metaLine(item: ItemEntity): String? = buildList {
    item.from?.let { add(it) }
    item.topic?.let { add(it) }
    item.subtopic?.let { add(it) }
    item.expiry?.let { add(Dates.relative(LocalDate.parse(it))) }
}.joinToString(" · ").takeIf { it.isNotEmpty() }
