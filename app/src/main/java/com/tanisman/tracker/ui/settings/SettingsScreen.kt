package com.tanisman.tracker.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.core.content.ContextCompat
import com.tanisman.tracker.ui.common.Money
import java.time.LocalDate
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.repo.*
import com.tanisman.tracker.overlay.BubbleService
import com.tanisman.tracker.ui.common.Pill
import com.tanisman.tracker.ui.common.WarningBanner
import com.tanisman.tracker.ui.theme.TrackerColors

/**
 * Settings, as a short list of things rather than a long scroll of everything.
 *
 * Ten headings in one column meant scrolling past nine of them to reach the one
 * you wanted, and no two of them laid their buttons out the same way. Each
 * heading is now a card that opens, ordered by how often it is actually needed,
 * with one layout inside: description, controls, save.
 *
 * Related settings that lived apart were also brought together — the log folder
 * and the archives are both "a copy of your data somewhere else", and the
 * contracts and the planning limits are both "how the week is built". What is
 * gone entirely is the reserve percentages: they belong next to the balances
 * they divide, on the money screen, not in a settings field a screen away from
 * anything it affects.
 */
@Composable
fun SettingsScreen(
    onOpenImport: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenAllocation: () -> Unit,
    /** Banka ekstresi (D-090), moved here from the Para screen (D-091). */
    onOpenStatement: () -> Unit = {},
    /** Para rehberi: every money feature, and where it is. */
    onOpenGuide: () -> Unit = {},
    /**
     * A card to arrive with already open, by title.
     *
     * A notification about the prayer timetable that dropped the user on a
     * column of closed cards would have got them to the right screen and left
     * them to find the thing it was about.
     */
    openGroup: String? = null,
    onGroupConsumed: () -> Unit = {},
    onOpenWidgets: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val demoResult by viewModel.demoResult.collectAsStateWithLifecycle()
    val demoMessage by viewModel.demoMessage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    val restorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.restore(it) }
    }
    val vaultPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> uri?.let { viewModel.rememberVault(it) } }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    val calendarPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> if (granted) viewModel.refreshDiagnostics() }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))

            if (state.errors.isNotEmpty()) {
                WarningBanner(
                    title = "Ayarlar kaydedilmedi",
                    body = state.errors.joinToString("\n"),
                    tone = TrackerColors.Deficit,
                )
            }

            SettingsGroup(
                title = "Program",
                summary = "Çeyrek ve hafta dosyaları, planlayıcının sınırları",
            ) {
                Text(
                    "Çeyrek ve hafta programını buradan yükle. Değerlendirme, " +
                        "haftalık raporun aynısı.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PlanClearField(
                    preview = state.clearPreview,
                    onPreview = { viewModel.previewPlanClear(it) },
                    onConfirm = { viewModel.clearPlanThrough(it) },
                    onDismiss = { viewModel.dismissPlanClear() },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ButtonRow {
                    OutlinedButton(onClick = onOpenImport) { Text("YAML yükle") }
                    OutlinedButton(onClick = onOpenReview) { Text("Değerlendirme") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                PlanningFields(state.config) { viewModel.save(it) }
            }

            SettingsGroup(
                title = "Namaz",
                // The closed card carries the one fact the notification exists
                // for: how much of the pasted list is still ahead.
                summary = when {
                    state.prayerTable.days == 0 -> "Konum ve hesaplama yöntemi"
                    state.prayerCoverage?.daysLeft?.let { it <= 0 } == true ->
                        "${state.prayerTable.days} günlük liste · süresi doldu"
                    state.prayerCoverage != null ->
                        "${state.prayerTable.days} günlük liste · ${state.prayerCoverage!!.daysLeft} gün kaldı"
                    else -> "${state.prayerTable.days} günlük vakit listesi yüklü"
                },
                forceOpen = openGroup == "Namaz",
                onOpened = onGroupConsumed,
            ) {
                PrayerFields(state.config) { viewModel.save(it) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                PrayerTableFields(
                    table = state.prayerTable,
                    coverage = state.prayerCoverage,
                    leadDays = state.config.prayer.tableLeadDays,
                    onImport = { viewModel.importPrayerTable(it) },
                    onTestNotification = { viewModel.testPrayerTableNotification() },
                )
                demoMessage?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            SettingsGroup(
                title = "Para",
                summary = "Rehber, banka ekstresi, eşikler ve kart",
            ) {
                // The two a person looks for here first: how the money screens
                // work, and the monthly chore of checking them against the bank.
                com.tanisman.tracker.ui.common.ActionItem(
                    icon = Icons.AutoMirrored.Outlined.MenuBook,
                    title = "Para rehberi",
                    subtitle = "Her özellik, nerede olduğu ve nasıl kullanıldığı",
                    onClick = onOpenGuide,
                )
                com.tanisman.tracker.ui.common.ActionItem(
                    icon = Icons.Outlined.ReceiptLong,
                    title = "Banka ekstresi",
                    subtitle = "CSV ekstreyi kayıtlarla eşleştir, eksikleri ekle",
                    onClick = onOpenStatement,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                MoneyFields(state.config, onOpenAllocation) { viewModel.save(it) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                CardFields(state.config) { viewModel.save(it) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LedgerResetField(
                    preview = state.resetPreview,
                    onPreview = { viewModel.previewLedgerReset() },
                    onConfirm = { viewModel.resetLedger(it) },
                    onDismiss = { viewModel.dismissLedgerReset() },
                )
            }

            SettingsGroup(
                title = "Bildirimler ve balon",
                summary = "İzinler olmadan hatırlatma gelmez",
            ) {
                Text(
                    "Bildirim ve tam alarm olmadan blok hatırlatmaları gelmez; " +
                        "üst pencere izni balonu açar.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ButtonRow {
                    OutlinedButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                    ) { Text("Bildirim izni") }
                    OutlinedButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                context.startActivity(
                                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM),
                                )
                            }
                        },
                    ) { Text("Tam alarm") }
                    OutlinedButton(
                        onClick = {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}"),
                                ),
                            )
                        },
                    ) { Text("Üst pencere") }
                }
                ButtonRow {
                    Button(onClick = { BubbleService.start(context) }) { Text("Balonu aç") }
                    OutlinedButton(onClick = { BubbleService.stop(context) }) { Text("Balonu kapat") }
                }
            }

            SettingsGroup(
                title = "Widget",
                summary = "Ana ekran bölümleri, hava durumu ve uygulama sırası",
            ) {
                WidgetFields(
                    config = state.config,
                    onOpenEditor = onOpenWidgets,
                    onSave = { viewModel.save(it) },
                )
            }

            SettingsGroup(
                title = "Takvim",
                summary = when {
                    state.config.calendar.readBusyEnabled && state.config.calendar.writeEnabled ->
                        "Okuma ve yazma açık"
                    state.config.calendar.readBusyEnabled -> "Okuma açık"
                    state.config.calendar.writeEnabled -> "Yazma açık"
                    else -> "Kapalı"
                },
            ) {
                CalendarFields(
                    config = state.config,
                    onRequestRead = { calendarPermission.launch(Manifest.permission.READ_CALENDAR) },
                ) { viewModel.save(it) }
            }

            SettingsGroup(
                title = "Yedekleme",
                summary = if (state.vault.configured) {
                    "Klasör seçili · ${state.vault.fileCount} dosya"
                } else {
                    "Klasör seçilmedi"
                },
            ) {
                Text(
                    if (state.vault.configured) {
                        "Klasör seçili · ${state.vault.fileCount} dosya · " +
                            "${state.vault.bytes / 1024} KB"
                    } else {
                        "Uygulama silinince veriler de silinir. Günlüğün bir kopyası " +
                            "için bir klasör seç; kopyayı Dosyalar'dan görebilir, " +
                            "buradan geri alabilirsin."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ButtonRow {
                    OutlinedButton(onClick = { vaultPicker.launch(null) }) {
                        Text(if (state.vault.configured) "Klasörü değiştir" else "Klasör seç")
                    }
                    OutlinedButton(
                        onClick = viewModel::mirrorVault,
                        enabled = state.vault.configured,
                    ) { Text("Şimdi yaz") }
                    OutlinedButton(
                        onClick = viewModel::restoreFromVault,
                        enabled = state.vault.configured,
                    ) { Text("Klasörden geri al") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    "Cihaz içi arşivler",
                    style = MaterialTheme.typography.labelLarge,
                )
                ButtonRow {
                    OutlinedButton(onClick = viewModel::backupNow) { Text("Şimdi yedekle") }
                    OutlinedButton(onClick = { restorePicker.launch(arrayOf("*/*")) }) {
                        Text("Dosyadan geri yükle")
                    }
                }
                state.archives.take(6).forEach { archive ->
                    Text(
                        "${archive.createdAt} · ${archive.sizeBytes / 1024} KB",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            SettingsGroup(
                title = "Tanılama",
                summary = "${state.diagnostics.eventCount} olay · " +
                    if (state.diagnostics.encrypted) "şifreli" else "ŞİFRESİZ",
            ) {
                Text(
                    "Bir şey ters giderse buradan bakılır. Projeksiyon her zaman " +
                        "günlükten yeniden kurulabilir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DiagnosticsCard(state.diagnostics)
                ButtonRow {
                    OutlinedButton(onClick = viewModel::refreshDiagnostics) { Text("Yenile") }
                    OutlinedButton(onClick = viewModel::rebuild) { Text("Yeniden kur") }
                    OutlinedButton(onClick = viewModel::reenrich) { Text("Sayfaları oku") }
                }
                Text(
                    "Yeniden okuma, özetleri güncel çıkarıcıyla baştan yazar. " +
                        "Triyajda verdiğin konu, tarih ve öncelik kararlarına dokunmaz.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            /*
             * Sample rows, so every feature can be tried without waiting a
             * month for a real subscription to come round.
             *
             * They go in through the ordinary repository calls and the ordinary
             * event log — demo data that took a shortcut would exercise a path
             * the app never takes and prove nothing about the ones it does.
             */
            SettingsGroup(
                title = "Deneme verisi",
                summary = "Denemek için örnek kayıtlar",
            ) {
                Text(
                    "Üç abonelik (biri bugün yenileniyor), yaklaşan gelir, burs, " +
                        "fatura ve iki kalem ekler. Hepsi " +
                        "\"${DemoData.TAG}\" ile işaretlenir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ButtonRow {
                    OutlinedButton(onClick = { viewModel.seedDemo() }) { Text("Örnekleri ekle") }
                    OutlinedButton(onClick = { viewModel.testSubscriptionNotification() }) {
                        Text("Bildirimi dene")
                    }
                    OutlinedButton(onClick = { viewModel.removeDemo() }) { Text("Kaldır") }
                }
                demoMessage?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                demoResult.forEach { row ->
                    Text("• ${row.label}", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "  ${row.detail}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(48.dp))
        }
    }
}

/**
 * One heading, one card, one layout inside.
 *
 * Closed by default and remembering whether it was opened, because the common
 * visit to this screen changes one thing and the other nine headings are in the
 * way. The summary is what makes that safe: a closed card still says what it
 * holds and, where it matters, what it is currently set to.
 */
@Composable
private fun SettingsGroup(
    title: String,
    summary: String,
    /** Open on arrival, for a notification that meant this card specifically. */
    forceOpen: Boolean = false,
    onOpened: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    LaunchedEffect(forceOpen) {
        if (forceOpen) {
            open = true
            // Consumed, so that coming back to settings later opens on a plain
            // list of cards rather than on whatever a notification once asked
            // for.
            onOpened()
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.animateContentSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { open = !open }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (open) "Kapat" else "Aç",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (open) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * Buttons, wrapping.
 *
 * Every button row on this screen used to lay itself out differently — some
 * weighted to equal widths, some not, some in a Row that clipped the last one
 * off the edge at a large font scale. One shape, one spacing, and it wraps.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ButtonRow(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun CalendarFields(
    config: AppConfig,
    onRequestRead: () -> Unit,
    onSave: (AppConfig) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = config.calendar.writeEnabled,
            onCheckedChange = {
                onSave(config.copy(calendar = config.calendar.copy(writeEnabled = it)))
            },
        )
        Text(
            "Blokları \"${config.calendar.targetName}\" takvimine yaz",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = config.calendar.readBusyEnabled,
            onCheckedChange = { on ->
                // Asking for the permission at the moment it is switched on,
                // rather than leaving a switch that is on and does nothing.
                if (on) onRequestRead()
                onSave(config.copy(calendar = config.calendar.copy(readBusyEnabled = on)))
            },
        )
        Text("Telefon takvimini oku", style = MaterialTheme.typography.bodyMedium)
    }
    Text(
        "Açıkken iki şey olur: planlayıcı meşgul saatlerin üstüne blok koymaz, " +
            "ve o günün etkinlikleri programın üstünde listelenir — saati varsa " +
            "saatiyle, yoksa \"saatsiz\" olarak. Etkinlikler yalnızca okunur ve " +
            "hiçbir yere kaydedilmez; yazma hâlâ tek yönlüdür.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PrayerFields(config: AppConfig, onSave: (AppConfig) -> Unit) {
    var lat by remember(config) { mutableStateOf(config.prayer.lat.toString()) }
    var lon by remember(config) { mutableStateOf(config.prayer.lon.toString()) }
    var method by remember(config) { mutableStateOf(config.prayer.method) }
    var asr by remember(config) { mutableStateOf(config.prayer.asr) }

    Text(
        "Vakitler konumdan cihazda hesaplanır — internet gerekmez, ve planlayıcı " +
            "bunları sert kısıt sayar.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = lat,
            onValueChange = { lat = it },
            label = { Text("Enlem") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = lon,
            onValueChange = { lon = it },
            label = { Text("Boylam") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
    }
    PillRow {
        listOf("diyanet", "mwl", "isna", "egyptian", "karachi").forEach { option ->
            Pill(option, selected = method == option) { method = option }
        }
    }
    PillRow {
        Pill("Standart ikindi", selected = asr == "standard") { asr = "standard" }
        Pill("Hanefi ikindi", selected = asr == "hanafi") { asr = "hanafi" }
    }
    Button(
        onClick = {
            onSave(
                config.copy(
                    prayer = config.prayer.copy(
                        lat = lat.toDoubleOrNull() ?: config.prayer.lat,
                        lon = lon.toDoubleOrNull() ?: config.prayer.lon,
                        method = method,
                        asr = asr,
                    ),
                ),
            )
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Kaydet") }
}

/**
 * The published timetable, pasted in.
 *
 * The computation is right to within a minute or two and wrong for someone who
 * prays to a printed table: a plan that says 13:01 while the mosque says 13:09
 * is the app arguing with the thing it is meant to be helping with. A day that
 * has been entered wins; a day that has not falls back to the computation, so
 * pasting a month is an improvement rather than a commitment.
 */
@Composable
private fun PrayerTableFields(
    table: PlanRepository.PrayerTable,
    coverage: PlanRepository.PrayerTableCoverage?,
    leadDays: Int,
    onImport: (String) -> Unit,
    onTestNotification: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }

    Text("Vakit listesi", style = MaterialTheme.typography.labelLarge)
    Text(
        if (table.days > 0) {
            "${table.days} gün kayıtlı · ${table.from} – ${table.to}. " +
                "Bu günlerde takvimdeki saatler kullanılır, diğerlerinde hesaplama."
        } else {
            "Takvimini buraya yapıştır. Her satırda bir tarih ve altı vakit: " +
                "imsak, güneş, öğle, ikindi, akşam, yatsı."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // What happens when it runs out, said before it runs out. The list is a
    // month at a time, so the day it ends is a month away and invisible until
    // it arrives (D-068).
    if (table.days > 0 && leadDays > 0) {
        Text(
            when {
                coverage == null -> "Bitmesine $leadDays gün kala hatırlatılır."
                coverage.daysLeft <= 0 ->
                    "Listenin süresi doldu — bugün hesaplanan vakitler kullanılıyor. " +
                        "Yeni ayın takvimini yapıştır."
                else ->
                    "${coverage.daysLeft} gün kaldı. Bitmesine $leadDays gün kala hatırlatılır."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (coverage != null && coverage.daysLeft <= leadDays) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text("12.09.2026 05:07 06:41 13:00 16:34 19:19 20:47") },
        minLines = 3,
        maxLines = 8,
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier.fillMaxWidth(),
    )
    ButtonRow {
        Button(
            onClick = {
                onImport(text)
                text = ""
            },
            enabled = text.isNotBlank(),
        ) { Text("Listeyi kaydet") }
        if (table.days > 0) {
            OutlinedButton(onClick = onTestNotification) { Text("Hatırlatmayı dene") }
        }
    }
}

/**
 * Abandoning the plan up to a date (D-069).
 *
 * A plan that was overtaken — a stretch given up on, a week that did not
 * happen — leaves rows that nothing removes, and a day holds fifteen of them.
 * The date is typed rather than picked from a calendar because it is nearly
 * always today or a day either side of it, and a date field is one gesture
 * against a picker's four.
 *
 * Nothing happens on the first tap. It asks first, with the count, because "72
 * blok" and "7 blok" are different decisions and a mistyped month is the
 * difference between them.
 */
@Composable
private fun PlanClearField(
    preview: PlanRepository.PlanClearPreview?,
    onPreview: (LocalDate) -> Unit,
    onConfirm: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    val parsed = runCatching { LocalDate.parse(text) }.getOrNull()

    Text("Programı temizle", style = MaterialTheme.typography.labelLarge)
    Text(
        "Bu tarihe kadarki (bu tarih dahil) bloklar silinir. Namaz blokları " +
            "kalır — onlar hesaplanır, planlanmaz. Sonraki haftalara dokunulmaz.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("YYYY-AA-GG") },
            isError = parsed == null,
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(
            onClick = { parsed?.let(onPreview) },
            enabled = parsed != null,
        ) { Text("Sil") }
    }

    if (preview != null && parsed != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("$parsed ve öncesi silinsin mi?") },
            text = {
                Text(
                    if (preview.blocks == 0) {
                        "Bu tarihe kadar silinecek blok yok."
                    } else {
                        "${preview.blocks} blok, ${preview.days} gün. " +
                            "${preview.prayers} namaz bloğu kalır. " +
                            "Geri alınamaz, ama haftayı tekrar yükleyebilirsin."
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { onConfirm(parsed) },
                    enabled = preview.blocks > 0,
                ) { Text("Sil", color = TrackerColors.Deficit) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Vazgeç") } },
        )
    }
}

@Composable
private fun PlanningFields(config: AppConfig, onSave: (AppConfig) -> Unit) {
    var quota by remember(config) { mutableStateOf(config.highPriorityQuota.toString()) }
    var decay by remember(config) { mutableStateOf(config.decayDays.toString()) }
    var sleepStart by remember(config) { mutableStateOf(config.routines.sleepStart) }
    var sleepEnd by remember(config) { mutableStateOf(config.routines.sleepEnd) }

    Text(
        "Yüksek öncelik kotası kutuyu, çürüme günü unutulanları, uyku saatleri " +
            "planlayıcıyı bağlar.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = quota,
            onValueChange = { quota = it },
            label = { Text("Öncelik kotası") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = decay,
            onValueChange = { decay = it },
            label = { Text("Çürüme (gün)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = sleepStart,
            onValueChange = { sleepStart = it },
            label = { Text("Uyku başlangıcı") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = sleepEnd,
            onValueChange = { sleepEnd = it },
            label = { Text("Uyku bitişi") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
    }
    Button(
        onClick = {
            onSave(
                config.copy(
                    highPriorityQuota = quota.toIntOrNull() ?: config.highPriorityQuota,
                    decayDays = decay.toIntOrNull() ?: config.decayDays,
                    routines = RoutineConfig(sleepStart, sleepEnd),
                ),
            )
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Kaydet") }
}

/**
 * Starting the ledger again from a known balance (D-074).
 *
 * There is a point where a ledger stops being worth correcting — it was filled
 * with trial entries while the app was being built, and the real balance is a
 * number the user can read off their bank app in a second. This is that, with
 * the count shown first, because it removes every entry there has ever been.
 */
@Composable
private fun LedgerResetField(
    preview: com.tanisman.tracker.data.repo.MoneyRepository.LedgerResetPreview?,
    onPreview: () -> Unit,
    onConfirm: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val opening = Money.parse(text)

    Text("Defteri sıfırla", style = MaterialTheme.typography.labelLarge)
    Text(
        "Bütün kayıtlar silinir ve yerine tek bir açılış bakiyesi yazılır. " +
            "Sabit kalemler kesilir — silinmez, listede kalır.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Açılış bakiyesi") },
            suffix = { Text("₺") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(onClick = onPreview, enabled = opening != null) { Text("Sıfırla") }
    }

    if (preview != null && opening != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Defter sıfırlansın mı?") },
            text = {
                Text(
                    "${preview.journals} kayıt silinecek, ${preview.rules} sabit kalem " +
                        "kesilecek. Bakiye ${Money.format(preview.cash)} yerine " +
                        "${Money.format(opening)} olacak. Geri alınamaz.",
                )
            },
            confirmButton = {
                TextButton(onClick = { onConfirm(opening) }) {
                    Text("Sıfırla", color = TrackerColors.Deficit)
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Vazgeç") } },
        )
    }
}

/**
 * The credit card (D-075).
 *
 * Off until it is turned on, because the payment choice on the entry sheet is
 * noise for someone who does not use one. The settlement day is what makes the
 * balance committed money rather than a figure floating beside the balance:
 * committed money is committed *by a date*.
 */
@Composable
private fun CardFields(config: AppConfig, onSave: (AppConfig) -> Unit) {
    var enabled by remember(config) { mutableStateOf(config.cardEnabled) }
    var day by remember(config) { mutableStateOf(config.cardPaymentDay.toString()) }
    val parsedDay = day.toIntOrNull()

    Text("Kredi kartı", style = MaterialTheme.typography.labelLarge)
    Text(
        "Kartla yapılan harcama gider olarak kaydedilir ve rapora girer, ama " +
            "ana paradan düşmez. Tutar kartta birikir ve ödeme gününde tek " +
            "seferde ödenmez olarak görünür.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = enabled, onCheckedChange = { enabled = it })
        Text("Kartla ödeme seçilebilsin", style = MaterialTheme.typography.bodyMedium)
    }
    OutlinedTextField(
        value = day,
        onValueChange = { day = it },
        label = { Text("Ödeme günü (0 = ay sonu)") },
        isError = parsedDay == null || parsedDay !in 0..31,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        onClick = {
            onSave(config.copy(cardEnabled = enabled, cardPaymentDay = parsedDay ?: 0))
        },
        enabled = parsedDay != null && parsedDay in 0..31,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Kartı kaydet") }
}

/**
 * The permissions the home screen layer needs, and the way in to the editor.
 *
 * Both grants are asked for here rather than at the moment a section is added,
 * because both are settings-page grants the user has to leave the app for —
 * springing that on someone mid-drag is how a layout gets abandoned half built.
 */
@Composable
private fun WidgetFields(
    config: AppConfig,
    onOpenEditor: () -> Unit,
    onSave: (AppConfig) -> Unit,
) {
    val context = LocalContext.current
    val locationGranted = ContextCompat.checkSelfPermission(
        context,
        android.Manifest.permission.ACCESS_COARSE_LOCATION,
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    val locationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    Text(
        "Ana ekrandaki widget bölümlerden oluşur: saat, hava, takvim, plan, " +
            "para. Sırasını ve boyutlarını düzenleyiciden değiştir.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(onClick = onOpenEditor, modifier = Modifier.fillMaxWidth()) {
        Text("Widget düzenini aç")
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text("Hava durumu", style = MaterialTheme.typography.labelLarge)
    Text(
        if (locationGranted) {
            "Konum izni verildi. Koordinat iki ondalığa yuvarlanarak gönderilir " +
                "(~1 km) ve saatte bir güncellenir; widget hiçbir zaman kendisi " +
                "ağa çıkmaz, önbelleği okur."
        } else {
            "Hava durumu için yaklaşık konum izni gerekiyor. İzin vermezsen " +
                "bilgi bölümü saat ve takvimle çalışır, hava yuvası boş kalır."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (!locationGranted) {
        OutlinedButton(
            onClick = {
                locationPermission.launch(android.Manifest.permission.ACCESS_COARSE_LOCATION)
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Konum izni ver") }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text("Uygulama sırası", style = MaterialTheme.typography.labelLarge)
    Text(
        "En çok açtığın beş uygulama. Sıralama açılış sayısına göre yapılır — " +
            "ekranda kalma süresine değil, çünkü o en uzun açık kalanı öne " +
            "çıkarır, en çok uzandığını değil. Bunun için kullanım erişimi " +
            "izni gerekiyor.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(
        onClick = {
            runCatching {
                context.startActivity(
                    android.content.Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Kullanım erişimi ayarları") }
    if (config.widgetHiddenApps.isNotEmpty()) {
        Text(
            "Gizlenen: ${config.widgetHiddenApps.joinToString(" · ") { it.substringAfterLast('.') }}" +
                " — ilk beşten düştüklerinde kendiliğinden geri gelirler.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MoneyFields(
    config: AppConfig,
    onOpenAllocation: () -> Unit,
    onSave: (AppConfig) -> Unit,
) {
    var floor by remember(config) { mutableStateOf(config.survivalFloorDaily.toString()) }
    var baseline by remember(config) { mutableStateOf(config.baselineIncome.toString()) }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = floor,
            onValueChange = { floor = it },
            label = { Text("Günlük eşik") },
            suffix = { Text("₺") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = baseline,
            onValueChange = { baseline = it },
            label = { Text("Aylık temel gelir") },
            suffix = { Text("₺") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
    }
    Button(
        onClick = {
            onSave(
                config.copy(
                    survivalFloorDaily = floor.toLongOrNull() ?: config.survivalFloorDaily,
                    baselineIncome = baseline.toLongOrNull() ?: config.baselineIncome,
                ),
            )
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Kaydet") }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text(
        "Gelirin hangi bölüme ne kadarının ayrılacağı, bölümlerin kendisiyle " +
            "birlikte duruyor — bir yüzdeyi böldüğü bakiyeyi görmeden değiştirmek " +
            "işe yaramıyordu.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(onClick = onOpenAllocation, modifier = Modifier.fillMaxWidth()) {
        Text("Dağılımı aç")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PillRow(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun DiagnosticsCard(diagnostics: SettingsViewModel.Diagnostics) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DiagLine("Veritabanı", if (diagnostics.encrypted) "SQLCipher, şifreli" else "ŞİFRESİZ")
            DiagLine("Olay sayısı", "${diagnostics.eventCount}")
            DiagLine("Günlük boyutu", "${diagnostics.logBytes / 1024} KB")
            DiagLine("Yinelenen", "${diagnostics.duplicatesDropped}")
            DiagLine("Bozuk satır", "${diagnostics.malformedSkipped}")
            // A row the log holds and the projection does not. Zero is the only
            // good answer, so anything else is said in the error colour.
            DiagLine(
                "İşlenemeyen olay",
                "${diagnostics.skippedEvents}",
                warn = diagnostics.skippedEvents > 0,
            )
            DiagLine("Durum özeti", diagnostics.stateHash?.take(16) ?: "—")
            diagnostics.prayerToday?.let { DiagLine("Bugünkü vakitler", it) }
            if (diagnostics.prayerFallback) {
                Text(
                    "Yüksek enlem: vakitler tahmini",
                    style = MaterialTheme.typography.labelSmall,
                    color = TrackerColors.Snoozed,
                )
            }
            diagnostics.modelStatus?.let { status ->
                DiagLine("Üretken model", status.generative ?: "kurulu değil (kural tabanlı motor)")
                DiagLine("Gömme modeli", status.embedding ?: "kurulu değil (hash-ngram-v1)")
                Text(
                    status.directory,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiagLine(label: String, value: String, warn: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}
