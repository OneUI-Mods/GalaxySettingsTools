# Galaxy Settings Tools

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · Bahasa Indonesia · [Türkçe](README.tr.md) · [Español](README.es.md)

Modul Vector yang memperluas aplikasi Setelan bawaan Samsung.

## Fitur

- **Pemutaran audio per aplikasi**: menambahkan layar izin/bisukan audio per aplikasi di bawah **Suara dan getar**, memakai daftar aplikasi bawaan dengan perpindahan profil Pribadi/Kerja serta tombol **Aktifkan semua aplikasi**.
- **Detail kesehatan baterai**: menampilkan kesehatan baterai (%), kapasitas maksimum (ASOC), kesehatan baterai aktual (`FullCapRep` ÷ puncak awal `CAP_MAX` dan faktor internal `batt_capacity_max`), kapasitas penuh aktual (`FullCapRep` dan rentang harian), kapasitas penuh nominal (`FullCapNom`), jumlah siklus, tanggal produksi, dan tanggal pertama digunakan di **Tentang ponsel → Informasi baterai**.
- **Perbaikan memori & gulir Layanan berjalan**: menyelaraskan total memori Sistem, Aplikasi/Cache, dan Bebas di **Opsi pengembang → Layanan berjalan** dengan `/proc/meminfo` dan total daftar, memperbaiki pemotongan gulir di bagian bawah, serta menyediakan pintasan langsung dari UI modul.
- **Skala animasi pengembang**: mengatur ketiga skala animasi Opsi pengembang dengan kelipatan `0,01`.
- **Optimasi daftar Aplikasi bawaan**: menghilangkan pemrosesan berulang saat menerapkan filter, serta meringankan perhitungan ukuran penyimpanan di Android 17+.
- **Optimasi navigasi, tema, dan peluncuran**: mempercepat perpindahan bilah navigasi gestur/tombol (memakai ulang tampilan notifikasi bila System UI aktif), menggabungkan tata letak panel tersembunyi serta memakai ulang pegangan panel Edge saat beralih tema terang/gelap, dan mempercepat pembukaan Setelan.
- **Perlindungan crash (CrashGuard)**: otomatis menjeda hook jika host berulang kali crash tepat setelah diluncurkan (mengabaikan ANR latar belakang) dan diatur ulang otomatis saat pembaruan. Ketuk **Atur ulang perlindungan crash** untuk langsung mengaktifkan kembali hook.
- **Material 3**: sakelar **Material You** mengganti tema secara instan antara Dynamic Color sesuai wallpaper dan tema biru standar.
- **Penampil lisensi layar penuh**: menampilkan lisensi aplikasi dan pustaka sumber terbuka dalam satu tempat dengan pencarian dan salin teks lengkap.

## Persyaratan

Memerlukan Samsung Galaxy `arm64-v8a` dengan Android 15 (API 35) atau lebih baru serta Vector (atau manajer libxposed API 102 lainnya); `targetSdk 37`.

- **Android 15 / One UI 7 dan Android 16 / One UI 8 (termasuk 8.5)**: editor skala animasi, optimasi filter daftar Aplikasi, detail baterai, perbaikan memori & gulir Layanan berjalan, serta pemrosesan pergantian mode terang/gelap manual di latar belakang.
- **Android 17 / One UI 9 ke atas**: juga mendukung optimasi perhitungan penyimpanan, audio per aplikasi, perpindahan navigasi lebih cepat, optimasi transisi tema System UI & One UI Home, serta peluncuran Setelan lebih cepat.

Modul memakai DexKit untuk menentukan target hook secara dinamis dengan cache persisten, dan hanya mengaktifkan fitur yang kelas, metode, dan bidangnya terverifikasi.

## Bahasa yang didukung

Antarmuka aplikasi mendukung **10 bahasa**:

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`), dan Español (`es`).

Secara default mengikuti bahasa perangkat. Di Android 13 ke atas, bahasa khusus aplikasi dapat diatur di **Setelan → Aplikasi → Galaxy Settings Tools → Bahasa**.

## Pengaturan

Pasang atau perbarui rilis stabil melalui [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) atau [GitHub Releases](https://github.com/OneUI-Mods/GalaxySettingsTools/releases/latest).

1. Aktifkan modul untuk **Setelan** di Vector lalu muat ulang aplikasi Setelan.
2. Untuk pemakaian ulang notifikasi saat beralih navigasi, aktifkan juga **System UI** dan muat ulang sekali.
3. Untuk optimasi transisi tema panel Edge, aktifkan juga **One UI Home** dan muat ulang Beranda.

Bila bermigrasi dari One UI Home Tweaks, perbarui ke 0.21.279+ (atau 0.21.288+ untuk optimasi panel Edge). Status pemutaran audio per aplikasi disimpan oleh sistem Android.

## Build dan lisensi

Arahkan `GALAXY_SETTINGS_SIGNING_PROPERTIES` ke berkas properti penandatanganan di luar repositori (atau diabaikan Git), lalu jalankan `./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease`.

Build rilis memakai R8 untuk menyusutkan kode & sumber daya, hanya menargetkan `arm64-v8a`, dan menyertakan 10 bahasa yang didukung.

Didistribusikan di bawah [MIT License](../LICENSE).

## Dukung pengembangan

Jika proyek ini bermanfaat bagi Anda, Anda bisa mendukung pengembangannya melalui [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Dukung pengembangan](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
