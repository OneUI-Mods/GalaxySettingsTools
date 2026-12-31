# Galaxy Settings Tools

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · 繁體中文 · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

擴充三星「設定」應用程式的 Vector 模組。

## 主要功能

- **依應用程式管理音訊播放**：在 **音效與震動** 中新增個別應用程式音訊播放允許／靜音管理畫面，沿用原廠應用程式清單並支援個人／工作設定檔切換，亦可透過 **啟用所有應用程式** 一鍵解除靜音。
- **電池詳細資訊**：於 **關於手機 → 電池資訊** 顯示電池健康度（%）、最大容量（ASOC）、實質電池健康度（`FullCapRep` ÷ 初始峰值 `CAP_MAX` 與內部係數 `batt_capacity_max`）、實測滿電容量（`FullCapRep` 與當日範圍）、理論滿電容量（`FullCapNom`）、循環次數、製造日期與首次使用日期。
- **執行中的服務修正**：使開發人員選項 **執行中的服務** 之系統、應用程式／快取與可用記憶體統計與 `/proc/meminfo` 及清單總計一致，動態偵測底部裁切讓清單可捲動至最底端，並提供模組內快速捷徑。
- **開發人員動畫倍率**：以 `0.01` 為刻度微調開發人員選項中的三種動畫縮放倍率。
- **原廠「應用程式」清單最佳化**：減少套用篩選時的重複處理，並在 Android 17 以上減輕容量統計負擔。
- **導覽、主題與啟動加速**：加速手勢／按鈕導覽列切換（啟用 System UI 時重複使用既有通知檢視），於淺色／深色切換時彙整收合通知列版面並重複使用側螢幕面板把手，同時減輕設定應用程式啟動負擔。
- **當機保護（CrashGuard）**：宿主程式於啟動後連續當機時自動暫停其 Hook（不含背景 ANR），並在模組或宿主更新時自動重設；點選應用程式內的 **重設當機保護** 可讓執行中的宿主立即重新啟用 Hook。
- **Material 3**：支援裝置可透過應用程式內 **Material You** 開關即時切換桌布動態色彩與標準藍色主題。
- **全螢幕授權檢視器**：統一列出本應用程式與開放原始碼函式庫授權，支援依名稱、授權或 ID 搜尋並複製全文。

## 支援環境

需要 Android 15（API 35）以上的 `arm64-v8a` Samsung Galaxy 與 Vector 等支援 libxposed API 102 的管理員（`targetSdk 37`）。

- **Android 15 / One UI 7 與 Android 16 / One UI 8（含 8.5）**：支援開發人員動畫倍率編輯、原廠應用程式清單篩選最佳化、電池詳細資訊，以及執行中的服務記憶體與捲動修正；於設定手動切換淺色／深色模式時於背景處理變更。
- **Android 17 / One UI 9 以上**：除上述項目外，亦支援容量統計最佳化、個別應用程式音訊播放、導覽切換加速、System UI 與主螢幕主題切換最佳化，以及設定啟動輕量化。

為因應機型與韌體差異，模組透過 DexKit 依功能動態解析 Hook 目標並持久快取結果，僅在類別、方法簽章與欄位型別均驗證通過時啟用對應功能。

## 支援語言

應用程式介面支援以下 **10 種語言**：

- English (`en`)、日本語 (`ja`)、한국어 (`ko`)、简体中文 (`zh-CN`)、繁體中文 (`zh-TW`)、Русский (`ru`)、Português (Brasil) (`pt-BR`)、Bahasa Indonesia (`id`)、Türkçe (`tr`)、Español (`es`)

預設跟隨系統語言。在 Android 13 以上裝置中，可透過 **設定 → 應用程式 → Galaxy Settings Tools → 語言** 單獨切換本應用程式語言。

## 安裝方式

可透過 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/GalaxySettingsTools/releases/latest) 安裝與更新穩定版。

1. 在 Vector 中為 **設定** 啟用本模組並重新載入設定應用程式。
2. 若要使用導覽切換的通知重複使用最佳化，請同時勾選 **System UI** 並於初次啟用時重新載入 System UI。
3. 若要使用側螢幕面板主題切換最佳化，請同時勾選 **One UI 主螢幕** 並重新載入主螢幕。

從 One UI Home Tweaks 移轉時，請更新至已分離設定 Hook 的 0.21.279 以上（含側螢幕最佳化則需 0.21.288 以上）。個別應用程式音訊播放狀態由 Android 系統儲存。

## 建置與授權

將 `GALAXY_SETTINGS_SIGNING_PROPERTIES` 指向儲存庫外（或未受 Git 追蹤）的簽署設定檔，並執行 `./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease`。

正式版 APK 採用 R8 程式碼與資源縮減、僅納入 `arm64-v8a` ABI 及上述 10 種語言資源以縮減體積。

本應用程式採用 [MIT License](../LICENSE) 釋出。

## 支持開發

如果這個專案對你有幫助，歡迎透過 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的開發工作。

[![支持開發](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
