package com.tanisman.tracker.ui.money

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The ledger (M15).
 *
 * Income on the left, the date down the centre, outflow on the right. Only
 * today is bright; past and future are dimmed **equally**, because a ledger
 * that highlights the future turns into a wish list and one that highlights the
 * past turns into a receipt drawer.
 *
 * Three ways out of it and no more — Dağılım, Sabit kalemler, Kişiler — and a
 * row answers a tap with a sheet of what can be done to it, rather than seven
 * buttons unfolding into the list (D-091).
 */
@Composable
fun MoneyScreen(
    /** Open the entry sheet immediately — the bubble sent the user here to record something. */
    openEntryOnLaunch: Boolean = false,
    onEntryOpened: () -> Unit = {},
    onOpenDistribution: () -> Unit,
    onOpenInventory: () -> Unit,
    onOpenPeople: () -> Unit = {},
    onOpenForecast: () -> Unit = {},
    viewModel: MoneyViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val deficit by viewModel.deficit.collectAsStateWithLifecycle()
    val spendCheck by viewModel.spendCheck.collectAsStateWithLifecycle()
    val blockers by viewModel.blockers.collectAsStateWithLifecycle()

    var showEntry by remember { mutableStateOf(false) }
    // The row a sheet is open for, one kind of sheet at a time.
    var selected by remember { mutableStateOf<MoneyViewModel.LedgerRow?>(null) }
    var editing by remember { mutableStateOf<MoneyViewModel.LedgerRow?>(null) }
    var confirming by remember { mutableStateOf<MoneyViewModel.LedgerRow?>(null) }
    var refunding by remember { mutableStateOf<MoneyViewModel.LedgerRow?>(null) }
    var tagging by remember { mutableStateOf<MoneyViewModel.LedgerRow?>(null) }
    val refundable by viewModel.refundable.collectAsStateWithLifecycle()

    // Date-centred: the list opens on the centre day — today, or the day the
    // date picker went to — not on the oldest row of the ±45-day window. Keyed
    // on the centre alone, so a reload after a new row does not pull the list
    // away from where it was scrolled.
    val listState = rememberLazyListState()
    val hasDays = state.days.isNotEmpty()
    LaunchedEffect(state.centre, hasDays) {
        if (!hasDays) return@LaunchedEffect
        var index = 0
        for (group in state.days) {
            if (group.date >= state.centre) break
            index += 1 + group.rows.size // the divider, then the day's rows
        }
        listState.scrollToItem(index)
    }

    // Consumed once. Without clearing it, coming back to this tab would reopen
    // the sheet every time for the rest of the session.
    LaunchedEffect(openEntryOnLaunch) {
        if (openEntryOnLaunch) {
            showEntry = true
            onEntryOpened()
        }
    }
    var showDatePicker by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            FloatingActionButton(onClick = { showEntry = true }) {
                Icon(Icons.Default.Add, "Kayıt ekle")
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            state.moneyState?.let { ms ->
                MoneyHeader(
                    state = ms,
                    onDistribution = onOpenDistribution,
                    onInventory = onOpenInventory,
                    onPeople = onOpenPeople,
                )
            }

            if (state.openDebt > 0) {
                WarningBanner(
                    title = "İç borç ${Money.format(state.openDebt)}",
                    body = state.debtCeiling
                        ?.takeIf { it.suspended }
                        ?.let { "Rezerv katkıları askıda — tüm gelir borca gidiyor" }
                        ?: "Gelir geldiğinde önce bu kapanır",
                    tone = TrackerColors.Debt,
                    action = { TextButton(onClick = onOpenDistribution) { Text("Dağılım") } },
                )
            }

            // D-087 — the day the balance gets thin, while it can still be moved.
            state.lowBalance?.let { low ->
                WarningBanner(
                    title = "${Dates.ddmm(low.date)} tarihinde bakiye eşiğin altına iniyor",
                    body = "En düşük ${Money.format(low.lowest)} · ${Dates.ddmm(low.lowestDate)}",
                    tone = TrackerColors.Deficit,
                    action = { TextButton(onClick = onOpenForecast) { Text("Akış") } },
                )
            }

            LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
                if (state.days.isEmpty() && !state.loading) {
                    item { EmptyNote("Bu aralıkta kayıt yok. + ile ilk kaydını ekle.") }
                }
                state.days.forEach { group ->
                    item(key = "d-${group.date}") {
                        DateDivider(
                            date = group.date,
                            isToday = group.date == state.today,
                            onClick = { showDatePicker = true },
                        )
                    }
                    items(group.rows, key = { it.journal.id }) { row ->
                        LedgerRowView(
                            row = row,
                            isToday = group.date == state.today,
                            onOpen = { selected = row },
                            onConfirm = { viewModel.confirm(row.journal.id) },
                        )
                    }
                }
            }
        }
    }

    if (showEntry) {
        TransactionSheet(
            spendCheck = spendCheck,
            blockers = blockers,
            onAmountChanged = viewModel::checkAmount,
            onDismiss = { showEntry = false; viewModel.checkAmount(null, null) },
            expenseCategories = state.expenseCategories,
            incomeCategories = state.incomeCategories,
            onCreateCategory = viewModel::createCategory,
            cardEnabled = state.cardEnabled,
            tagChoices = state.tagChoices,
            onSubmit = { amount, category, income, date, note, scheduled, flexible, recurring, months, onCard, parts, tags ->
                // A card purchase never hits the spendability check: it does not
                // come out of cash, so "yetersiz bakiye" would be answering a
                // question nobody asked.
                //
                // Nor does a payment scheduled ahead. The deficit sheet's way
                // out is a raid, and a raid posts the journal — a debt due in
                // three months was written as paid today. Scheduled, it is a
                // commitment: saved as one, and if it cannot be met the
                // headroom says so in red, which the live line warned of.
                if (!income && !onCard && !scheduled && spendCheck?.accepted == false) {
                    viewModel.exploreDeficit(amount, category, date, note, parts, tags)
                } else {
                    viewModel.postTransaction(
                        amount, category, income, date, note, scheduled, flexible, recurring,
                        months, onCard, parts, tags,
                    )
                    showEntry = false
                }
            },
        )
    }

    deficit?.let { options ->
        DeficitSheet(
            options = options,
            onDismiss = viewModel::dismissDeficit,
            onRaid = { reason ->
                viewModel.performRaid(reason)
                showEntry = false
            },
        )
    }

    selected?.let { row ->
        RowSheet(
            row = row,
            onDismiss = { selected = null },
            onConfirm = { viewModel.confirm(row.journal.id); selected = null },
            onConfirmAtAmount = { confirming = row; selected = null },
            onEdit = { editing = row; selected = null },
            onSnooze = { viewModel.snooze(row.journal.id); selected = null },
            onSkip = { viewModel.skip(row.journal.id); selected = null },
            onStopRule = { viewModel.cancelSubscription(row.journal.id); selected = null },
            onTag = { tagging = row; selected = null },
            onRefund = { refunding = row; viewModel.loadRefundable(row.journal.id); selected = null },
            onReverse = { viewModel.reverse(row.journal.id); selected = null },
        )
    }

    editing?.let { row ->
        EditScheduledSheet(
            row = row,
            onDismiss = { editing = null },
            onSave = { amount, date, note ->
                viewModel.editScheduled(row.journal.id, amount, date, note)
                editing = null
            },
            onDelete = {
                viewModel.deleteScheduled(row.journal.id)
                editing = null
            },
        )
    }

    confirming?.let { row ->
        ConfirmAtAmountSheet(
            row = row,
            onDismiss = { confirming = null },
            onConfirm = { actual, restOn ->
                viewModel.confirmWithAmount(row.journal.id, actual, restOn)
                confirming = null
            },
        )
    }

    tagging?.let { row ->
        TagSheet(
            row = row,
            choices = state.tagChoices,
            onDismiss = { tagging = null },
            onSave = { tags ->
                viewModel.setTags(row.journal.id, tags)
                tagging = null
            },
        )
    }

    refunding?.let { row ->
        RefundSheet(
            row = row,
            refundable = refundable,
            onDismiss = { refunding = null },
            onRefund = { amount, on ->
                viewModel.refund(row.journal.id, amount, on)
                refunding = null
            },
        )
    }

    if (showDatePicker) {
        DatePickerPopup(
            date = state.centre,
            onPick = { viewModel.goTo(it) },
            onDismiss = { showDatePicker = false },
        )
    }
}

