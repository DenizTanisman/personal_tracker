package com.tanisman.tracker.ui.money

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.nav.Routes
import com.tanisman.tracker.ui.theme.TrackerColors
import kotlinx.coroutines.launch

/**
 * Para rehberi (D-091): every money feature, what it is for, and where it is.
 *
 * The money screens do a great deal, and most of it is used once a month or
 * less — a refund, a statement, a friend's loan. What is used rarely is
 * forgotten, and a feature nobody remembers exists does not exist. So the
 * app explains itself here, a page per subject, each ending with the button
 * that opens the screen it describes. Swiped through, it is a tutorial; the
 * tabs make it a reference.
 */
@Composable
fun MoneyGuideScreen(onBack: () -> Unit, onOpen: (String) -> Unit) {
    val pager = rememberPagerState { GUIDE.size }
    val scope = rememberCoroutineScope()

    SubScreen("Para rehberi", onBack) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ScrollableTabRow(
                selectedTabIndex = pager.currentPage,
                edgePadding = 12.dp,
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                GUIDE.forEachIndexed { index, page ->
                    Tab(
                        selected = pager.currentPage == index,
                        onClick = { scope.launch { pager.animateScrollToPage(index) } },
                        text = { Text(page.short) },
                    )
                }
            }
            HorizontalPager(state = pager, modifier = Modifier.weight(1f)) { index ->
                GuidePageView(GUIDE[index], onOpen)
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } },
                    enabled = pager.currentPage > 0,
                ) { Text("Önceki") }
                Spacer(Modifier.weight(1f))
                Text(
                    "${pager.currentPage + 1} / ${GUIDE.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                if (pager.currentPage < GUIDE.lastIndex) {
                    Button(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }) { Text("Sonraki") }
                } else {
                    Button(onClick = onBack) { Text("Bitir") }
                }
            }
        }
    }
}

