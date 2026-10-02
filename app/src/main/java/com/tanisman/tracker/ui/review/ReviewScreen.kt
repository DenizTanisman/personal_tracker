package com.tanisman.tracker.ui.review

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.contracts.WeekParser
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.ui.common.Figure
import com.tanisman.tracker.ui.common.SectionHeader
import com.tanisman.tracker.ui.common.WarningBanner
import com.tanisman.tracker.ui.theme.TrackerColors
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The weekly review (M11, flow C17).
 *
 * Plan adherence and hours worked are shown as two separate figures and are
 * never combined. A week can be 40% adherent and 45 hours worked; averaging
 * those into one "score" would hide both the discipline problem and the fact
 * that the work still happened.
 */
@Composable
fun ReviewScreen(
    onBack: () -> Unit,
    viewModel: ReviewViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Haftalık değerlendirme") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Geri") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(state.week, style = MaterialTheme.typography.titleLarge)

            val signals = state.signals
            if (signals == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                return@Column
            }

            // The numbers used to lead, and two percentages with no sentence
            // around them is a dashboard, not a review. This says what the week
            // was before asking anyone to read a figure.
            Text(
                weekSentence(signals.adherencePct, signals.hoursWorked),
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(4.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Figure(
                    "Plana uyum",
                    "%${signals.adherencePct}",
                    caption = "planlanan blokların yapılanı",
                    modifier = Modifier.weight(1f),
                )
                Figure(
                    "Çalışılan saat",
                    "%.1f".format(signals.hoursWorked),
                    caption = "planlı + plansız iş",
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                "Bu iki sayı ayrı tutulur; ortalaması alınmaz.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Figure(
                "Geriye dönük kayıt",
                "%${signals.retroRatioPct}",
                caption = "plan dışı kayıtların sonradan girileni",
            )

            // The three signals of §5.3, each meaning something different.
            if (signals.wrongSlot.isNotEmpty()) {
                WarningBanner(
                    title = "${signals.wrongSlot.size} blok üç kez kaçtı",
                    body = "Saat yanlış — planlayıcı bunları taşımalı: " +
                        signals.wrongSlot.take(3).joinToString(", ") { it.title },
                    tone = TrackerColors.Missed,
                )
            }
            if (signals.tooLarge.isNotEmpty()) {
                WarningBanner(
                    title = "${signals.tooLarge.size} blok üç kez ertelendi",
                    body = "İş çok büyük — bölünmeli: " +
                        signals.tooLarge.take(3).joinToString(", ") { it.title },
                    tone = TrackerColors.Snoozed,
                )
            }

            if (signals.carryover.isNotEmpty()) {
                SectionHeader("Haftaya kalanlar", signals.carryover.size)
                signals.carryover.take(8).forEach { block ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            block.title,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            when {
                                block.missCount > 0 -> "${block.missCount} kez kaçtı"
                                block.snoozeCount > 0 -> "${block.snoozeCount} kez ertelendi"
                                else -> "kaldı"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "Planlayıcıya gönder",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                "Aşağıdaki metni kopyalayıp sohbete yapıştır; gelecek haftanın " +
                    "programı bunun üzerine kurulur.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        copyToClipboard(context, state.exportText)
                        viewModel.recordExport()
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Metni kopyala") }
                OutlinedButton(
                    onClick = { viewModel.shiftWeek(-1) },
                    modifier = Modifier.weight(1f),
                ) { Text("Önceki hafta") }
            }
            // The raw block is for the planner, not the reader. It stays one
            // tap away rather than filling the screen with something nobody
            // reads on a phone.
            var showRaw by remember { mutableStateOf(false) }
            TextButton(onClick = { showRaw = !showRaw }) {
                Text(if (showRaw) "Metni gizle" else "Metni göster")
            }
            if (showRaw) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        state.exportText,
                        style = MaterialTheme.typography.bodySmall
                            .copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("WEEK INPUT", text))
}

@HiltViewModel
class ReviewViewModel @Inject constructor(
    private val plan: PlanRepository,
) : ViewModel() {

    data class State(
        val week: String = WeekParser.weekIdOf(LocalDate.now()),
        val signals: PlanRepository.WeekSignals? = null,
        val exportText: String = "",
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var offset = 0L

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            val week = WeekParser.weekIdOf(LocalDate.now().plusWeeks(offset))
            _state.update { it.copy(week = week) }
            val signals = plan.weekSignals(week)
            val text = plan.buildWeekInput(week)
            _state.update { it.copy(signals = signals, exportText = text) }
        }
    }

    fun shiftWeek(weeks: Long) {
        offset += weeks
        load()
    }

    fun recordExport() {
        viewModelScope.launch {
            plan.recordReview(_state.value.week, _state.value.exportText)
        }
    }
}


/**
 * One sentence for the week, before any number.
 *
 * "%20 · 0,6" is a reading nobody takes away from a screen; "planladığının
 * beşte birini yaptın" is.
 */
private fun weekSentence(adherencePct: Int, hoursWorked: Double): String {
    val hours = "%.1f".format(hoursWorked)
    val shape = when {
        adherencePct >= 80 -> "Planın büyük ölçüde tuttu"
        adherencePct >= 50 -> "Planın yarısından fazlası tuttu"
        adherencePct >= 25 -> "Planın küçük bir kısmı tuttu"
        else -> "Plan bu hafta tutmadı"
    }
    // No suffix on the number: Turkish attaches one by how the digits are
    // read, so %10 takes "unu" where %20 takes "sini", and a template cannot
    // know which.
    return "$shape — plana uyum %$adherencePct, çalışılan $hours saat."
}
