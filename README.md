# Galaxy Settings Tools

日本語 · [English](README.en.md) · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

Samsungの設定アプリを拡張するVectorモジュールです。

## 主な機能

- **アプリごとの音声再生**: サウンドとバイブに、アプリごとの音声再生の許可・ミュートを管理する画面を追加します。純正のアプリ一覧を利用し、個人用と業務用を切り替えられるほか、「すべてのアプリを有効化」でミュート中のアプリをまとめて許可できます。
- **バッテリー詳細情報**: 端末情報の「バッテリー情報」に、バッテリー性能（%）・バッテリー最大容量（ASOC）・実質バッテリー健康度（`FullCapRep` ÷ 新品最大 `CAP_MAX`・内部劣化係数 `batt_capacity_max`）・実使用フル充電容量（`FullCapRep`・本日範囲）・理論フル充電容量（`FullCapNom`）・使用回数・製造日・最初の使用日を表示します。
- **実行中のサービスの修正**: 開発者向けオプションの「実行中のサービス」で、システム・アプリ／キャッシュ・空き容量のメモリ集計を `/proc/meminfo` と一覧合計に整合させ、下端の表示切れを検出して最下部までスクロールできるようにします。モジュールの設定画面から直接開くこともできます。
- **開発者向けアニメーション倍率**: 開発者向けオプションの3種類のアニメーション倍率を0.01刻みで調整できます。
- **純正「アプリ」一覧の最適化**: フィルター確定時の重複処理を削減し、Android 17以降では容量集計も軽量化します。
- **ナビゲーション・テーマ・起動の高速化**: ナビゲーションバーのジェスチャー／ボタン切り替えを高速化（SystemUIを有効にすると既存の通知表示を再利用）、ライト／ダーク切り替え時の閉じた通知一覧のレイアウト集約とエッジパネル取っ手の再利用、設定アプリ起動時の軽量化を行います。
- **クラッシュ保護（CrashGuard）**: 起動直後にクラッシュが続いたホストのフックを自動停止します。バックグラウンドANRは判定から除外し、モジュールまたはホストの更新時に保護状態を自動リセットします。アプリ内の「クラッシュ保護を解除」を押すと、起動中のホストでもすぐにフックが再有効化されます。
- **Material 3**: 対応端末ではアプリ内の **Material You** スイッチで、壁紙に合わせたDynamic Color（オン）と標準のブルーテーマ（オフ）を即座に切り替えられます。
- **ライセンス画面**: アプリ本体とオープンソースライブラリをまとめてフルスクリーンで一覧表示します。名前・ライセンス・IDで検索でき、ライセンス本文をコピーできます。

## 対応環境

Android 15（API 35）以降の `arm64-v8a` 対応Galaxyと、Vectorなどのlibxposed API 102対応マネージャーが必要です（`targetSdk 37`）。

- **Android 15 / One UI 7・Android 16 / One UI 8（8.5を含む）** では、開発者向けアニメーション倍率の編集、純正アプリ一覧のフィルター軽量化、バッテリー詳細情報、実行中のサービスのメモリ集計・スクロール修正に対応します。設定アプリでライト／ダークモードを手動で切り替えるときは、変更をバックグラウンドで処理します。
- **Android 17 / One UI 9以降** では、上記に加えて、容量集計、アプリごとの音声再生、ナビゲーション切り替え高速化、System UIとホームのテーマ切り替え最適化、設定アプリ起動の軽量化などにも対応します。

機種やファームウェアの違いによる影響を抑えるため、DexKitで機能ごとにフック先を動的に特定し、解析結果を永続キャッシュに保存します。対象アプリのクラス、メソッドの引数と戻り値、フィールドの型を確認できた機能だけを有効にします。

## 対応言語

アプリUIは以下の **10言語** に対応しています。

- English (`en`) / 日本語 (`ja`) / 한국어 (`ko`) / 简体中文 (`zh-CN`) / 繁體中文 (`zh-TW`) / Русский (`ru`) / Português (Brasil) (`pt-BR`) / Bahasa Indonesia (`id`) / Türkçe (`tr`) / Español (`es`)

初期設定では端末の言語に従います。Android 13 以降の **システム設定 → アプリ → Galaxy Settings Tools → 言語** から、アプリ単位で表示言語を変更できます。

## 導入方法

安定版は [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) または [GitHub Releases](https://github.com/OneUI-Mods/GalaxySettingsTools/releases/latest) から導入・更新できます。

1. Vectorでモジュールを「設定」に有効にし、設定アプリを再読み込みします。
2. ナビゲーション切り替えの通知最適化を使う場合は「System UI」も有効にし、初回だけSystemUIを再読み込みします。
3. エッジパネルのテーマ切り替え最適化を使う場合は「One UIホーム」も有効にしてホームを再読み込みします。

One UI Home Tweaksから移行する場合は、設定フック分離済みの 0.21.279 以降（エッジパネル最適化を含める場合は 0.21.288 以降）に更新してください。アプリ別の音声再生設定はAndroidシステム側で保存されます。

## ビルド・ライセンス

ビルド時は `GALAXY_SETTINGS_SIGNING_PROPERTIES` にリポジトリ外またはGit管理外の署名設定を指定し、`./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease` を実行します。

リリースAPKは、R8によるコード圧縮とリソース縮小に加え、対応ABIを `arm64-v8a` のみに絞り、収録する言語リソースを上記の10ロケールに限定して軽量化しています。

本体は [MIT License](LICENSE) で公開しています。

## 開発を応援する

このプロジェクトが役に立ったら、[GitHub Sponsors](https://github.com/sponsors/ryuya0124) で開発を応援していただけるとうれしいです。

[![開発を応援する](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
