package com.tanisman.tracker.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.repo.SearchRepository
import com.tanisman.tracker.data.search.Snippet
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.TrackerColors

/**
 * Search (C10, C11).
 *
 * The result sheet opens **over** the list rather than replacing it, and moves
 * with prev/next inside the flattened result order. Navigating back to the list
 * to pick the next candidate is the thing that makes searching an archive
 * tedious enough to stop doing.
 */
@Composable
fun SearchScreen(viewModel: SearchViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var openIndex by remember { mutableStateOf<Int?>(null) }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = state.query,
            onValueChange = viewModel::setQuery,
            placeholder = { Text("Arşivde ara") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = viewModel::clear) { Icon(Icons.Default.Close, "Temizle") }
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        )

        // The chips write into the box rather than filtering beside it: what is
        // being shown is then always stated, the filter survives navigation,
        // and the language they write is the one the assistant will use (D-096).
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            QUICK_FILTERS.forEach { (label, token) ->
                val on = state.query.contains(token)
                // A filter that is on or off, so: a FilterChip, which draws a
                // tick when it is on. These used to be the same grey shape as
                // the facet counts below them and the tags on every result —
                // four different behaviours wearing one costume, and the only
                // way to find out which was which was to press it.
                FilterChip(
                    selected = on,
                    onClick = {
                        val next = if (on) {
                            state.query.replace(token, "").replace("  ", " ").trim()
                        } else {
                            (state.query.trim() + " " + token).trim()
                        }
                        viewModel.setQuery(next)
                    },
                    label = { Text(label) },
                    leadingIcon = if (on) {
                        {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }

        val results = state.results
        if (results == null) {
            EmptyStateBody(state.emptyState, onTopic = viewModel::setQuery)
            return@Column
        }

        val ordered = viewModel.ordered()

        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 96.dp)) {
            item {
                Text(
                    "${results.total} sonuç · ${results.elapsedMillis} ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            // Tapping a count narrows the query rather than filtering the list
            // in place: the box then says what is being shown, which is also
            // what makes the filter survive a back navigation.
            if (results.facets.topics.size > 1) {
                item {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        results.facets.topics.forEach { facet ->
                            // Not a toggle: pressing it adds a folder to the
                            // query and there is no "off". A suggestion chip
                            // says that — it is an action, not a state.
                            SuggestionChip(
                                onClick = { viewModel.setQuery("${state.query} #${facet.label}") },
                                label = { Text("${facet.label} ${facet.n}") },
                            )
                        }
                    }
                }
            }

            if (results.keyword.isNotEmpty()) {
                item { SectionHeader("Kelime eşleşmesi", results.keyword.size) }
                items(results.keyword, key = { "k-${it.id}" }) { item ->
                    ResultRow(
                        item = item,
                        score = null,
                        snippet = viewModel.snippet(item),
                        viewed = item.id in state.viewed,
                        onClick = { openIndex = ordered.indexOfFirst { o -> o.id == item.id } },
                    )
                }
            }

            // Appended below, never interleaved: a fuzzy hit above an exact one
            // makes the exact one look missing.
            when (results.semanticStatus) {
                SearchRepository.SemanticStatus.OK -> {
                    if (results.semantic.isNotEmpty()) {
                        item { SectionHeader("Anlamsal", results.semantic.size) }
                        items(results.semantic, key = { "s-${it.item.id}" }) { scored ->
                            ResultRow(
                                item = scored.item,
                                score = scored.score,
                                snippet = viewModel.snippet(scored.item),
                                viewed = scored.item.id in state.viewed,
                                onClick = {
                                    openIndex = ordered.indexOfFirst { o -> o.id == scored.item.id }
                                },
                            )
                        }
                    }
                }
                SearchRepository.SemanticStatus.MODEL_MISMATCH -> item {
                    WarningBanner(
                        title = "Anlamsal arama kapalı",
                        body = "Kayıtlı vektörler başka bir modelden. Yeniden zenginleştirme gerekiyor.",
                        tone = TrackerColors.Snoozed,
                    )
                }
                SearchRepository.SemanticStatus.UNAVAILABLE -> item {
                    WarningBanner(
                        title = "Anlamsal arama kullanılamıyor",
                        tone = TrackerColors.Snoozed,
                    )
                }
                SearchRepository.SemanticStatus.NO_VECTORS -> Unit
            }

            if (results.total == 0 && !state.searching) {
                item { EmptyNote("Sonuç yok.") }
            }
        }
    }

    openIndex?.let { index ->
        val ordered = viewModel.ordered()
        if (index in ordered.indices) {
            ResultSheet(
                item = ordered[index],
                position = index + 1,
                total = ordered.size,
                onPrevious = { if (index > 0) openIndex = index - 1 },
                onNext = { if (index < ordered.size - 1) openIndex = index + 1 },
                onDismiss = { openIndex = null },
                onViewed = { viewModel.markViewed(ordered[index]) },
            )
        }
    }
}

