package com.tanisman.tracker.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow

/**
 * A labelled dropdown.
 *
 * The app used rows of pills for every choice, which reads well for two or three
 * and stops working at five: a row of "1 · 2 · 3 · 5 · 12 ay" plus a row of
 * categories plus a row of directions is most of a sheet spent on options the
 * user picks once. A dropdown costs one line whatever the list holds.
 *
 * Pills are still right where the choice is binary and always visible — gider
 * versus gelir is two states the user switches between constantly, and hiding
 * one behind a menu would be worse.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> DropdownField(
    label: String,
    value: T?,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    /** Shown greyed when nothing is chosen yet. */
    placeholder: String = "Seç",
    enabled: Boolean = true,
    /** An extra row at the bottom, for "create a new one" and the like. */
    trailingAction: Pair<String, () -> Unit>? = null,
) {
    var open by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(
        expanded = open && enabled,
        onExpandedChange = { if (enabled) open = it },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = value?.let(optionLabel) ?: "",
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(label) },
            placeholder = {
                Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant)
            },
            singleLine = true,
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(androidx.compose.material3.MenuAnchorType.PrimaryNotEditable, enabled),
        )
        ExposedDropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(optionLabel(option), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    onClick = {
                        onSelect(option)
                        open = false
                    },
                )
            }
            trailingAction?.let { (text, action) ->
                DropdownMenuItem(
                    text = { Text(text, color = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        open = false
                        action()
                    },
                )
            }
        }
    }
}

/** Wraps a plain string list, which is most of the call sites. */
@Composable
fun DropdownField(
    label: String,
    value: String?,
    options: List<String>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Seç",
    enabled: Boolean = true,
    trailingAction: Pair<String, () -> Unit>? = null,
) {
    Box(modifier) {
        DropdownField(
            label = label,
            value = value?.takeIf { it.isNotBlank() },
            options = options,
            optionLabel = { it },
            onSelect = onSelect,
            modifier = Modifier.fillMaxWidth(),
            placeholder = placeholder,
            enabled = enabled,
            trailingAction = trailingAction,
        )
    }
}

/**
 * The month counts the app offers, everywhere a number of months is asked for.
 *
 * Not 1..12. A subscription is monthly, quarterly, half-yearly or yearly in
 * practice, and a list of twelve identical-looking rows makes the user read all
 * of them to find the four that matter.
 */
val MONTH_CHOICES = listOf(1, 2, 3, 5, 12)

fun monthLabel(months: Int): String = "$months ay"
