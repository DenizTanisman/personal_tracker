package com.tanisman.tracker.ui.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.repo.Priority
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate

@Composable
fun InboxScreen(
    onOpenTriage: () -> Unit,
    viewModel: InboxViewModel = hiltViewModel(),
) {
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val quotaPrompt by viewModel.quotaPrompt.collectAsStateWithLifecycle()
    var lowExpanded by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ItemEntity?>(null) }
    // Writing and foldering, scoped to wherever the "+" was pressed.
    var writingIn by remember { mutableStateOf<Pair<String?, String?>?>(null) }
    var folderUnder by remember { mutableStateOf<String?>(null) }
    var askingFolder by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }

    // One expansion state per section, keyed by its path. Kept here so the
    // whole tree survives a scroll and a rotation without the view model
    // knowing anything about what is open.
    val collapsed = rememberSaveable(saver = collapsedSaver) { mutableStateListOf<String>() }
    fun open(key: String, default: Boolean) = if (key in collapsed) !default else default
    fun toggle(key: String) { if (key in collapsed) collapsed.remove(key) else collapsed.add(key) }

    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        // Undecided items are a folder like any other, at the top. They used
        // to be a banner, which framed deciding them as a ritual you owe the
        // app — but an item captured with its details filled in never lands
        // here at all, so most days this folder is empty and the banner was
        // announcing a chore that did not exist.
        if (groups.decayedCount > 0) {
            item {
                WarningBanner(
                    title = "${groups.decayedCount} kalem yüksekten düştü",
                    body = "Dokunulmadığı için önceliği azaldı — triyajda yeniden onayla",
                    tone = TrackerColors.Snoozed,
                )
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Two orders, because they answer two different questions:
                // "where did I file that" wants the alphabet, "what was I just
                // doing" wants recency. Neither moves a pinned folder.
                InboxViewModel.FolderSort.entries.forEach { option ->
                    Pill(option.label, selected = groups.sort == option) {
                        viewModel.setSort(option)
                    }
                }
                Spacer(Modifier.weight(1f))
                // The high-priority quota belongs to the whole archive, so it
                // sits with the controls rather than riding on whichever
                // folder happens to be first — where it read as that folder's
                // number.
                Text(
                    "${groups.highTotal}/${groups.quota}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (groups.highTotal >= groups.quota) {
                        TrackerColors.Imminent
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.semantics {
                        contentDescription =
                            "Yüksek öncelik kotası: ${groups.highTotal} / ${groups.quota}"
                    },
                )
                TextButton(onClick = { folderUnder = null; askingFolder = true }) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Klasör", maxLines = 1)
                }
            }
        }
        if (groups.topics.isEmpty()) {
            item { EmptyNote("Henüz klasör yok. Sağ üstten bir tane aç, ya da doğrudan not yaz.") }
        }

        groups.topics.forEach { topic ->
            val topicKey = "t:${topic.name.orEmpty()}"
            val topicOpen = open(topicKey, true)
            item(key = topicKey) {
                FolderHeader(
                    label = topic.name ?: "Konusuz",
                    count = topic.count,
                    depth = 0,
                    expanded = topicOpen,
                    // Only a real folder can be pinned. "Konusuz" is a holding
                    // pen and is always last; pinning it would be a promise the
                    // ordering rule does not keep.
                    favourite = topic.name?.let {
                        topic.favourite to { viewModel.toggleFavourite(it) }
                    },
                    menu = topic.name?.let { name ->
                        FolderMenu(
                            open = menuFor == "t:$name",
                            onOpen = { menuFor = "t:$name" },
                            onClose = { menuFor = null },
                            onNote = { menuFor = null; writingIn = name to null },
                            onSubfolder = { menuFor = null; folderUnder = name; askingFolder = true },
                            onRename = { menuFor = null; renaming = name },
                        )
                    },
                    onClick = { toggle(topicKey) },
                )
            }
            if (!topicOpen) return@forEach

            topic.folders.forEach { folder ->
                val folderKey = "$topicKey/s:${folder.name.orEmpty()}"
                // A topic with no subtopics has one unnamed folder; showing a
                // header for it would be a row that says nothing.
                val named = folder.name != null
                val folderOpen = if (named) open(folderKey, true) else true
                if (named) {
                    item(key = folderKey) {
                        FolderHeader(
                            label = folder.name!!,
                            count = folder.count,
                            depth = 1,
                            expanded = folderOpen,
                            menu = FolderMenu(
                                open = menuFor == folderKey,
                                onOpen = { menuFor = folderKey },
                                onClose = { menuFor = null },
                                onNote = {
                                    menuFor = null
                                    writingIn = topic.name to folder.name
                                },
                                onSubfolder = null,
                            ),
                            onClick = { toggle(folderKey) },
                        )
                    }
                }
                if (!folderOpen) return@forEach

                folder.buckets.forEach { bucket ->
                    val bucketKey = "$folderKey/b:${bucket.kind.name}"
                    // Low is the band that grows without bound, so it starts
                    // closed; everything else opens.
                    val bucketOpen = open(
                        bucketKey,
                        bucket.kind != InboxViewModel.BucketKind.LOW,
                    )
                    item(key = bucketKey) {
                        BucketHeader(
                            label = bucket.kind.label,
                            count = bucket.items.size,
                            depth = if (named) 2 else 1,
                            expanded = bucketOpen,
                            onClick = { toggle(bucketKey) },
                        )
                    }
                    if (bucketOpen) {
                        items(bucket.items, key = { "$bucketKey/${it.id}" }) { row ->
                            ItemRow(
                                item = row,
                                depth = if (named) 2 else 1,
                                showPriority = bucket.kind == InboxViewModel.BucketKind.DATED,
                                onClick = { selected = row },
                            )
                        }
                    }
                }
            }
        }
    }

    ExtendedFloatingActionButton(
        onClick = { writingIn = null to null },
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 16.dp, bottom = 16.dp),
    ) { Text("Not yaz") }
    }

    renaming?.let { current ->
        RenameFolderDialog(
            current = current,
            existing = groups.topics.mapNotNull { it.name }.filter { it != current },
            onDismiss = { renaming = null },
            onRename = { newName ->
                viewModel.renameFolder(current, newName)
                renaming = null
            },
            onMerge = { into ->
                viewModel.mergeFolder(current, into)
                renaming = null
            },
        )
    }

    if (askingFolder) {
        FolderNameDialog(
            parent = folderUnder,
            onDismiss = { askingFolder = false; folderUnder = null },
            onCreate = { name ->
                viewModel.createFolder(name, folderUnder)
                askingFolder = false
                folderUnder = null
            },
        )
    }

    writingIn?.let { (presetTopic, presetSub) ->
        NoteEditorSheet(
            topics = groups.topics.mapNotNull { it.name },
            presetTopic = presetTopic,
            presetSubtopic = presetSub,
            subtopicsOf = { name ->
                groups.topics.firstOrNull { it.name == name }
                    ?.folders.orEmpty()
                    .mapNotNull { it.name }
            },
            onDismiss = { writingIn = null },
            onSave = { title, note, topic, subtopic, outcome, priority, expiry ->
                viewModel.addNote(title, note, topic, subtopic, outcome, priority, expiry)
                writingIn = null
            },
        )
    }

    selected?.let { item ->
        // The list holds a snapshot; re-reading it keeps the sheet in step with
        // an edit or a priority change made inside it.
        val live = (
            groups.untriaged.asSequence() +
                groups.topics
                    .asSequence()
                    .flatMap { it.folders.asSequence() }
                    .flatMap { it.buckets.asSequence() }
                    .flatMap { it.items.asSequence() }
            ).firstOrNull { it.id == item.id } ?: item
        val linkState by viewModel.linkState.collectAsStateWithLifecycle()
        LaunchedEffect(live.id) { viewModel.openLinks(live.id) }

        ItemDetailSheet(
            item = live,
            onDismiss = { selected = null; viewModel.closeLinks() },
            links = linkState.neighbourhood.takeIf { linkState.itemId == live.id },
            suggestions = linkState.suggestions,
            onOpenLinked = { selected = it },
            onUnlink = viewModel::unlink,
            onAcceptSuggestion = { item, relation ->
                viewModel.link(
                    to = item.id,
                    relation = relation,
                    origin = com.tanisman.tracker.data.repo.LinkRepository.ORIGIN_SUGGESTED,
                )
            },
            onDismissSuggestion = viewModel::dismissSuggestion,
            onAddLink = viewModel::openPicker,
            onSave = { title, note -> viewModel.edit(live.id, title, note) },
            onPriority = { viewModel.setPriority(live.id, it) },
            onDecide = { outcome, keepLink ->
                viewModel.decide(live, outcome, keepLink)
                selected = null
            },
            onTouch = { viewModel.touch(live.id); selected = null },
            onDelete = { viewModel.delete(live.id); selected = null },
        )

        if (linkState.picking) {
            LinkPickerDialog(
                query = linkState.pickerQuery,
                results = linkState.pickerResults,
                onQuery = viewModel::pickerQuery,
                onPick = { item, relation, why ->
                    viewModel.link(to = item.id, relation = relation, why = why)
                },
                onCreate = viewModel::linkToNew,
                onDismiss = viewModel::closePicker,
            )
        }
    }

    quotaPrompt?.let { prompt ->
        QuotaSheet(
            current = prompt.current,
            quota = prompt.quota,
            onDismiss = viewModel::dismissQuota,
            onDrop = viewModel::resolveQuota,
        )
    }
}

