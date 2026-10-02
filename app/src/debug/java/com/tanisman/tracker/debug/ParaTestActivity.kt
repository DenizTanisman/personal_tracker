package com.tanisman.tracker.debug

import android.app.DatePickerDialog
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tanisman.tracker.core.MoneyState
import com.tanisman.tracker.ui.common.Money
import com.tanisman.tracker.ui.theme.TrackerTheme
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * The money test mode's full panel, opened from the bar's ⋯.
 *
 * Everything the terminal panel does, inside the app: move the date (through
 * [ParaBridge], since only the computer can move the clock), put money in or
 * take it out, add or remove a payment owed, and start again. The figures at
 * the top are the ones the Para screen shows, read the same way.
 */
@AndroidEntryPoint
class ParaTestActivity : ComponentActivity() {

    @Inject lateinit var actions: MoneyTestActions

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TrackerTheme {
                Surface(Modifier.fillMaxSize()) {
                    Panel(actions = actions, onClose = { finish() })
                }
            }
        }
    }

    @Composable
    private fun Panel(actions: MoneyTestActions, onClose: () -> Unit) {
        val scope = rememberCoroutineScope()
        val focus = LocalFocusManager.current
        var today by remember { mutableStateOf(LocalDate.now()) }
        var figures by remember { mutableStateOf<MoneyState?>(null) }
        var message by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        var confirmReset by remember { mutableStateOf(false) }
        var confirmRevert by remember { mutableStateOf(false) }
        var point by remember { mutableStateOf<Pair<MoneyTestActions.Checkpoint, Int>?>(null) }
        var cashText by remember { mutableStateOf("") }
        var owedText by remember { mutableStateOf("") }
        var owedDays by remember { mutableStateOf("1") }
        var owedName by remember { mutableStateOf("") }

        suspend fun refresh() {
            today = LocalDate.now()
            figures = runCatching { actions.state(today) }.getOrNull()
            point = runCatching { actions.checkpointInfo() }.getOrNull()
        }
        LaunchedEffect(Unit) { refresh() }

        // Money moves happen here and stay here; a date move needs the
        // computer and reopens the app on the new day.
        fun money(label: String, block: suspend () -> String) {
            busy = true
            scope.launch {
                val before = figures?.headroom
                val reply = runCatching { block() }.getOrElse { "error=${it.message}" }
                refresh()
                val after = figures?.headroom
                message = if (reply.startsWith("ok")) {
                    val moved = if (before != null && after != null && before != after) {
                        " · Harcanabilir ${Money.format(after - before, withSign = true)}"
                    } else {
                        ""
                    }
                    "$label$moved"
                } else {
                    reply.removePrefix("error=").substringBefore(";")
                }
                busy = false
            }
        }

        fun moveTo(day: LocalDate?) {
            busy = true
            message = "Tarih değiştiriliyor…"
            scope.launch {
                val reply = if (day == null) {
                    ParaBridge.realDate(this@ParaTestActivity)
                } else {
                    ParaBridge.moveTo(this@ParaTestActivity, day)
                }
                if (reply?.startsWith("ok") == true) {
                    ParaBridge.reopenOnMoney(this@ParaTestActivity)
                    finish()
                } else {
                    message = reply ?: ParaBridge.NOT_RUNNING
                    busy = false
                }
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Room for the test bar, which floats over the top of every screen.
            Spacer(Modifier.height(48.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Para test modu", style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onClose) { Text("Kapat") }
            }

            // ── Date ────────────────────────────────────────────────────
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Uygulamanın tarihi", style = MaterialTheme.typography.labelLarge)
                    Text(
                        today.format(LONG_DATE),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val drift = java.time.temporal.ChronoUnit.DAYS.between(realToday(), today)
                    Text(
                        if (drift == 0L) "gerçek tarih" else "gerçek tarihten ${if (drift > 0) "+" else ""}$drift gün",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = !busy, onClick = { moveTo(today.minusMonths(1)) }) { Text("−1 ay") }
                        OutlinedButton(enabled = !busy, onClick = { moveTo(today.minusWeeks(1)) }) { Text("−1 hafta") }
                        OutlinedButton(enabled = !busy, onClick = { moveTo(today.minusDays(1)) }) { Text("−1 gün") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, onClick = { moveTo(today.plusDays(1)) }) { Text("+1 gün") }
                        Button(enabled = !busy, onClick = { moveTo(today.plusWeeks(1)) }) { Text("+1 hafta") }
                        Button(enabled = !busy, onClick = { moveTo(today.plusMonths(1)) }) { Text("+1 ay") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = !busy, onClick = {
                            DatePickerDialog(
                                this@ParaTestActivity,
                                { _, y, m, d -> moveTo(LocalDate.of(y, m + 1, d)) },
                                today.year,
                                today.monthValue - 1,
                                today.dayOfMonth,
                            ).show()
                        }) { Text("Tarih seç…") }
                        OutlinedButton(enabled = !busy, onClick = { moveTo(null) }) { Text("Bugüne dön") }
                    }
                }
            }

            // ── Figures ─────────────────────────────────────────────────
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val f = figures
                    if (f == null) {
                        Text("Rakamlar okunuyor…")
                    } else {
                        Figure("Nakit", f.cash)
                        Figure("Ödenmezler", f.commitments)
                        Figure("Rezerv", f.reservesHeld)
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        Figure("Harcanabilir", f.headroom, bold = true)
                        Figure("Günlük tavan", f.dailyCap)
                        Text(
                            if (f.horizonOpenEnded) {
                                "Ufuk: planlı gelir yok, ay sonuna (${shortDate(f.horizonEnd)}) · ${f.horizonDays} gün"
                            } else {
                                "Ufuk: sıradaki gelir ${shortDate(f.horizonEnd)} · ${f.horizonDays} gün"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            message?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }

            // ── Ana para ────────────────────────────────────────────────
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Ana para", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Bugün tarihli bir giriş ya da çıkış yazar; Nakit ve Harcanabilir o kadar değişir.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val amount = Money.parse(cashText)?.takeIf { it > 0 }
                    // The buttons sit beside the field: below it, the keyboard
                    // the field just opened covers them.
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = cashText,
                            onValueChange = { cashText = it },
                            label = { Text("Tutar") },
                            suffix = { Text("₺") },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(enabled = !busy && amount != null, onClick = {
                            focus.clearFocus()
                            money("Ana para +${Money.format(amount!!)}") { actions.cash(amount, LocalDate.now()) }
                        }) { Text("Ekle") }
                        OutlinedButton(enabled = !busy && amount != null, onClick = {
                            focus.clearFocus()
                            money("Ana para −${Money.format(amount!!)}") { actions.cash(-amount, LocalDate.now()) }
                        }) { Text("Çıkar") }
                    }
                }
            }

            // ── Ödenmez ─────────────────────────────────────────────────
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Ödenmez", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "İleri tarihli, henüz ödenmemiş bir ödeme yazar. Sıradaki gelirden önceyse " +
                            "Ödenmezler'e girer; sonraysa ufuk ona gelene kadar görünmez.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = owedText,
                        onValueChange = { owedText = it },
                        label = { Text("Tutar") },
                        suffix = { Text("₺") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = owedDays,
                            onValueChange = { owedDays = it.filter(Char::isDigit) },
                            label = { Text("Kaç gün sonra") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = owedName,
                            onValueChange = { owedName = it },
                            label = { Text("Adı") },
                            placeholder = { Text("Test ödenmez") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                            singleLine = true,
                            modifier = Modifier.weight(1.4f),
                        )
                    }
                    val owed = Money.parse(owedText)?.takeIf { it > 0 }
                    val days = owedDays.toLongOrNull() ?: 1L
                    Button(enabled = !busy && owed != null, onClick = {
                        focus.clearFocus()
                        val name = owedName.ifBlank { "Test ödenmez" }
                        money("Ödenmez +${Money.format(owed!!)}, ${LocalDate.now().plusDays(days).format(SHORT)}") {
                            actions.commit(owed, LocalDate.now().plusDays(days), name)
                        }
                    }) { Text("Ekle") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = !busy, onClick = {
                            money("Son test ödenmezi kaldırıldı") { actions.uncommit(all = false) }
                        }) { Text("Sonuncuyu kaldır") }
                        OutlinedButton(enabled = !busy, onClick = {
                            money("Test ödenmezleri kaldırıldı") { actions.uncommit(all = true) }
                        }) { Text("Hepsini kaldır") }
                    }
                }
            }

            // ── Undo ────────────────────────────────────────────────────
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Değişiklikleri geri al", style = MaterialTheme.typography.titleMedium)
                    val p = point
                    Text(
                        if (p == null) {
                            "Kayıt noktası yok."
                        } else {
                            val (cp, changes) = p
                            "Kayıt noktası: ${cp.label} · ${cp.date.format(SHORT_YEAR)}" +
                                (if (cp.at.length >= 16) " ${cp.at.substring(11, 16)}" else "") +
                                "\nSonrasında $changes değişiklik (otomatik olanlar dahil)"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "Kayıt noktasından sonra yapılan her şey geri alınır: girdiğin işlemler, " +
                            "Ödendi / Atla / Ertele, test kayıtları. 3 aylık geçmiş ve senaryo " +
                            "yerinde kalır; tarih kayıt noktasındaki güne döner.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !busy && p != null && p.second > 0,
                            onClick = { confirmRevert = true },
                        ) { Text("Geri al") }
                        OutlinedButton(enabled = !busy, onClick = {
                            money("Kayıt noktası alındı: ${LocalDate.now().format(SHORT_YEAR)}") {
                                actions.checkpoint("Kayıt noktası", LocalDate.now())
                            }
                        }) { Text("Kayıt noktası al") }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Text(
                        "Bir şey bozulursa: uygulamayı silip senaryoyu sıfırdan kurar, tarihi gerçek güne döndürür.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(enabled = !busy, onClick = { confirmReset = true }) {
                        Text("Tamamen baştan kur", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        if (confirmRevert) {
            val (cp, changes) = point ?: (null to 0)
            AlertDialog(
                onDismissRequest = { confirmRevert = false },
                title = { Text("Değişiklikler geri alınsın mı?") },
                text = {
                    Text(
                        "${cp?.label ?: "Kayıt noktası"} (${cp?.date?.format(SHORT_YEAR)}) sonrasındaki " +
                            "$changes değişiklik geri alınır ve tarih o güne döner.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmRevert = false
                        busy = true
                        message = "Geri alınıyor — uygulama kapanıp yeniden açılacak…"
                        scope.launch {
                            // The computer stops this app to cut the log back;
                            // if it answers, this process is about to end.
                            val reply = ParaBridge.revert(this@ParaTestActivity)
                            if (reply?.startsWith("ok") != true) {
                                message = reply ?: ParaBridge.NOT_RUNNING
                                busy = false
                            }
                        }
                    }) { Text("Geri al") }
                },
                dismissButton = { TextButton(onClick = { confirmRevert = false }) { Text("Vazgeç") } },
            )
        }

        if (confirmReset) {
            AlertDialog(
                onDismissRequest = { confirmReset = false },
                title = { Text("Tamamen baştan kurulsun mu?") },
                text = {
                    Text(
                        "Uygulama silinip yeniden kurulur, senaryo baştan yüklenir ve tarih gerçek " +
                            "güne döner. Yaklaşık yarım dakika sürer.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmReset = false
                        busy = true
                        message = "Sıfırlanıyor — uygulama kapanıp yeniden açılacak…"
                        scope.launch {
                            // The computer uninstalls this app; if it answers,
                            // this process is about to end.
                            val reply = ParaBridge.reset(this@ParaTestActivity)
                            if (reply?.startsWith("ok") != true) {
                                message = reply ?: ParaBridge.NOT_RUNNING
                                busy = false
                            }
                        }
                    }) { Text("Baştan kur", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Vazgeç") } },
            )
        }
    }

    @Composable
    private fun Figure(name: String, minor: Long, bold: Boolean = false) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, fontWeight = if (bold) FontWeight.SemiBold else null)
            Text(
                Money.format(minor),
                fontWeight = if (bold) FontWeight.SemiBold else null,
                color = if (minor < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }
    }

    /**
     * The computer's date, as far as this device knows it: the clock the test
     * moved away from. The difference is only shown, never computed with.
     */
    private fun realToday(): LocalDate = runCatching {
        LocalDate.parse(java.io.File(filesDir, "para-bridge/real-date").readText().trim())
    }.getOrDefault(LocalDate.now())

    private fun shortDate(iso: String): String =
        runCatching { LocalDate.parse(iso).format(SHORT) }.getOrDefault(iso)

    private companion object {
        val LONG_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy, EEEE", Locale.forLanguageTag("tr"))
        val SHORT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM")
        val SHORT_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    }
}