/** The filters worth one tap. The rest are typed, which the box explains. */
private val QUICK_FILTERS = listOf(
    "linkler" to "tür:link",
    "notlar" to "tür:not",
    "yüksek" to "öncelik:yüksek",
    "son 7 gün" to "son:7g",
    "işler" to "sonuç:iş",
)

@Composable
private fun EmptyStateBody(state: SearchRepository.EmptyState?, onTopic: (String) -> Unit) {
    if (state == null) return
    LazyColumn(Modifier.fillMaxSize()) {
        item { SectionHeader("Konular") }
        item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                state.topics.forEach { topic ->
                    SuggestionChip(
                        onClick = { onTopic(topic.name) },
                        label = { Text("${topic.name} ${topic.useCount}") },
                    )
                }
            }
        }
        if (state.thisWeek.isNotEmpty()) {
            item { SectionHeader("Bu hafta", state.thisWeek.size) }
            items(state.thisWeek, key = { "w-${it.id}" }) { item ->
                ResultRow(item, null, false, {})
            }
        }
        if (state.longUntouched.isNotEmpty()) {
            item { SectionHeader("Uzun süredir dokunulmamış", state.longUntouched.size) }
            items(state.longUntouched, key = { "u-${it.id}" }) { item ->
                ResultRow(item, null, false, {})
            }
        }
        if (state.orphans.isNotEmpty()) {
            item { SectionHeader("Ne klasörü ne bağı var", state.orphans.size) }
            items(state.orphans, key = { "o-${it.id}" }) { item ->
                ResultRow(item, null, false, {})
            }
        }
    }
}

@Composable
private fun ResultRow(
    item: ItemEntity,
    score: Float?,
    viewed: Boolean,
    onClick: () -> Unit,
    snippet: Snippet? = null,
) {
    val alpha = if (viewed) 0.45f else 1f
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    item.why,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (snippet != null) {
                    SnippetText(snippet, alpha)
                }
                val meta = listOfNotNull(item.topic, item.subtopic).joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                    )
                }
            }
            if (score != null) {
                Text(
                    "%.2f".format(score),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
}

/**
 * The matched words, marked, in the spelling they were written in (ÜR-06).
 *
 * The offsets come from the folded text and are used against the original,
 * which only works because folding maps one character to one character. The
 * ellipses say the line was cut, so a snippet starting mid-sentence does not
 * read as a note that starts mid-sentence.
 */
@Composable
private fun SnippetText(snippet: Snippet, alpha: Float) {
    val mark = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
    val text = buildAnnotatedString {
        if (snippet.startsMidText) append("… ")
        val base = length
        append(snippet.text)
        for (range in snippet.highlights) {
            addStyle(
                SpanStyle(background = mark, fontWeight = FontWeight.SemiBold),
                base + range.first,
                (base + range.last + 1).coerceAtMost(length),
            )
        }
        if (snippet.endsMidText) append(" …")
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ResultSheet(
    item: ItemEntity,
    position: Int,
    total: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onDismiss: () -> Unit,
    onViewed: () -> Unit,
) {
    LaunchedEffect(item.id) { onViewed() }
    val context = LocalContext.current

    // Prev/next were two icons at the top, above the thing they moved through,
    // and the sheet opened at a height it would not leave — a title, a stray
    // "3 / 5", and a raw URL running off the edge. Walking the results is the
    // action here, so it lives in the footer where actions live.
    SheetFrame(
        title = item.why,
        subtitle = listOfNotNull(item.topic, item.subtopic, item.priority)
            .joinToString(" · ")
            .takeIf { it.isNotEmpty() },
        onDismiss = onDismiss,
        footer = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onPrevious,
                    enabled = position > 1,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = null)
                    Text("Önceki", maxLines = 1)
                }
                Text(
                    "$position / $total",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onNext,
                    enabled = position < total,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Sonraki", maxLines = 1)
                    Icon(Icons.Default.ChevronRight, contentDescription = null)
                }
            }
        },
    ) {
        item.url?.let { url ->
            // The word, not the address — the same rule the note sheet and the
            // inbox row already follow.
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri()),
                        )
                    }
                },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
            ) { Text("Bağlantıyı aç") }
        }
        item.note?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge)
        }
        item.summary?.takeIf { it.trim() != item.why.trim() }?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