@Composable
private fun ItemRow(
    item: ItemEntity,
    depth: Int = 0,
    showPriority: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            Modifier
                .padding(start = 16.dp + (depth * 20).dp, end = 16.dp)
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dot(
                when (item.enrichState) {
                    "enriched" -> TrackerColors.Done
                    "failed" -> TrackerColors.Snoozed
                    else -> TrackerColors.Outline
                },
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                // The link is a word, not an address. A row is for recognising
                // the item; a hundred characters of URL recognises nothing and
                // pushes out everything that would.
                if (item.url != null) {
                    Text(
                        "bağlantı",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    item.why,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildList {
                    if (showPriority) {
                        when (item.priority) {
                            Priority.HIGH.wire -> add("yüksek")
                            Priority.MEDIUM.wire -> add("orta")
                            Priority.LOW.wire -> add("düşük")
                        }
                    }
                    item.topic?.let { add(it) }
                    item.subtopic?.let { add(it) }
                    item.expiry?.let { add(Dates.relative(LocalDate.parse(it))) }
                    if (item.decayFlagged) add("yeniden onayla")
                }.joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.decayFlagged) {
                            TrackerColors.Snoozed
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                val preview = item.note?.takeIf { it.isNotBlank() }
                    ?: item.summary?.takeIf { it.trim() != item.why.trim() }
                if (preview != null) {
                    Text(
                        preview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
}

/**
 * M3.2 — the quota sheet.
 *
 * The list is the current seven, ordered by how long each has gone untouched,
 * because that is the honest answer to "which one drops?".
 */
@Composable
private fun QuotaSheet(
    current: List<ItemEntity>,
    quota: Int,
    onDismiss: () -> Unit,
    onDrop: (String) -> Unit,
) {
    SheetFrame(
        title = "Yüksek öncelik dolu",
        subtitle = "En fazla $quota kalem yüksek olabilir. Hangisi düşsün?",
        onDismiss = onDismiss,
    ) {
        run {
            current.sortedBy { it.lastTouchedAt }.forEach { item ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clickable { onDrop(item.id) },
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(item.why, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "son dokunuş ${item.lastTouchedAt.take(10)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}


/** A collapsible folder row: topic at depth 0, subtopic at depth 1. */
@Composable
private fun FolderHeader(
    label: String,
    count: Int,
    depth: Int,
    expanded: Boolean,
    onClick: () -> Unit,
    quota: Pair<Int, Int>? = null,
    action: Pair<String, () -> Unit>? = null,
    menu: FolderMenu? = null,
    /** Whether it is pinned, and how to toggle it. Null where pinning makes no sense. */
    favourite: Pair<Boolean, () -> Unit>? = null,
) {
    Surface(
        color = if (depth == 0) {
            MaterialTheme.colorScheme.surfaceVariant
        } else {
            MaterialTheme.colorScheme.surface
        },
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            Modifier
                .padding(start = 12.dp + (depth * 20).dp, end = 4.dp)
                .padding(vertical = if (depth == 0) 12.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Kapat" else "Aç",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                style = if (depth == 0) {
                    MaterialTheme.typography.titleSmall
                } else {
                    MaterialTheme.typography.labelLarge
                },
                modifier = Modifier.weight(1f),
            )
            Text(
                "$count",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (favourite != null) {
                val (pinned, toggle) = favourite
                // A pin, not a diamond. The glyph said nothing on its own: a
                // reader saw "2 ◆ + 4/7" in one row and none of it named
                // itself. An outlined pin that fills when set says what it
                // does before it is pressed.
                IconButton(onClick = toggle) {
                    Icon(
                        if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        contentDescription = if (pinned) "Sabitlemeyi kaldır" else "Sabitle",
                        tint = if (pinned) {
                            TrackerColors.Reserve
                        } else {
                            MaterialTheme.colorScheme.outline
                        },
                    )
                }
            }
            if (action != null) {
                val (label, onAction) = action
                TextButton(onClick = onAction) { Text(label) }
            }
            if (menu != null) {
                Box {
                    // A menu, so the affordance is a menu. It used to be a "+",
                    // which promises adding and then offers renaming — the one
                    // item in the list that is not an addition at all.
                    IconButton(onClick = menu.onOpen) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Klasör menüsü")
                    }
                    DropdownMenu(expanded = menu.open, onDismissRequest = menu.onClose) {
                        DropdownMenuItem(
                            text = { Text("Buraya not yaz") },
                            onClick = menu.onNote,
                        )
                        if (menu.onSubfolder != null) {
                            DropdownMenuItem(
                                text = { Text("Alt klasör aç") },
                                onClick = menu.onSubfolder,
                            )
                        }
                        if (menu.onRename != null) {
                            DropdownMenuItem(
                                text = { Text("Yeniden adlandır / birleştir") },
                                onClick = menu.onRename,
                            )
                        }
                    }
                }
            }
            if (quota != null) {
                val (used, limit) = quota
                Spacer(Modifier.width(10.dp))
                Text(
                    "$used/$limit",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (used >= limit) {
                        TrackerColors.Imminent
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

/** A collapsible priority band inside a folder. */
@Composable
private fun BucketHeader(
    label: String,
    count: Int,
    depth: Int,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp + (depth * 20).dp, end = 16.dp)
            // A band you are meant to fold and unfold, at 24 dp tall with a
            // text arrow for a handle. Same icon as the folder above it now,
            // and a row tall enough to hit.
            .heightIn(min = 40.dp)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "$count",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Collapsed sections survive a rotation as a plain list of keys. */
private val collapsedSaver = androidx.compose.runtime.saveable.listSaver<
    androidx.compose.runtime.snapshots.SnapshotStateList<String>, String,
    >(
    save = { it.toList() },
    restore = { androidx.compose.runtime.mutableStateListOf(*it.toTypedArray()) },
)


/**
 * How many undecided items make a session worth entering.
 *
 * Below this the detail sheet decides them in place, which is fewer taps than
 * opening a queue to answer two questions.
 */
private const val SESSION_THRESHOLD = 8


/** What the "+" on a folder header offers. */
data class FolderMenu(
    val open: Boolean,
    val onOpen: () -> Unit,
    val onClose: () -> Unit,
    val onNote: () -> Unit,
    val onSubfolder: (() -> Unit)?,
    /** Rename the folder everywhere at once, or fold it into another (ÜR-11). */
    val onRename: (() -> Unit)? = null,
)

/**
 * Renaming a folder, or finding out it was the same folder twice (ÜR-11).
 *
 * The two are one dialog because they are one moment: you notice "Ev" and
 * "Daire" hold the same things, and what happens next is either a new name or a
 * merge. Splitting them across two screens is how a rename ends up as a third
 * folder.
 *
 * Merging is named as what it does — the notes move and the old folder is gone —
 * because it cannot be undone with a button, only with another merge.
 */
@Composable
private fun RenameFolderDialog(
    current: String,
    existing: List<String>,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    onMerge: (String) -> Unit,
) {
    var name by remember(current) { mutableStateOf(current) }
    val clash = existing.firstOrNull { it.equals(name.trim(), ignoreCase = true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Klasör: $current") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Yeni ad") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (clash != null) {
                    Text(
                        "\"$clash\" zaten var. Kaydedersen iki klasör birleşir: " +
                            "\"$current\" içindeki notlar oraya taşınır.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.trim().isNotEmpty() && name.trim() != current,
                onClick = {
                    val target = name.trim()
                    if (clash != null) onMerge(clash) else onRename(target)
                },
            ) { Text(if (clash != null) "Birleştir" else "Kaydet") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Vazgeç") } },
    )
}
