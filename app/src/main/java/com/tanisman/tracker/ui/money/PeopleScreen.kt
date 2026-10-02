package com.tanisman.tracker.ui.money

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.data.repo.MoneyRepository.PersonMove
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate

/**
 * Kişiler (D-088).
 *
 * Who owes the user and whom the user owes, one card each, with the figure in
 * words: a signed number next to a name does not say which way the debt runs,
 * and that is the only thing anybody wants to know about it.
 */
@Composable
fun PeopleScreen(
    onBack: () -> Unit,
    viewModel: PeopleViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var adding by remember { mutableStateOf(false) }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    SubScreen(
        "Kişiler",
        onBack,
        snackbar = snackbar,
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Kişi ekle") })
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Figure("Alacağın", Money.format(state.owedToMe), tone = TrackerColors.Income, modifier = Modifier.weight(1f))
                        Figure("Borcun", Money.format(state.iOwe), tone = TrackerColors.Deficit, modifier = Modifier.weight(1f))
                    }
                    InfoText("Verilen borç harcama değildir; paylaşılan hesapta yalnız senin payın harcama sayılır.")
                }
            }
            if (state.people.isEmpty() && !state.loading) {
                item { EmptyNote("Henüz kimse yok. Borç verdiğin, borç aldığın ya da hesabı paylaştığın birini Kişi ekle ile ekle.") }
            }
            items(state.people, key = { it.id }) { person ->
                Surface(
                    onClick = { viewModel.open(person) },
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(person.name, owedTone(person.balance).takeIf { person.balance != 0L } ?: MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(person.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(owedText(person.balance), style = MaterialTheme.typography.bodyMedium, color = owedTone(person.balance))
                            if (person.planned != 0L) {
                                InfoText(
                                    "planlı: " + if (person.planned < 0) "${Money.format(-person.planned)} gelecek" else "${Money.format(person.planned)} gidecek",
                                )
                            }
                        }
                        Text(
                            Money.format(kotlin.math.abs(person.balance)),
                            style = MonoNumber.copy(fontWeight = FontWeight.SemiBold),
                            color = owedTone(person.balance),
                        )
                    }
                }
            }
        }
    }

    if (adding) {
        AddPersonSheet(onDismiss = { adding = false }, onAdd = { viewModel.add(it); adding = false })
    }

    state.open?.let { person ->
        PersonSheet(
            person = person,
            history = state.history,
            categories = state.categories,
            onDismiss = { viewModel.open(null) },
            onMove = viewModel::move,
            onShare = viewModel::share,
            onSettle = viewModel::settle,
        )
    }
}

private fun owedText(balance: Long): String = when {
    balance > 0 -> "sana ${Money.format(balance)} borçlu"
    balance < 0 -> "ona ${Money.format(-balance)} borçlusun"
    else -> "hesap kapalı"
}

