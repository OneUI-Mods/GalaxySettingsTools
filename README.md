# Galaxy Settings Tools

Samsungの設定アプリを拡張するVectorモジュールです。

- サウンドとバイブに、アプリごとの音声再生の許可・ミュートを管理する画面を追加します。純正のアプリ一覧を利用し、個人用と業務用を切り替えられます。
- 純正の「アプリ」で、フィルター確定時の重複処理を削減します。
- ナビゲーションバーのジェスチャーとボタンの切り替えを高速化します。SystemUIを有効にすると、切り替え時に既存の通知表示を再利用します。
- ライト／ダーク切り替え時に、閉じた通知一覧のレイアウトをまとめ、エッジパネルの取っ手を再利用します。
- 開発者向けオプションで、3種類のアニメーション倍率を0.01刻みで調整できます。
- One UI Home Tweaksにあった設定アプリ起動時の処理軽量化を引き継ぎます。

Android 17 / One UI 9 BZI9 のGalaxy S26 Ultraと、libxposed API 102対応のVectorが対象です。Vectorでモジュールを「設定」に有効にして、設定アプリを再読み込みします。ナビゲーション切り替えの通知最適化を使う場合は「System UI」も有効にし、初回だけSystemUIを再読み込みしてください。この最適化は One UI Home Tweaks 0.21.283 から Galaxy Settings Tools に移りました。One UI Home Tweaksから移行するときは、設定フックを分離済みの0.21.279以降に更新してください。エッジパネルの最適化は、Vectorで「One UIホーム」も有効にしてホームを再読み込みすると使えます。以前にエッジパネルを最適化していた場合は、One UI Home Tweaksを0.21.288以降に更新してください。アプリ別の再生設定はAndroidが保存します。

ビルド時は `GALAXY_SETTINGS_SIGNING_PROPERTIES` にリポジトリ外またはGit管理外の署名設定を指定し、`./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease` を実行します。