/** M15.5 — headroom, the daily cap, the cash / commitment / reserve trio, and the three ways on. */
@Composable
private fun MoneyHeader(
    state: com.tanisman.tracker.core.MoneyState,
    onDistribution: () -> Unit,
    onInventory: () -> Unit,
    onPeople: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                "Harcanabilir",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                Money.format(state.headroom),
                style = MaterialTheme.typography.displaySmall.copy(
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (state.headroom < 0) TrackerColors.Deficit else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "Bugün en fazla ${Money.format(state.dailyCap)} · ${state.horizonDays} gün" +
                    if (state.horizonOpenEnded) " (ay sonuna kadar)" else " (gelire kadar)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Figure("Nakit", Money.format(state.cash), modifier = Modifier.weight(1f))
                Figure(
                    "Ödenmezler",
                    Money.format(state.commitments),
                    tone = TrackerColors.Snoozed,
                    modifier = Modifier.weight(1f),
                )
                Figure(
                    "Rezerv",
                    Money.format(state.reservesHeld),
                    tone = TrackerColors.Reserve,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NavTile(Icons.Outlined.PieChart, "Dağılım", onDistribution, Modifier.weight(1f))
                NavTile(Icons.Outlined.EventRepeat, "Sabit kalemler", onInventory, Modifier.weight(1f))
                NavTile(Icons.Outlined.Group, "Kişiler", onPeople, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun DateDivider(date: LocalDate, isToday: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        Text(
            text = Dates.ddmm(date) + if (isToday) " · bugün" else "",
            style = MonoNumber.copy(fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal),
            // Past and future are dimmed the same amount; only today is bright.
            color = if (isToday) MaterialTheme.colorScheme.onSurface else TrackerColors.Dimmed,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
    }
}

/**
 * One journal on the timeline. A tap opens what can be done to it; the tick
 * beside a plan pays it without opening anything, because "paid" is the
 * answer most plans get.
 */
@Composable
private fun LedgerRowView(
    row: MoneyViewModel.LedgerRow,
    isToday: Boolean,
    onOpen: () -> Unit,
    onConfirm: () -> Unit,
) {
    val dim = if (isToday) 1f else 0.6f
    val pending = row.journal.status in setOf("scheduled", "due")
    val amountColor = when {
        row.overdue -> TrackerColors.Deficit
        row.isIncome -> TrackerColors.Income
        else -> MaterialTheme.colorScheme.onSurface
    }

    Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 2.dp)) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Income column.
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (row.isIncome) {
                    Text(Money.format(row.net, withSign = true), style = MonoNumber, color = amountColor.copy(alpha = dim))
                }
            }

            // Centre: the marker column.
            Box(Modifier.width(56.dp), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // A snoozed item carries a red dot (M15.4).
                    if (row.journal.snoozeCount > 0) {
                        Dot(TrackerColors.Deficit, 6)
                        Spacer(Modifier.width(3.dp))
                    }
                    if (pending) {
                        IconButton(onClick = onConfirm, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Check, "Ödendi", tint = TrackerColors.Done, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Outflow column.
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (!row.isIncome) {
                    Text(Money.format(row.net), style = MonoNumber, color = amountColor.copy(alpha = dim))
                }
            }
        }

        Text(
            // A note that already starts with the category — "Ali · borç
            // verildi" on a row filed under Ali — is not repeated after it.
            text = (
                row.journal.note?.takeIf { it.startsWith(row.category) }
                    ?: (row.category + (row.journal.note?.let { " · $it" } ?: ""))
                ) + row.tags.joinToString("") { " #$it" } +
                // D-090 — the bank has seen this one.
                if (row.reconciled) " ✓" else "",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = dim),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 6.dp),
        )
    }
}
