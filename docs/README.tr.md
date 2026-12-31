# Galaxy Settings Tools

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · Türkçe · [Español](README.es.md)

Samsung'un Ayarlar uygulamasını genişleten bir Vector modülü.

## Özellikler

- **Uygulama bazlı ses oynatma**: **Sesler ve titreşim** altına yerel uygulama listesini kullanan, Kişisel/İş profili geçişli ve **Tüm uygulamaları etkinleştir** düğmeli ses izni/sessize alma ekranı ekler.
- **Pil sağlığı ayrıntıları**: **Telefon hakkında → Pil bilgileri** altında pil sağlığı (%), maksimum kapasite (ASOC), gerçek pil sağlığı (`FullCapRep` ÷ başlangıç tepe değeri `CAP_MAX` ve dahili katsayı `batt_capacity_max`), gerçek tam şarj kapasitesi (`FullCapRep` ve günlük aralık), nominal tam şarj kapasitesi (`FullCapNom`), döngü sayısı, üretim tarihi ve ilk kullanım tarihini gösterir.
- **Çalışan hizmetler bellek ve kaydırma düzeltmesi**: Geliştirici seçenekleri → **Çalışan hizmetler** ekranındaki Sistem, Uygulamalar/Önbellek ve Boş bellek toplamlarını `/proc/meminfo` ve liste toplamlarıyla uyumlu hale getirir, alt kaydırma kesilmesini düzeltir ve modül arayüzünden doğrudan kısayol sunar.
- **Geliştirici animasyon ölçekleri**: Üç geliştirici animasyon ölçeğini `0,01` adımlarla ayarlar.
- **Yerel Uygulamalar listesi optimizasyonu**: Filtre uygulanırken gereksiz işlemleri azaltır; Android 17+ sürümlerinde depolama boyutu hesaplamasını da hızlandırır.
- **Gezinme, tema ve açılış optimizasyonları**: Hareket/düğme gezinme geçişini hızlandırır (System UI etkinse mevcut bildirim görünümlerini yeniden kullanır), açık/koyu tema geçişinde gizli bildirim düzenlerini birleştirir, Edge panel tutamacını yeniden kullanır ve Ayarlar açılış yükünü azaltır.
- **Çökme koruması (CrashGuard)**: Başlangıçta art arda çöken ana uygulamalarda hook'ları otomatik duraklatır (arka plan ANR'lerini hariç tutar) ve güncellemede otomatik sıfırlanır. **Çökme korumasını sıfırla** ile çalışan ana uygulamalarda hook'lar anında yeniden açılır.
- **Material 3**: Desteklenen cihazlarda **Material You** anahtarıyla duvar kağıdına bağlı Dynamic Color ve standart mavi tema arasında anında geçiş yapılır.
- **Tam ekran lisans görüntüleyici**: Uygulama ve açık kaynak kütüphane lisanslarını ad, lisans veya ID ile arayıp kopyalamanızı sağlar.

## Gereksinimler

Android 15 (API 35) ve üzeri `arm64-v8a` Samsung Galaxy ile Vector (veya başka bir libxposed API 102 yöneticisi) gerekir (`targetSdk 37`).

- **Android 15 / One UI 7 ve Android 16 / One UI 8 (8.5 dahil)**: animasyon ölçeği düzenleyici, Uygulamalar listesi filtre optimizasyonu, pil ayrıntıları, Çalışan hizmetler bellek/kaydırma düzeltmeleri ve elle açık/koyu tema geçişinin arka planda işlenmesi desteklenir.
- **Android 17 / One UI 9 ve üzeri**: bunlara ek olarak depolama hesaplama, uygulama bazlı ses oynatma, daha hızlı gezinme geçişi, System UI ve One UI Home tema geçiş optimizasyonları ile daha hızlı Ayarlar açılışı desteklenir.

Cihaz ve yazılım farklarına uyum için her özellikte DexKit ile dinamik çözümleme ve kalıcı önbellek kullanılır; yalnızca sınıf, yöntem ve alan türleri doğrulanan özellikler etkinleştirilir.

## Desteklenen diller

Uygulama arayüzü **10 dili** destekler:

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`) ve Español (`es`).

Varsayılan olarak cihaz dili kullanılır. Android 13 ve üzeri sürümlerde **Ayarlar → Uygulamalar → Galaxy Settings Tools → Dil** üzerinden yalnızca bu uygulama için dil seçilebilir.

## Kurulum

Kararlı sürümü [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) veya [GitHub Releases](https://github.com/OneUI-Mods/GalaxySettingsTools/releases/latest) üzerinden yükleyip güncelleyebilirsiniz.

1. Vector'da modülü **Ayarlar** için etkinleştirin ve Ayarlar uygulamasını yeniden yükleyin.
2. Gezinme geçişinde bildirim yeniden kullanımı için **System UI** seçeneğini de etkinleştirip bir kez yeniden yükleyin.
3. Edge panel tema geçiş optimizasyonu için **One UI Home** seçeneğini de etkinleştirip Ana Ekranı yeniden yükleyin.

One UI Home Tweaks'ten geçiş yaparken 0.21.279+ (Edge panel optimizasyonu için 0.21.288+) sürümüne güncelleyin. Uygulama bazlı ses durumları Android tarafından saklanır.

## Derleme ve lisans

`GALAXY_SETTINGS_SIGNING_PROPERTIES` değişkenini depo dışındaki (veya Git'ten hariç tutulan) bir imza yapılandırma dosyasına yönlendirip `./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease` komutunu çalıştırın.

Yayın derlemeleri R8 kod/kaynak küçültme kullanır, yalnızca `arm64-v8a` mimarisini ve yukarıdaki 10 dili içerir.

[MIT License](../LICENSE) altında dağıtılmaktadır.

## Geliştirmeye destek olun

Bu projeyi yararlı bulduysanız çalışmalarıma [GitHub Sponsors](https://github.com/sponsors/ryuya0124) üzerinden destek olabilirsiniz.

[![Geliştirmeye destek olun](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
