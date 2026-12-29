# escape-the-poket

Google Pixel 9a（Tensor G4 / Mali-G715 / 実質空き RAM 約 4GB）で、Steam 版『Escape the Backrooms』(AppID: `1943950`) をマルチプレイ込み・60fps 狙いで動かすための最適化設定＆起動ランチャー Android アプリです。

## 主な機能
- **プリセット切替**:
  - 極限 60fps 狙い (480p / テクスチャプール 512MB)
  - バランス (540p / 640MB)
  - 安定 30fps (720p / 768MB)
- **Steam マルチプレイ軽量起動**: `-silent -no-browser -nobigpicture -nofriendsui -no-overlay` などの省メモリフラグを自動生成
- **Mali-G715 向け設定**: `-dx11` 強制、Box64 / DXVK 環境変数の自動出力
- **近接ボイスチャット対応**: `PULSE_LATENCY_MSEC=60` による低遅延オーディオ設定
- **ワンタップコピー / 共有**: `Engine.ini` / `GameUserSettings.ini` / `launch.sh`

## 署名設定
1. デフォルトはリポジトリ同梱の開発用固定キーストアを使用します。
   - `app/signing/mimi-dev.p12`（自己署名・RSA 2048・10年・PKCS12）
   - `app/signing/signing.properties`（エイリアス: `mimi-dev` / パスワード: `mimi-dev-password`）
2. 以下の環境変数が設定されている場合のみ、環境変数側を優先します。
   - `ANDROID_KEYSTORE_PATH`
   - `ANDROID_KEYSTORE_TYPE`
   - `ANDROID_KEYSTORE_PASSWORD`
   - `ANDROID_KEY_ALIAS`
   - `ANDROID_KEY_PASSWORD`

## リリース（GitHub Actions）
`main` ブランチへのプッシュまたは手動実行で `.github/workflows/android-release.yml` が動作し、署名済み APK をビルドして GitHub Release にアップロードします。

- ローリングリリース: `v0.1.0-latest`（常に最新のビルドを `--clobber` で更新）
- バージョン付きリリース: アプリの `versionName` と同名のタグ（例: `v0.9.0`）で GitHub Release を作成し、APK アセット（`escape-the-poket-release.apk`）を必ず追加します。

### 変更履歴
- **0.11.2** (`versionCode = 18`): ダウンロード速度設定を追加。設定画面から「超高速（並列4）/ 高速（3）/ 普通（2）/ おそい（1）」を選択でき、選択は保存されて次回以降のダウンロードに適用される。
- **0.11.1** (`versionCode = 17`): チャンク展開時の OutOfMemoryError を修正。並列チャンク処理を 4→2 に抑制し、`android:largeHeap` を有効化してヒープを拡張。並列数抑制により発熱とバッテリー消費も軽減し、充電しながらのダウンロードを推奨する案内を追加。
- **0.11.0** (`versionCode = 16`): バックグラウンドダウンロード対応と DNS 解決の抜本対策。(1) ダウンロードをフォアグラウンドサービスで実行し、アプリを背面にしても継続可能。進捗は常駐通知に表示され、完了・エラー・中止時は結果通知が届く。(2) DNS-over-HTTPS（Google/Cloudflare）リゾルバを OkHttp に注入し、キャリアDNSが SteamPipe CDN ホストを解決できない問題（`EAI_NODATA`）を回避。(3) ログオン時の cellID を使って CDN サーバー一覧を取得し、チャンク失敗時はサーバー一覧を再取得してリトライ継続。※0.10.5 はキャリアDNS起因のホスト解決失敗でダウンロードが止まる問題があったため 0.11.0 で修正。※0.11.0 は動画チャンク展開時にメモリ不足で止まる問題があったため 0.11.1 で修正。
- **0.10.5** (`versionCode = 15`): Steam CDN の死んでいるホスト（DNS 解決できない `alibaba.cdn.steampipe.steamcontent.com` 等）でダウンロードが止まる問題を修正。サーバーをホスト単位で重複排除し、DNS 失敗したホストをセッション内ブラックリストでスキップ、成功したホストを優先使用するよう変更。チャンクのリトライ回数もサーバー数に応じて増加。※0.10.4 は CDN ホスト解決失敗でダウンロードが止まる問題があったため 0.10.5 で修正。なお 0.10.5 実機では前進したものの、別ホスト（`cache7-tyo3.steamcontent.com`）でも解決失敗が発生したため、DNS-over-HTTPS による対策を 0.11.0 で実施。
- **0.10.4** (`versionCode = 14`): 0.10.3 の Spongy Castle 依存座標のバージョン誤記を修正（正しくは `1.58.0.0`）。内容は 0.10.3 と同じ。CryptoHelper の初期化失敗は解消し、Manifest 取得とチャンクダウンロード開始まで確認。
- **0.10.3** (`versionCode = 13`): Manifest 復号時の `CryptoHelper` 初期化失敗（NoClassDefFoundError）を修正。Android 向けの暗号化プロバイダとして Spongy Castle（`com.madgag.spongycastle:prov:1.58.0.1`）を同梱し、JavaSteam が優先的に読み込むようにした。エラーの原因チェーン全体をダイアログ表示するよう改善。※座標のバージョン誤記でビルドが失敗したため未リリース。
- **0.10.2** (`versionCode = 12`): ダウンロード開始後にアプリがクラッシュする問題を修正。Zstd ネイティブの事前セルフテスト、ダウンロード処理全体の `Throwable` 捕捉（`Error` 系でも落ちずにダイアログ表示）、エラー詳細の `download_error.txt` 保存、コールバックポンプの耐障害性向上。
- **0.10.1** (`versionCode = 11`): Steam CDN からの Depot 実ダウンロードを実装（Manifest 取得、チャンクの復号・Zstd 展開・書き込み、SHA-1/Adler32 検証、再実行時のレジューム、キャンセル、WakeLock）。Zstd ネイティブは Android 向け AAR 版（`zstd-jni:1.5.7-12@aar`）に切り替え。※0.10.0 はビルドエラー（import 漏れ）のため未リリース。※0.10.1 はダウンロード中にクラッシュする問題があったため 0.10.2 で修正。※0.10.2 は CryptoHelper 初期化失敗で Manifest 取得ができなかったため 0.10.3 で修正。
- **0.9.0** (`versionCode = 9`): 正式なバージョン付き GitHub Release（`v0.9.0`）を新規作成し、APK を追加。ローリングリリース `v0.1.0-latest` も同時に更新。
- **0.8.0** (`versionCode = 8`): JavaSteam (`in.dragonbra:javasteam:1.8.0`) 導入ビルドの失敗を修正（Kotlin 2.2.21 への統一、存在しない `zstd-jni` の `@aar` 依存の修正、署名 jar の `META-INF` 重複回避）。Steam CM 接続による BuildID / Depot 情報取得までを実装。
