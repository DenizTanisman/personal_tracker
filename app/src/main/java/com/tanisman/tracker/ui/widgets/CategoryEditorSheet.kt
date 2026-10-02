package com.tanisman.tracker.ui.widgets

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tanisman.tracker.data.db.entity.WidgetCategoryEntity

/**
 * Choosing which apps sit behind a tile.
 *
 * The list is every launchable app on the phone, read at the moment the sheet
 * opens. It is not cached: a stored list is wrong the first time something is
 * installed, and a folder holding an app that is gone is worse than one missing
 * an app that is there.
 *
 * The chosen apps are shown at the top in the order they were picked, because
 * that is the order they appear in the folder — and an order the user cannot
 * see is an order they cannot arrange.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryEditorSheet(
    existing: WidgetCategoryEntity?,
    onDismiss: () -> Unit,
    onSave: (title: String, packages: List<String>) -> Unit,
) {
    val context = LocalContext.current
    val installed = remember { AppPicker.installed(context) }
    var title by remember { mutableStateOf(existing?.title.orEmpty()) }
    var chosen by remember { mutableStateOf(existing?.packageList.orEmpty()) }
    var filter by remember { mutableStateOf("") }

    val labels = remember(installed) { installed.associate { it.packageName to it.label } }
    val visible = remember(filter, installed) {
        if (filter.isBlank()) {
            installed
        } else {
            installed.filter { it.label.contains(filter, ignoreCase = true) }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (existing == null) "Yeni kategori" else "Kategoriyi düzenle",
                style = MaterialTheme.typography.titleLarge,
            )
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Ad") },
                placeholder = { Text("Sosyal") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (chosen.isNotEmpty()) {
                Text(
                    "Seçilenler (${chosen.size}) — dokunarak çıkar",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    chosen.forEach { name ->
                        AssistChip(
                            onClick = { chosen = chosen - name },
                            label = { Text(labels[name] ?: name.substringAfterLast('.')) },
                        )
                    }
                }
                if (chosen.size > 9) {
                    // Nine to a page; a tenth makes a second page rather than
                    // smaller tiles, which is how a folder becomes unusable one
                    // app at a time.
                    Text(
                        "Dokuzdan fazlası ikinci sayfaya geçer.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                label = { Text("Uygulama ara") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(visible, key = { it.packageName }) { app ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = app.packageName in chosen,
                            onCheckedChange = { checked ->
                                chosen = if (checked) {
                                    chosen + app.packageName
                                } else {
                                    chosen - app.packageName
                                }
                            },
                        )
                        Text(app.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            Button(
                onClick = { onSave(title.trim(), chosen) },
                enabled = title.isNotBlank() && chosen.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Kaydet") }
        }
    }
}
