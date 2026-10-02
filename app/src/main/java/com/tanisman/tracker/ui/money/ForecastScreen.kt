package com.tanisman.tracker.ui.money

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.core.ForecastDay
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate

/**
 * Dağılım → Akış (D-087).
 *
 * One line, the balance at the end of each day, and one threshold. The
 * lowest point is named on the chart because it is the only point anyone
 * looks for; the list under it says what made it.
 */
@Composable
fun ForecastContent(viewModel: ForecastViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val forecast = state.forecast

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (forecast == null) {
            item { EmptyNote(if (state.loading) "Hesaplanıyor…" else "Tahmin yok.") }
            return@LazyColumn
        }
        val end = forecast.days.last()
        item {
            SectionCard {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Figure("Bugün", Money.format(forecast.startCash), modifier = Modifier.weight(1f))
                    Figure(
                        "${state.days} gün sonra",
                        Money.format(end.balance),
                        tone = if (end.balance < forecast.floor) TrackerColors.Deficit else TrackerColors.Income,
                        modifier = Modifier.weight(1f),
                    )
                    Figure(
                        "En düşük",
                        Money.format(forecast.lowestBalance),
                        tone = if (forecast.lowestBalance < forecast.floor) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
                val below = forecast.firstBelowFloor
                if (below != null) {
                    Text(
                        "${Dates.ddmm(LocalDate.parse(below))} tarihinde eşiğin altına iniyor. En düşük ${Money.format(forecast.lowestBalance)} · " +
                            "${Dates.ddmm(LocalDate.parse(forecast.lowestDate))}. Bir ödemeyi ertelemek ya da günlük harcamayı azaltmak bunu değiştirir.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TrackerColors.Deficit,
                    )
                } else {
                    Text(
                        "${state.days} gün boyunca bakiye ${Money.format(forecast.floor)} eşiğinin üstünde kalıyor.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TrackerColors.Done,
                    )
                }
            }
        }
        item {
            SectionCard(title = "Gün gün bakiye") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30, 60).forEach { d ->
                        FilterChip(selected = state.days == d, onClick = { viewModel.setDays(d) }, label = { Text("$d gün") })
                    }
                }
                BalanceChart(forecast.days, forecast.floor, forecast.lowestDate)
            }
        }
        item {
            SectionCard(title = "Günlük harcama varsayımı", subtitle = "Planlı ödemeler dışında her gün ne kadar harcanacağı") {
                Column {
                    PaceOption("Son 30 günün ortalaması", Money.format(state.average), state.pace == ForecastViewModel.Pace.AVERAGE) {
                        viewModel.setPace(ForecastViewModel.Pace.AVERAGE)
                    }
                    PaceOption("Günlük limit kadar", Money.format(state.cap), state.pace == ForecastViewModel.Pace.CAP) {
                        viewModel.setPace(ForecastViewModel.Pace.CAP)
                    }
                    PaceOption("Hiç harcamadan", "yalnız planlılar", state.pace == ForecastViewModel.Pace.NONE) {
                        viewModel.setPace(ForecastViewModel.Pace.NONE)
                    }
                }
            }
        }
        item {
            SectionCard(title = "Uyarı eşiği", subtitle = "Bakiye bunun altına inecekse Para ekranında kırmızı şerit çıkar") {
                FloorEditor(state.floor, viewModel::setFloor)
            }
        }
        item {
            SectionCard(title = "Planlı hareketler", subtitle = "${state.flows.size} kayıt · gün sonu bakiyesiyle") {
                if (state.flows.isEmpty()) InfoText("Bu aralıkta planlı ödeme ya da gelir yok.")
                val balanceOn = forecast.days.associate { it.date to it.balance }
                state.flows.forEach { flow ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            Dates.ddmm(flow.date),
                            style = MonoNumber,
                            color = if (flow.overdue) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(60.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            OneLine(flow.label + if (flow.overdue) " · gecikmiş" else "", style = MaterialTheme.typography.bodyMedium)
                            balanceOn[flow.date.toString()]?.let {
                                Text(
                                    "gün sonu ${Money.format(it)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (it < forecast.floor) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            Money.format(flow.amount, withSign = true),
                            style = MonoNumber,
                            color = if (flow.amount > 0) TrackerColors.Income else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PaceOption(title: String, value: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            value,
            style = if (value.any { it.isDigit() }) MonoNumber else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FloorEditor(floor: Long, onSave: (Long) -> Unit) {
    var text by remember(floor) { mutableStateOf(Money.format(floor).removeSuffix(" ₺")) }
    val parsed = Money.parse(text)?.takeIf { it >= 0 }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Eşik") },
            suffix = { Text("₺") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            textStyle = MonoNumber,
            modifier = Modifier.weight(1f),
        )
        Button(onClick = { onSave(parsed!!) }, enabled = parsed != null && parsed != floor) { Text("Kaydet") }
    }
}

/**
 * The balance at the end of each day, as steps: money moves on a day, not
 * gradually between two. Red where it is under the threshold, which is drawn
 * dashed; the zero line only when the balance goes below it.
 */
@Composable
private fun BalanceChart(days: List<ForecastDay>, floor: Long, lowestDate: String) {
    if (days.isEmpty()) return
    val measurer = rememberTextMeasurer()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val line = TrackerColors.Primary
    val bad = TrackerColors.Deficit
    val grid = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
    val label = TextStyle(color = muted, fontSize = MaterialTheme.typography.labelSmall.fontSize)
    val lowest = days.firstOrNull { it.date == lowestDate } ?: days.minBy { it.balance }
    val lowestIndex = days.indexOf(lowest)
    val summary = "Bakiye grafiği: bugün ${Money.format(days.first().balance)}, en düşük ${Money.format(lowest.balance)} " +
        "${lowest.date} tarihinde, son gün ${Money.format(days.last().balance)}"

    Canvas(
        Modifier.fillMaxWidth().height(220.dp).semantics { contentDescription = summary },
    ) {
        val top = 18.dp.toPx()
        val bottom = size.height - 20.dp.toPx()
        val hi = maxOf(days.maxOf { it.balance }, floor, 0L)
        val lo = minOf(days.minOf { it.balance }, floor, 0L)
        val span = (hi - lo).coerceAtLeast(1L).toFloat()
        fun y(v: Long) = top + (hi - v) / span * (bottom - top)
        val step = size.width / days.size
        fun x(i: Int) = i * step

        if (lo < 0L) drawLine(grid, Offset(0f, y(0)), Offset(size.width, y(0)), strokeWidth = 1.dp.toPx())
        drawLine(
            bad.copy(alpha = 0.7f),
            Offset(0f, y(floor)),
            Offset(size.width, y(floor)),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
        )
        val floorText = measurer.measure("eşik ${Money.format(floor)}", label.copy(color = bad))
        drawText(floorText, topLeft = Offset(size.width - floorText.size.width, (y(floor) - floorText.size.height - 2f).coerceAtLeast(0f)))

        // One flat step per day, and the rise or fall into the next.
        val stroke = 2.5.dp.toPx()
        days.forEachIndexed { i, d ->
            val colour = if (d.balance < floor) bad else line
            drawLine(colour, Offset(x(i), y(d.balance)), Offset(x(i) + step, y(d.balance)), strokeWidth = stroke)
            if (i + 1 < days.size) {
                val next = days[i + 1].balance
                drawLine(
                    if (next < floor) bad else line,
                    Offset(x(i + 1), y(d.balance)),
                    Offset(x(i + 1), y(next)),
                    strokeWidth = stroke,
                )
            }
        }

        // The lowest point, named.
        val lx = x(lowestIndex) + step / 2
        val ly = y(lowest.balance)
        drawCircle(if (lowest.balance < floor) bad else line, radius = 4.dp.toPx(), center = Offset(lx, ly))
        val lowText = measurer.measure(
            "${Money.format(lowest.balance)} · ${Dates.ddmm(LocalDate.parse(lowest.date))}",
            label.copy(color = if (lowest.balance < floor) bad else muted),
        )
        val lxText = (lx - lowText.size.width / 2).coerceIn(0f, size.width - lowText.size.width)
        val lyText = if (ly + 6.dp.toPx() + lowText.size.height < bottom) ly + 6.dp.toPx() else ly - lowText.size.height - 6.dp.toPx()
        drawText(lowText, topLeft = Offset(lxText, lyText))

        // Dates: today, the middle, the last day.
        listOf(0, days.size / 2, days.lastIndex).distinct().forEach { i ->
            val text = measurer.measure(if (i == 0) "bugün" else Dates.ddmm(LocalDate.parse(days[i].date)), label)
            val tx = (x(i) + step / 2 - text.size.width / 2).coerceIn(0f, size.width - text.size.width)
            drawText(text, topLeft = Offset(tx, size.height - text.size.height))
        }
        // The top of the scale, so the line has a size.
        val hiText = measurer.measure(Money.format(hi), label)
        drawText(hiText, topLeft = Offset(0f, 0f))
    }
}
