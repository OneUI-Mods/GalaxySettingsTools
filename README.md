# Galaxy Settings Tools

Samsungの設定アプリ専用のVectorモジュールです。

- サウンドとバイブに、アプリごとの音声再生の許可・ミュートを管理する画面を追加します。純正のアプリ一覧を利用し、個人用と業務用を切り替えられます。
- 純正の「アプリ」で、フィルター確定時の重複処理を削減します。
- 開発者向けオプションで、3種類のアニメーション倍率を0.01刻みで調整できます。
- One UI Home Tweaksにあった設定アプリ起動時の処理軽量化を引き継ぎます。

Android 17 / One UI 9 BZI9 のGalaxy S26 Ultraと、libxposed API 102対応のVectorが対象です。Vectorでモジュールを「設定」に有効にして、設定アプリを再読み込みします。One UI Home Tweaksから移行するときは、設定フックを分離済みの0.21.279以降に更新してください。アプリ別の再生設定はAndroidが保存します。

ビルド時は `GALAXY_SETTINGS_SIGNING_PROPERTIES` にリポジトリ外またはGit管理外の署名設定を指定し、`./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease` を実行します。