@Composable
private fun owedTone(balance: Long) = when {
    balance > 0 -> TrackerColors.Income
    balance < 0 -> TrackerColors.Deficit
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun AddPersonSheet(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    SheetFrame(
        title = "Kişi ekle",
        onDismiss = onDismiss,
        footer = { PrimaryButton("Ekle", { onAdd(name) }, enabled = name.isNotBlank()) },
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Ad") },
            placeholder = { Text("Ali") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** What can happen with one person; "Hesap paylaş" is the only one with two amounts. */
private enum class Action(val label: String, val hint: String) {
    LENT("Borç verdim", "Nakitten çıkar, o sana borçlanır"),
    BORROWED("Borç aldım", "Nakde girer, sen ona borçlanırsın"),
    THEY_PAID("Geri ödedi", "Sana olan borcunu ödedi"),
    I_PAID("Geri ödedim", "Ona olan borcunu ödedin"),
    SHARE("Hesap paylaş", "Birlikte yenen, paylaşılan bir hesap"),
}

@Composable
private fun PersonSheet(
    person: MoneyRepository.Person,
    history: List<MoneyRepository.PersonLine>,
    categories: List<String>,
    onDismiss: () -> Unit,
    onMove: (PersonMove, Long, LocalDate) -> Unit,
    onShare: (total: Long, theirShare: Long, category: String, iPaid: Boolean, date: LocalDate) -> Unit,
    onSettle: () -> Unit,
) {
    val today = LocalDate.now()
    var action by remember { mutableStateOf(Action.LENT) }
    var amountText by remember { mutableStateOf("") }
    var shareText by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(categories.firstOrNull { it == "Yemek" } ?: categories.firstOrNull().orEmpty()) }
    var iPaid by remember { mutableStateOf(true) }
    var date by remember { mutableStateOf(today) }
    var confirmSettle by remember { mutableStateOf(false) }
    val amount = Money.parse(amountText)?.takeIf { it > 0 }
    val share = Money.parse(shareText)?.takeIf { it >= 0 }
    val sharing = action == Action.SHARE
    val canSave = amount != null && (!sharing || (share != null && share <= amount && category.isNotBlank()))

    SheetFrame(
        title = person.name,
        subtitle = owedText(person.balance),
        onDismiss = onDismiss,
        tall = true,
        footer = {
            PrimaryButton(
                if (!sharing && date > today) "Planla · ${spokenDate(date)}" else "Kaydet",
                {
                    when (action) {
                        Action.SHARE -> onShare(amount!!, share!!, category, iPaid, date)
                        Action.LENT -> onMove(PersonMove.LENT, amount!!, date)
                        Action.BORROWED -> onMove(PersonMove.BORROWED, amount!!, date)
                        Action.THEY_PAID -> onMove(PersonMove.THEY_PAID, amount!!, date)
                        Action.I_PAID -> onMove(PersonMove.I_PAID, amount!!, date)
                    }
                    amountText = ""
                    shareText = ""
                },
                enabled = canSave,
            )
            if (person.balance != 0L) {
                TextButton(onClick = { confirmSettle = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Hesabı kapat (${Money.format(kotlin.math.abs(person.balance))} sil)", color = TrackerColors.Deficit)
                }
            }
        },
    ) {
        Text("Ne oldu?", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action.entries.forEach { a -> FilterChip(selected = action == a, onClick = { action = a }, label = { Text(a.label) }) }
        }
        InfoText(action.hint)
        AmountField(amountText, { amountText = it }, label = if (sharing) "Hesabın tamamı" else "Tutar")
        if (sharing) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AmountField(shareText, { shareText = it }, Modifier.weight(1f), label = "${person.name} payı")
                FilledTonalButton(onClick = { amount?.let { shareText = Money.format(it / 2).removeSuffix(" ₺") } }) { Text("Yarı yarıya") }
            }
            DropdownField("Kategori", category, categories, { category = it }, Modifier.fillMaxWidth())
            Text("Kim ödedi", style = MaterialTheme.typography.labelLarge)
            Segmented(listOf(true, false), iPaid, { if (it) "Ben" else person.name }, { iPaid = it })
            if (amount != null && share != null && share <= amount) {
                InfoText(
                    "Senin harcaman ${Money.format(amount - share)}. " + if (iPaid) {
                        "${person.name} sana ${Money.format(share)} borçlanır."
                    } else {
                        "Borcun ${Money.format(amount - share)} artar (${person.name}); nakit değişmez."
                    },
                )
            }
        }
        DateField("Tarih", date, { date = it }, Modifier.fillMaxWidth(), latest = if (sharing) today else null)
        if (!sharing && date > today) InfoText("İleri tarih: plan olarak eklenir; günü gelince Para ekranından onaylanır.")

        if (history.isNotEmpty()) {
            SectionCard(title = "Geçmiş", subtitle = "+ alacağını artırır, − azaltır") {
                history.forEach { line ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(Dates.ddmm(line.date), style = MonoNumber, modifier = Modifier.width(60.dp))
                        Column(Modifier.weight(1f)) {
                            OneLine(line.label, style = MaterialTheme.typography.bodyMedium)
                            if (line.status == "scheduled" || line.status == "due") StatusChip("planlı", TrackerColors.Snoozed)
                        }
                        Text(
                            (if (line.delta > 0) "+" else "−") + Money.format(kotlin.math.abs(line.delta)),
                            style = MonoNumber,
                            color = if (line.delta > 0) TrackerColors.Income else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }

    if (confirmSettle) {
        ConfirmDialog(
            title = "Hesap kapatılsın mı?",
            text = if (person.balance > 0) {
                "${person.name}: ${Money.format(person.balance)} alacağın silinir ve harcama olarak yazılır."
            } else {
                "${person.name}: ${Money.format(-person.balance)} borcun silinir ve gelir olarak yazılır."
            },
            confirm = "Kapat",
            onConfirm = onSettle,
            onDismiss = { confirmSettle = false },
        )
    }
}
