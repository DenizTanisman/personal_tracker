package com.tanisman.tracker.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.tanisman.tracker.data.repo.ReminderRepository
import com.tanisman.tracker.ui.theme.TrackerTheme
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.launch

/**
 * The screen that opens when a countdown widget is dropped on the home screen.
 *
 * Two ways in, because both are real: pick a subject deadline the quarter
 * already declares, or type a date. The suggestions exist so that the common
 * case — "Sınav", a date already written in `quarter.yaml` — is one tap and
 * cannot be typo'd, and the manual field exists because not everything worth
 * counting down to is in a contract.
 *
 * The result is `RESULT_CANCELED` unless the user finishes. Android removes a
 * widget whose configuration activity was cancelled, which is correct: a
 * countdown with no date is a blank square.
 */
@AndroidEntryPoint
class CountdownConfigActivity : ComponentActivity() {

    @Inject lateinit var reminders: Provider<ReminderRepository>

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        setContent {
            TrackerTheme {
                var label by remember { mutableStateOf("") }
                var day by remember { mutableStateOf("") }
                var month by remember { mutableStateOf("") }
                var year by remember { mutableStateOf(LocalDate.now().year.toString()) }
                var suggestions by remember { mutableStateOf<List<Pair<String, LocalDate>>>(emptyList()) }
                var existingId by remember { mutableStateOf<String?>(null) }
                var error by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(Unit) {
                    suggestions = runCatching { reminders.get().deadlineSuggestions() }.getOrDefault(emptyList())
                    // Re-opening a configured widget edits it rather than
                    // creating a second countdown for the same square.
                    existingId = CountdownWidget.boundId(this@CountdownConfigActivity, appWidgetId)
                    existingId?.let { id ->
                        reminders.get().countdown(id)?.let { row ->
                            label = row.label
                            runCatching { LocalDate.parse(row.targetDate) }.getOrNull()?.let {
                                day = it.dayOfMonth.toString()
                                month = it.monthValue.toString()
                                year = it.year.toString()
                            }
                        }
                    }
                }

                Surface(color = MaterialTheme.colorScheme.background) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Sayaç", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Bir tarih gir, widget kaç gün kaldığını gösterir.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        if (suggestions.isNotEmpty()) {
                            Text(
                                "quarter.yaml'daki tarihler",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            suggestions.forEach { (name, date) ->
                                OutlinedButton(
                                    onClick = {
                                        label = name
                                        day = date.dayOfMonth.toString()
                                        month = date.monthValue.toString()
                                        year = date.year.toString()
                                        error = null
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("$name · ${com.tanisman.tracker.ui.common.Dates.ddmm(date)}.${date.year}")
                                }
                            }
                            HorizontalDivider()
                        }

                        OutlinedTextField(
                            value = label,
                            onValueChange = { label = it.take(24); error = null },
                            label = { Text("Etiket") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // Three number fields rather than a date picker dialog:
                        // this activity is launched from the home screen and has
                        // to work without a second modal on top of it.
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NumberField(day, { day = it; error = null }, "Gün", Modifier.weight(1f))
                            NumberField(month, { month = it; error = null }, "Ay", Modifier.weight(1f))
                            NumberField(year, { year = it; error = null }, "Yıl", Modifier.weight(1.4f))
                        }

                        error?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }

                        Button(
                            onClick = {
                                val date = parseDate(day, month, year)
                                when {
                                    label.isBlank() -> error = "Etiket boş olamaz"
                                    date == null -> error = "Tarih geçerli değil"
                                    else -> commit(label.trim(), date, existingId)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (existingId == null) "Ekle" else "Kaydet") }
                    }
                }
            }
        }
    }

    @Composable
    private fun NumberField(
        value: String,
        onChange: (String) -> Unit,
        label: String,
        modifier: Modifier,
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = { text -> onChange(text.filter { it.isDigit() }.take(4)) },
            label = { Text(label) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = modifier,
        )
    }

    /** Null for anything that is not a real calendar date — 31 February included. */
    private fun parseDate(day: String, month: String, year: String): LocalDate? = runCatching {
        LocalDate.of(year.toInt(), month.toInt(), day.toInt())
    }.getOrNull()

    private fun commit(label: String, date: LocalDate, existingId: String?) {
        lifecycleScope.launch {
            val id = reminders.get().saveCountdown(existingId, label, date)
            CountdownWidget.bind(this@CountdownConfigActivity, appWidgetId, id)
            setResult(
                Activity.RESULT_OK,
                Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
            )
            finish()
        }
    }
}
