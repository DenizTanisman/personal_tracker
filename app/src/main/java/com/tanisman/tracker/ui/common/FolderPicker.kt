package com.tanisman.tracker.ui.common

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp

/**
 * Choosing a folder, or making one on the spot.
 *
 * Filing is decided in the same second as the note, and a picker that can only
 * offer folders you already have sends you to another screen to make the one
 * you actually want — by which time the note is somewhere else. "+ Yeni" opens
 * a field in place.
 *
 * ## A wheel rather than a row of chips
 *
 * Folders are open-ended: there are three today and thirty in a year, and a row
 * of chips that fits now becomes four lines of wrapping later, pushing the save
 * button off the sheet. The wheel costs three rows whatever the list holds, and
 * the order it arrives in is most-used-first — so the folder you reach for most
 * is already under the marker and costs no scrolling at all.
 *
 * Chips are still right where the options are a fixed short list that all fit on
 * one line — priority, outcome, the expiry offsets. Hiding three words behind a
 * scroll would be worse, not better.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FolderPicker(
    label: String,
    options: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }

    // "Yok" is a row on the wheel rather than a chip beside it: on a wheel,
    // every answer has to be reachable by scrolling, and "no folder" is an
    // answer. A folder named a moment ago is on the list too — it exists
    // because this sheet just made it, even if the query has not caught up.
    val rows = buildList {
        add(NONE)
        addAll(options)
        selected?.takeIf { it !in options }?.let { add(it) }
    }

    Column(Modifier.fillMaxWidth()) {
        WheelPicker(
            label = label,
            options = rows,
            selected = selected ?: NONE,
            optionLabel = { it },
            onSelect = { onSelect(it.takeIf { row -> row != NONE }) },
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = { creating = !creating }) {
            Text(if (creating) "Vazgeç" else "+ Yeni")
        }
    }

    if (creating) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("$label adı") },
                singleLine = true,
                // A folder name is a label the whole archive is filed under, so
                // autocorrect does more harm here than a typo would.
                keyboardOptions = KeyboardOptions(
                    autoCorrect = false,
                    capitalization = KeyboardCapitalization.None,
                ),
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    onSelect(name.trim())
                    name = ""
                    creating = false
                },
                enabled = name.isNotBlank(),
            ) { Text("Ekle") }
        }
    }
}

/** The wheel's "no folder" row. Not a folder name anyone would type. */
private const val NONE = "— yok —"
