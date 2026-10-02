package com.tanisman.tracker.ui.widgets

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.repo.WidgetLayoutRepository
import com.tanisman.tracker.ui.common.Pill
import com.tanisman.tracker.ui.common.SectionHeader
import com.tanisman.tracker.ui.theme.TrackerColors
import com.tanisman.tracker.widget.hub.HubLayout
import com.tanisman.tracker.widget.hub.SectionType

/**
 * Arranging the home screen, from inside the app (contract §7).
 *
 * The launcher grid cannot do this: a widget dropped on another widget is not
 * an event any app can see, and `RemoteViews` has no drag. So the three
 * gestures the contract describes are buttons here — move, detach, move into —
 * which are the same list edits with the ambiguity taken out.
 *
 * Split and merge ask first. Reorder does not: it is one tap to put back, and a
 * confirmation on every nudge is how a list stops being worth arranging.
 */
@Composable
fun WidgetEditorScreen(
    onBack: () -> Unit,
    viewModel: WidgetEditorViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var adding by remember { mutableStateOf<String?>(null) }
    var moving by remember { mutableStateOf<Pair<String, String>?>(null) }
    var editingCategory by remember { mutableStateOf<CategoryTarget?>(null) }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Widget düzeni") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Geri") } },
                actions = {
                    if (state.canUndo) {
                        TextButton(onClick = viewModel::undo) { Text("Geri al") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { viewModel.addLayout("Widget") }) {
                Text("Widget ekle")
            }
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Bölümler yukarıdan aşağıya ekranda göründükleri sırada. Ağırlık " +
                    "satır cinsinden: yükseklik, launcher'ın verdiği alandan " +
                    "hesaplanır, piksel olarak saklanmaz.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.layouts.isEmpty()) {
                Text(
                    "Henüz widget yok. Ana ekrana ekleyince kendiliğinden bir tane " +
                        "oluşur, ya da buradan başlat.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            state.layouts.forEach { layout ->
                LayoutCard(
                    layout = layout,
                    others = state.layouts.filter { it.entity.id != layout.entity.id },
                    onAddSection = { adding = layout.entity.id },
                    onMove = { id, delta -> viewModel.move(layout.entity.id, id, delta) },
                    onWeight = { id, w -> viewModel.setWeight(layout.entity.id, id, w) },
                    onRemove = { id -> viewModel.removeSection(layout.entity.id, id) },
                    onSplit = { id -> viewModel.split(layout.entity.id, id) },
                    onMoveInto = { id -> moving = layout.entity.id to id },
                    onDelete = { viewModel.deleteLayout(layout.entity.id) },
                    onMergeLayout = { target -> viewModel.mergeLayout(layout.entity.id, target) },
                )
            }

            SectionHeader("Kategoriler", state.categories.size)
            Text(
                "Bir kategori, tek döşemenin arkasındaki uygulama klasörü. " +
                    "Widget'ta kategoriye dokununca klasör açılır.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.categories.forEach { category ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(category.title, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "${category.packageList.size} uygulama",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { editingCategory = CategoryTarget(category) }) {
                            Text("Düzenle")
                        }
                        TextButton(onClick = { viewModel.deleteCategory(category.id) }) {
                            Text("Sil", color = TrackerColors.Deficit)
                        }
                    }
                }
            }
            OutlinedButton(
                onClick = { editingCategory = CategoryTarget(null) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Kategori ekle") }

            Spacer(Modifier.height(96.dp))
        }
    }

    editingCategory?.let { target ->
        CategoryEditorSheet(
            existing = target.category,
            onDismiss = { editingCategory = null },
            onSave = { title, packages ->
                viewModel.saveCategory(target.category?.id, title, packages)
                editingCategory = null
            },
        )
    }

    adding?.let { layoutId ->
        AlertDialog(
            onDismissRequest = { adding = null },
            title = { Text("Bölüm ekle") },
            text = {
                Column {
                    SectionType.entries.forEach { type ->
                        TextButton(
                            onClick = {
                                viewModel.addSection(layoutId, type)
                                adding = null
                            },
                        ) { Text(type.label) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { adding = null }) { Text("Vazgeç") } },
        )
    }

    moving?.let { (sourceId, sectionId) ->
        val targets = state.layouts.filter { it.entity.id != sourceId }
        AlertDialog(
            onDismissRequest = { moving = null },
            title = { Text("Hangi widget'a taşınsın?") },
            text = {
                Column {
                    if (targets.isEmpty()) Text("Taşınacak başka widget yok.")
                    targets.forEach { target ->
                        TextButton(
                            onClick = {
                                viewModel.mergeInto(sectionId, target.entity.id)
                                moving = null
                            },
                        ) { Text(target.entity.name) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { moving = null }) { Text("Vazgeç") } },
        )
    }
}

@Composable
private fun LayoutCard(
    layout: WidgetLayoutRepository.Layout,
    others: List<WidgetLayoutRepository.Layout>,
    onAddSection: () -> Unit,
    onMove: (String, Int) -> Unit,
    onWeight: (String, Int) -> Unit,
    onRemove: (String) -> Unit,
    onSplit: (String) -> Unit,
    onMoveInto: (String) -> Unit,
    onDelete: () -> Unit,
    onMergeLayout: (String) -> Unit,
) {
    val sections = layout.forLayout.sortedBy { it.order }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(layout.entity.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        // Which slot on the grid this is, or that it is not on
                        // the grid yet — the difference decides whether editing
                        // it changes anything the user can see.
                        if (layout.entity.appWidgetId != null) {
                            "ana ekranda · ${sections.size} bölüm"
                        } else {
                            "ana ekranda değil · ${sections.size} bölüm"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onDelete) { Text("Sil", color = TrackerColors.Deficit) }
            }

            sections.forEachIndexed { index, section ->
                SectionRow(
                    section = section,
                    isFirst = index == 0,
                    isLast = index == sections.lastIndex,
                    canSplit = HubLayout.canSplit(sections),
                    onMove = onMove,
                    onWeight = onWeight,
                    onRemove = onRemove,
                    onSplit = onSplit,
                    onMoveInto = onMoveInto,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onAddSection) { Text("Bölüm ekle") }
                if (others.isNotEmpty() && sections.isNotEmpty()) {
                    OutlinedButton(onClick = { onMergeLayout(others.first().entity.id) }) {
                        Text("${others.first().entity.name}'a birleştir")
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionRow(
    section: HubLayout.Section,
    isFirst: Boolean,
    isLast: Boolean,
    canSplit: Boolean,
    onMove: (String, Int) -> Unit,
    onWeight: (String, Int) -> Unit,
    onRemove: (String) -> Unit,
    onSplit: (String) -> Unit,
    onMoveInto: (String) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    section.type.label,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onMove(section.id, -1) }, enabled = !isFirst) { Text("↑") }
                TextButton(onClick = { onMove(section.id, 1) }, enabled = !isLast) { Text("↓") }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Ağırlık",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                (HubLayout.MIN_WEIGHT..HubLayout.MAX_WEIGHT).forEach { w ->
                    Pill("$w", selected = section.weight == w) { onWeight(section.id, w) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onSplit(section.id) }, enabled = canSplit) {
                    Text("Ayır")
                }
                TextButton(onClick = { onMoveInto(section.id) }) { Text("Taşı") }
                TextButton(onClick = { onRemove(section.id) }) {
                    Text("Kaldır", color = TrackerColors.Deficit)
                }
            }
        }
    }
}


/** Wrapper so a null category still opens the sheet, for "add". */
private data class CategoryTarget(
    val category: com.tanisman.tracker.data.db.entity.WidgetCategoryEntity?,
)
