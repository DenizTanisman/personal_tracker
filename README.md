# Tracker

Çevrimdışı çalışan kişisel takip uygulaması: para defteri, notlar ve notlar
arası bağlar, günlük plan. Tek kullanıcı, tek telefon, ağa çıkmaz.

## Mimari

**Olay günlüğü tek gerçek kaynaktır.** Her yazma, cihaz başına bir JSONL
dosyasına ULID kimliğiyle eklenir (`files/log/events-*.jsonl`) ve asla
değiştirilmez. Room/SQLCipher veritabanı yalnızca bir **projeksiyon**: dosyayı
silip günlüğü yeniden katlamak aynı duruma varır, ve şema değiştiğinde yapılan
şey göç değil yeniden kurmadır.

Bunun iki sonucu var ve ikisi de koda yansımış:

- **Düzeltme silme değildir.** Yanlış bir kayıt ters bir kayıtla düzeltilir;
  geçmiş olduğu gibi kalır.
- **Her işleyici idempotent olmak zorundadır.** Günlüğü dolu bir veritabanının
  üstüne yeniden oynatmak, boş bir veritabanına oynatmakla aynı sonucu vermeli.
  Bunu `ProjectorContractTest` sabitler.

Para hesapları **Rust çekirdekte** (`core/`, UniFFI ile Kotlin'e açılır):
nakit, taahhütler, ufuk, harcanabilir, günlük tavan, zarflar, gün gün bakiye
tahmini. Çekirdeğe bir hesabın girme ölçütü dar — yanlış yuvarlamanın onarılamaz
bir kayıt bırakması ve iki cihazın aynı sonucu üretmek zorunda olması.

## Yapı

| Dizin | Ne |
|---|---|
| `app/` | Android uygulaması — Kotlin, Jetpack Compose, Hilt, WorkManager, Glance widget'ları |
| `app/src/main/java/.../data/log/` | Olay günlüğü, olay tipleri ve yükleri |
| `app/src/main/java/.../data/fold/` | Projektör: olayın tabloya ne anlama geldiği |
| `app/src/main/java/.../data/search/` | FTS5 indeksi, Türkçe katlama, sorgu dili |
| `app/src/main/java/.../ui/common/Kit.kt` | Ekranların paylaştığı tasarım bileşenleri |
| `core/` | Rust çekirdek: para denklemleri, haftalık çizelgeleyici, günlük katlama |

## Çalıştırmak

```bash
./gradlew :app:assembleDebug          # kur
./gradlew :app:testDebugUnitTest      # JVM testleri
cd core && cargo test                 # çekirdek testleri
```

`local.properties`, imza anahtarı ve haftalık plan dosyaları depoda yoktur.
Hazır plan listesi `app/src/main/assets/plans/` klasörüne konan YAML
dosyalarından okunur; boşsa içe aktarma ekranı yalnız dosyadan yüklemeyi sunar.

## Durum

Çalışan bir uygulama, günlük kullanımda. Arayüz Türkçe. Testler: JVM tarafında
425, Rust tarafında 135.

Veri biçimi ve kararların gerekçeleri depo dışında, kişisel notlarda tutuluyor —
bu depo uygulamanın kaynak kodudur.
