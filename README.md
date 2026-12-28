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