@Composable
private fun GuidePageView(page: GuidePage, onOpen: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) { Icon(page.icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp)) }
            Spacer(Modifier.width(14.dp))
            Column {
                Text(page.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(page.where, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        Text(page.intro, style = MaterialTheme.typography.bodyLarge)

        SectionCard(title = "Nasıl") {
            page.steps.forEachIndexed { i, step ->
                Row(verticalAlignment = Alignment.Top) {
                    Box(
                        Modifier.size(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("${i + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimary)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(step, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
        }

        page.tip?.let { tip ->
            Surface(color = TrackerColors.Snoozed.copy(alpha = 0.12f), shape = MaterialTheme.shapes.large) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Outlined.Lightbulb, null, tint = TrackerColors.Snoozed)
                    Spacer(Modifier.width(10.dp))
                    Text(tip, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        page.route?.let { route ->
            OutlinedButton(onClick = { onOpen(route) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(page.openLabel)
            }
        }
    }
}

private data class GuidePage(
    val short: String,
    val title: String,
    val where: String,
    val icon: ImageVector,
    val intro: String,
    val steps: List<String>,
    val tip: String? = null,
    val route: String? = null,
    val openLabel: String = "Bu ekranı aç",
)

private val GUIDE = listOf(
    GuidePage(
        short = "Para ekranı",
        title = "Para ekranı",
        where = "Alttaki Para sekmesi",
        icon = Icons.Outlined.AccountBalanceWallet,
        intro = "En üstteki büyük sayı Harcanabilir: bir sonraki gelire kadar gönül rahatlığıyla harcayabileceğin para. " +
            "Nakit eksi ödenmezler eksi rezervler.",
        steps = listOf(
            "\"Bugün en fazla\" satırı, harcanabilirin gelire kalan günlere bölünmüşü.",
            "Nakit: elindeki para. Ödenmezler: gelire kadar ödenecekler. Rezerv: ayrı tuttukların.",
            "Altında üç düğme: Dağılım (para nerede, ileride ne olacak, projeler), Sabit kalemler (kira, abonelik, maaş) ve Kişiler (borç, alacak).",
            "Liste tarih sırasıyla: gelir solda, gider sağda. Bugün parlak, geçmiş ve gelecek soluk.",
            "Tarih çizgisine dokunursan istediğin güne gidersin.",
        ),
        tip = "Kırmızı bir şerit çıkarsa bakiye yakında belirlediğin eşiğin altına iniyor demektir. Akış düğmesi nedenini gösterir.",
        route = Routes.MONEY,
        openLabel = "Para ekranını aç",
    ),
    GuidePage(
        short = "Kayıt ekle",
        title = "Kayıt eklemek",
        where = "Para ekranında sağ alttaki +",
        icon = Icons.Outlined.AddCircleOutline,
        intro = "Çoğu kayıt üç dokunuş: tutar, kategori, Kaydet. Tutarı yazarken uygulama bunun harcanabilir olup olmadığını hemen söyler.",
        steps = listOf(
            "Üstten Gider ya da Gelir seç, tutarı yaz.",
            "Kategoriye dokun: en çok kullandıkların önde, \"Tümü\" hepsini açar; yoksa \"Yeni\".",
            "Ne zaman: Bugün, Dün, Başka gün… (unutulan harcama kendi gününe yazılır) ya da İleri tarih (planlı ödeme).",
            "İleri tarihte Yarın, +1 hafta, +1 ay, +3 ay ya da Gün seç. \"Esnek\" dersen para yetmediğinde kesilmesi önerilir.",
            "Daha fazla: Her ay tekrarla (kaç ay süreceğiyle), Böl (tek fişi birden çok kategoriye), Etiketler ve kartla ödeme.",
        ),
        tip = "Aylar sonra ödenecek bir borcu girersen Ödenmezler'e bir anda değil, her ay bir payı eklenir.",
        route = Routes.MONEY,
        openLabel = "Para ekranını aç ve + ile dene",
    ),
    GuidePage(
        short = "Bir kayda dokun",
        title = "Bir kayda dokununca",
        where = "Para ekranında herhangi bir satır",
        icon = Icons.Outlined.TouchApp,
        intro = "Satıra dokununca o kaydın ayrıntısı ve onunla yapılabilecek her şey açılır. Planlı bir satırın yanındaki ✓, açmadan \"Ödendi\" der.",
        steps = listOf(
            "Ödendi: planlı ödeme yapıldı. Tekrarlayan kalemse sonraki ayınki kendiliğinden planlanır.",
            "Farklı tutarla öde: fatura 12.000 değil 10.000 geldiyse. Kalanı başka bir güne planla ya da kapat.",
            "Düzenle: planlı kaydın tutarı, tarihi, açıklaması; ya da sil.",
            "Ertele: bir gün ileri, en fazla 3 kez. Atla: bu sefer olmayacak.",
            "İşlenmiş kayıtta İade: bir kısmı geri geldi. Ters kayıt: tamamen geri al (kayıt silinmez, karşılığı yazılır).",
            "Etiketle: kaydı bir projeye ya da yolculuğa bağla.",
        ),
        tip = "İşlenmiş bir kayıt hiçbir zaman silinmez; düzeltme her zaman karşı kayıtla yapılır. Bu yüzden geçmiş hep tutarlı kalır.",
        route = Routes.MONEY,
    ),
    GuidePage(
        short = "Para yetmezse",
        title = "Harcanabilirden fazlası",
        where = "Kaydet'e basınca açılır",
        icon = Icons.Outlined.WarningAmber,
        intro = "Tutar harcanabilirden büyükse Kaydet düğmesi kırmızı olur ve basınca seçenekler açılır. Hiçbiri sen onaylamadan olmaz.",
        steps = listOf(
            "Neyi kesebilirsin: gelire kadar olan esnek ödemeler, hangisini kesersen yeteceğiyle.",
            "Rezervden al: önce Yatırım, en son Garanti; Garanti için bir sebep yazman istenir.",
            "Alınan para iç borç olur ve bir sonraki gelirden önce geri ödenir.",
            "Rezervler de yetmezse kayıt \"karşılıksız\" olarak işlenir ve kırmızı işaretlenir.",
        ),
    ),
    GuidePage(
        short = "Ödenmezler",
        title = "Ödenmezler ve ileri tarihli borç",
        where = "Dağılım → Şimdi → Ödenmezler",
        icon = Icons.Outlined.Schedule,
        intro = "Ödenmezler, bir sonraki gelire kadar ödenecek her şeyin toplamı. Harcanabilir bunlar çıktıktan sonra kalandır.",
        steps = listOf(
            "Gelire kadar olan ödemeler tam tutarıyla sayılır.",
            "Bir aydan uzak tek seferlik bir ödeme ay ay ayrılır: 3 ay sonraki 9.000 ₺ bugün 3.000, bir ay sonra 6.000, iki ay sonra 9.000.",
            "Dökümde \"1/3 ayrıldı\" yazan satırlar bu paylardır.",
            "Kira ve abonelik gibi her ay tekrarlayanlar kendi ayının gelirinden ödenir, önceden ayrılmaz.",
        ),
        route = Routes.ALLOCATION,
        openLabel = "Dağılım'ı aç",
    ),
    GuidePage(
        short = "Dağılım",
        title = "Dağılım · Şimdi",
        where = "Para → Dağılım → Şimdi",
        icon = Icons.Outlined.PieChart,
        intro = "Paranın şu an nerede durduğu: harcanabilir, ödenmezler ve her rezerv. Toplamları nakde eşittir.",
        steps = listOf(
            "Bir rezerve dokun: para ekle ya da çıkar. Nakit değişmez, yalnızca neye ayrıldığı değişir.",
            "Yeni ekle: Bölüm (ayrı tutulan para), Birikim hedefi (vadeli ödemeye aylık taksit), Fatura zarfı (tutarı belirsiz faturalar).",
            "Gelen paranın dağılımı: bir gelir onaylanınca yüzdeler kendiliğinden rezervlere gider; gerisi serbest kalır.",
            "Birikim hedefinde her ay \"Taksit yatır\", ödeme günü \"Ödendi\".",
        ),
        route = Routes.ALLOCATION,
        openLabel = "Dağılım'ı aç",
    ),
    GuidePage(
        short = "Akış",
        title = "Dağılım · Akış",
        where = "Para → Dağılım → Akış",
        icon = Icons.AutoMirrored.Outlined.ShowChart,
        intro = "Önümüzdeki 30 ya da 60 günün her gününün bakiyesi. \"Kira maaştan önce çıkınca ne kalıyor?\" sorusunun cevabı.",
        steps = listOf(
            "Grafik gün sonu bakiyesini gösterir; en düşük nokta tarihiyle yazılır.",
            "Günlük harcama varsayımını seç: son 30 günün ortalaması, günlük limit ya da hiç.",
            "Uyarı eşiğini yaz: bakiye bunun altına inecekse Para ekranında kırmızı şerit çıkar.",
            "Altta her planlı ödeme ve gelir, o günün bakiyesiyle.",
        ),
        tip = "Eşiğin altına iniyorsa bir ödemeyi Düzenle ile maaştan sonraya almak çoğu zaman yeter.",
        route = Routes.FORECAST,
        openLabel = "Akış'ı aç",
    ),
    GuidePage(
        short = "Projeler",
        title = "Etiketler ve projeler",
        where = "Para → Dağılım → Projeler",
        icon = Icons.Outlined.Sell,
        intro = "Tatil, taşınma, doğum günü: kategorileri farklı ama aynı işin harcamaları. Proje, bütçesi olan bir etikettir.",
        steps = listOf(
            "Projeler sekmesinde \"Yeni proje\": ad, bütçe, istersen bitiş tarihi.",
            "Harcarken Daha fazla → Etiketler'e projenin etiketini yaz ya da çipine dokun. Eski bir kayıtta: satıra dokun → Etiketle.",
            "Proje kartında harcanan, bütçe ve kalan; dokununca kategoriye göre döküm.",
            "Etiketli bir harcamanın iadesi de etiketi taşır ve projeden düşer.",
            "İş bitince \"Projeyi kapat\": rapor saklanır.",
        ),
        route = Routes.PROJECTS,
        openLabel = "Projeler'i aç",
    ),
    GuidePage(
        short = "Sabit kalemler",
        title = "Sabit kalemler",
        where = "Para → Sabit kalemler",
        icon = Icons.Outlined.EventRepeat,
        intro = "Maaş, kira, abonelikler, burs: her ay (ya da hafta, yıl) tekrar edenler. Her biri ödenmezlere kendiliğinden planlanır.",
        steps = listOf(
            "Kalem ekle: gider/gelir, ad, tutar (₺, $ ya da €), tekrar ve ayın kaçı, başlangıç ve bitiş.",
            "Bir kaleme dokun: düzenle ya da durdur. Durdurmak geçmişi silmez.",
            "Gözden geçir: her kalem için tut ya da kes.",
            "Liste yapıştır / Dosyadan al: çok kalemi tek seferde gir.",
            "Bu ay: kategori başına beklenti ve harcanan. Bir kategoriye dokunup aylık ya da günlük bütçe koy.",
        ),
        route = Routes.INVENTORY,
        openLabel = "Sabit kalemleri aç",
    ),
    GuidePage(
        short = "Kişiler",
        title = "Kişilerle borç ve alacak",
        where = "Para → Kişiler",
        icon = Icons.Outlined.Group,
        intro = "Arkadaşa verilen borç harcama değildir, senin paran. Kişiler bunu ayrı tutar: kim sana ne borçlu, sen kime.",
        steps = listOf(
            "Kişi ekle, sonra kişiye dokun.",
            "Borç verdim / Borç aldım / Geri ödedi / Geri ödedim. İleri bir tarih seçersen plan olur ve günü gelince onaylarsın.",
            "Hesap paylaş: 600 ₺'lik hesabın 300'ü onunsa yalnız senin payın harcama sayılır, gerisi alacağın olur.",
            "Hesabı kapat: kalan borç silinir (alacaksa harcama, borçsa gelir olarak).",
        ),
        tip = "Arkadaşın söz verdiği geri ödeme \"gelire kadar\" süresini kısaltmaz ve rezervlere bölünmez.",
        route = Routes.PEOPLE,
        openLabel = "Kişiler'i aç",
    ),
    GuidePage(
        short = "Banka ekstresi",
        title = "Banka ekstresi",
        where = "Ayarlar → Para → Banka ekstresi",
        icon = Icons.Outlined.ReceiptLong,
        intro = "Ayda bir, bankanın CSV ekstresini aç: uygulama kayıtlarını bankayla karşılaştırır. Sen onaylamadan hiçbir şey yazılmaz.",
        steps = listOf(
            "Dosya seç ya da ekstrenin metnini yapıştır.",
            "Planlı ödeme ödenmiş: banka ödemiş, uygulamada hâlâ planlı olanlar; bankanın tarihiyle Ödendi olur.",
            "Uygulamada yok: bankada olup girilmemiş harcamalar; kategori tahmin edilir, değiştirebilirsin.",
            "Ekstrede yok: uygulamada olup bankada olmayanlar, genelde elden ödenenler.",
            "Mutabakatı tamamla: bankanın gördüğü satırlarda ✓ çıkar.",
        ),
        tip = "Bakiye farkı genelde cüzdandaki nakittir; farkı düzeltme kaydıyla kapatmak isteğe bağlıdır.",
        route = Routes.STATEMENT,
        openLabel = "Banka ekstresini aç",
    ),
    GuidePage(
        short = "Kart ve ayarlar",
        title = "Kredi kartı ve ayarlar",
        where = "Ayarlar → Para",
        icon = Icons.Outlined.CreditCard,
        intro = "Kart açıkken kartla yapılan harcama gider sayılır ama nakitten düşmez; toplamı kart ödeme gününde tek bir ödenmez olur.",
        steps = listOf(
            "Ayarlar → Para → Kredi kartı: aç, ödeme gününü seç.",
            "Kayıt eklerken Daha fazla → Nasıl ödendi → Kredi kartı.",
            "Günlük eşik (hayatta kalma tabanı): rezervden alırken günlük limit bunun altına düşecekse uyarılırsın.",
            "Defteri sıfırla: bankadaki gerçek bakiyeyle baştan başla; geçmiş günlükte kalır.",
        ),
        route = Routes.SETTINGS,
        openLabel = "Ayarlar'ı aç",
    ),
)
