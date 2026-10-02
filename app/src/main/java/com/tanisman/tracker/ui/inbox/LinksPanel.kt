package com.tanisman.tracker.ui.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.repo.EntityKind
import com.tanisman.tracker.data.repo.LinkRepository
import com.tanisman.tracker.ui.common.Pill

/**
 * What this note has to do with the others (ÜR-08, ÜR-10).
 *
 * Three groups, in this order: what it points at, what points at it, and what
 * it might belong with. The suggestions are last because they are the only
 * group the app had an opinion about — a proposal above a fact reads as if the
 * app decided something.
 */
@Composable
fun LinksPanel(
    neighbourhood: LinkRepository.Neighbourhood,
    suggestions: List<LinkRepository.Suggestion>,
    onOpen: (ItemEntity) -> Unit,
    onUnlink: (String) -> Unit,
    onAccept: (ItemEntity, LinkRepository.Relation) -> Unit,
    onDismissSuggestion: (String) -> Unit,
    onAddLink: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "BAĞLANTILAR",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAddLink) {
                Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Bağla")
            }
        }

        if (neighbourhood.isEmpty) {
            Text(
                "Henüz bağlı değil.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        for (edge in neighbourhood.outgoing + neighbourhood.incoming) {
            EdgeRow(edge = edge, onOpen = onOpen, onUnlink = onUnlink)
        }

        if (suggestions.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                "ÖNERİLER",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (suggestion in suggestions) {
                SuggestionRow(
                    suggestion = suggestion,
                    onOpen = onOpen,
                    onAccept = { onAccept(suggestion.item, LinkRepository.Relation.RELATED) },
                    onDismiss = { onDismissSuggestion(suggestion.item.id) },
                )
            }
        }
    }
}

@Composable
private fun EdgeRow(
    edge: LinkRepository.Edge,
    onOpen: (ItemEntity) -> Unit,
    onUnlink: (String) -> Unit,
) {
    val other = edge.other
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .weight(1f)
                .clickable(enabled = other != null && !edge.broken) { other?.let(onOpen) },
        ) {
            Text(
                text = other?.why ?: "silinmiş not",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // A link whose target is gone stays visible: the note existed,
                // the deletion is in the log, and hiding the link would lose
                // the fact that it was ever made.
                textDecoration = if (edge.broken) TextDecoration.LineThrough else null,
                color = if (edge.broken) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            val direction = if (edge.incoming) "← ${edge.relation.label}" else "→ ${edge.relation.label}"
            val reason = edge.link.why?.let { " · $it" }.orEmpty()
            Text(
                direction + reason,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { onUnlink(edge.link.id) }) {
            Icon(Icons.Default.Close, "Bağı kaldır", Modifier.size(18.dp))
        }
    }
}

@Composable
private fun SuggestionRow(
    suggestion: LinkRepository.Suggestion,
    onOpen: (ItemEntity) -> Unit,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f).clickable { onOpen(suggestion.item) }) {
            Text(
                suggestion.item.why,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // The reason is shown because a suggestion nobody can check is
            // noise, and noise in this list is what makes it stop being read.
            Text(
                suggestion.reason.label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onAccept) { Text("Bağla") }
        IconButton(onClick = onDismiss) {
            Icon(Icons.Default.Close, "Öneriyi at", Modifier.size(18.dp))
        }
    }
}

/**
 * Choosing what to link to, and saying why (ÜR-08).
 *
 * The picker searches with the same index the search screen uses, so a note is
 * found here the way it is found there. A title that matches nothing offers to
 * create the note instead: linking to something that does not exist yet is how
 * a thought gets written down at the moment it appears.
 */
@Composable
fun LinkPickerDialog(
    query: String,
    results: List<ItemEntity>,
    onQuery: (String) -> Unit,
    onPick: (ItemEntity, LinkRepository.Relation, String?) -> Unit,
    /** The third argument is the kind of entity, or null for an ordinary note (ÜR-09). */
    onCreate: (String, LinkRepository.Relation, EntityKind?) -> Unit,
    onDismiss: () -> Unit,
) {
    var relation by remember { mutableStateOf(LinkRepository.Relation.RELATED) }
    var why by remember { mutableStateOf("") }
    // A new note can be a thing, or it can be a who. An entity is an ordinary
    // note (D-100), so this is one chip row rather than a second screen.
    var entity by remember { mutableStateOf<EntityKind?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { onCreate(query.trim(), relation, entity) },
                enabled = query.trim().length >= 2 && results.none { it.why.equals(query.trim(), true) },
            ) { Text(entity?.let { "Yeni ${it.label} olarak aç" } ?: "Yeni not olarak aç") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Vazgeç") } },
        title = { Text("Bağla") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQuery,
                    placeholder = { Text("Not ara") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinkRepository.Relation.entries.forEach { candidate ->
                        Pill(
                            text = candidate.label,
                            selected = candidate == relation,
                            onClick = { relation = candidate },
                        )
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill(
                        text = "not",
                        selected = entity == null,
                        onClick = { entity = null },
                    )
                    EntityKind.entries.forEach { candidate ->
                        Pill(
                            text = candidate.label,
                            selected = candidate == entity,
                            onClick = { entity = candidate },
                        )
                    }
                }

                OutlinedTextField(
                    value = why,
                    onValueChange = { why = it },
                    label = { Text("Neden (isteğe bağlı)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                LazyColumn(Modifier.heightIn(max = 240.dp)) {
                    items(results, key = { it.id }) { candidate ->
                        Text(
                            candidate.why,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(candidate, relation, why.ifBlank { null }) }
                                .padding(vertical = 10.dp),
                        )
                    }
                }
            }
        },
    )
}
