<h1 align="center">
  <img src="assets/readme/banner-en.png" width="304" alt="Mulin">
</h1>
<p align="center">Android で好きな AI モデルを使えます。複数のアシスタントとグループで話したり、手元の資料について質問したり、スマホのタスクを予約したりできます。</p>

<p align="center">
  <strong><a href="https://github.com/Zer0Qing/Mulin/releases/latest">APK をダウンロード</a></strong> · Android 8.0+
</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <b>日本語</b> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <img src="screenshots/en/chat.webp" width="220" alt="アシスタントとのチャット">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/chat.webp">アシスタントとのチャット</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="assets/readme/apk-downloads.png" width="119" height="25" alt=""><br>
    <strong>APK ダウンロード累計 29,407 回</strong></a><br>
  2026-12-13 時点の GitHub Releases 正式版 APK ファイルの累計ダウンロード数。
</p>

<p align="center">
  <a href="#機能">機能</a> · <a href="#ダウンロードとインストール">ダウンロードとインストール</a> · <a href="#クイックスタート">クイックスタート</a> · <a href="#データと接続">データと接続</a> · <a href="#コントリビュート">コントリビュート</a>
</p>

## 機能

### アシスタントと個別・グループで話す

アシスタントごとにモデルと役割を設定し、個別に話したり、同じグループに招いたりできます。メッセージを長押しするとテキストを選択でき、ダブルタップすると操作メニューが開きます。設定に応じて画像、ファイル、音声も送れます。

グループで「一人は紙の船の折り方を書いて、もう一人は子ども向けの展示パネルにまとめて」と頼んでみましょう。

<p align="center">
  <img src="screenshots/en/group-chat.webp" width="260" alt="複数のアシスタントとのグループチャット">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">複数のアシスタントとのグループチャット</a>
</p>

<details>
<summary>閲覧、対話型カード、音声と画像</summary>

- 長文を全画面で読めます。チャットはコードの色分け、KaTeX、Mermaid、和欧文混植の字間調整に対応します。 回答の版を切り替えると、次のメッセージは選んだ版に続きます。
- HTML や SVG のカードは進み具合を保存し、バックグラウンドでアシスタントに質問できます。単語カードやクイズ、小さなツールに使えます。
- チャット、タイトル、要約、記憶整理で別々のモデルを選べます。設定に応じて画像の内容理解、音声入力、読み上げ、PDF・DOCX・EPUB の解析やオフライン OCR が使えます。

</details>

<details>
<summary>複数のアシスタントとメッセージチャネル</summary>

- アシスタントごとにモデル、役割、記憶、ツールを設定できます。チャット内の `@` で別のアシスタントに頼んだり、グループで資料を共有しながら分担したりできます。
- WeChat、QQ、Feishu、Telegram、DingTalk を接続できます。チャネルはアシスタントごとに管理し、相手ごとに個別の会話履歴を保持します。

<p align="center">
  <img src="screenshots/en/assistants.webp" width="260" alt="アシスタントの管理">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/assistants.webp">アシスタントの管理</a>
</p>

</details>

### 手元の資料から答えを探す

ナレッジベースに資料を取り込み、チャットから検索したり、回答に引用された資料を開いたりできます。新規のナレッジベースでは、初期設定のままオフラインでキーワード検索が使えます。繰り返し使う情報は、長期記憶を有効にして覚えさせることもできます。

イベントの案内を取り込んだら、「事前に用意するものをチェックリストにして、PDF の該当箇所も教えて」と質問できます。

<p align="center">
  <img src="screenshots/en/knowledge.webp" width="260" alt="ナレッジベース">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">ナレッジベース</a>
</p>

<details>
<summary>長期記憶と資料検索</summary>

- 会話から事実を拾い、会話を要約し、記憶を整理できます。記憶を開くと元のメッセージと変更履歴を確認できます。
- 「あなたについて」のプロフィールは端末に別途保存され、個別に切り替えられます。
- 新しいナレッジベースでは、初期設定でオフラインのキーワード検索を使えます。意味検索とキーワード検索の併用を設定したり、`@文書` で検索範囲を限定したり、引用元を開いたりできます。

</details>

### リマインダーとスマホのタスクを予約する

アシスタントにリマインダーや定期タスクを設定し、受信トレイから元の会話に戻れます。必要に応じてウェブ検索、MCP ツール、スキル、プラグインを追加できます。権限を許可すれば、アシスタントによる端末操作も可能です。

「金曜の午後 5 時にイベントの備品を確認するように知らせて」と頼めます。予約タスクには次回の実行時刻と履歴が表示されます。

<p align="center">
  <img src="screenshots/en/automation.webp" width="260" alt="自動化">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/automation.webp">自動化</a>
</p>

<details>
<summary>リマインダー、拡張機能、端末内ランタイム</summary>

- リマインダーやアシスタントからのメッセージを予約し、通知を控える時間帯も設定できます。
- 「ツールとプラグイン」で MCP、スキル、プラグインを管理します。`.skill.json` を取り込んだり、操作手順を再利用できるスキルとして記録したりできます。
- 必要に応じてユーザー補助、Shizuku、Root、Termux を設定します。別途取得する Ubuntu ランタイムで Node.js と Python を実行し、仮想画面で画面操作もできます。
- 端末内リソースセンターでテキストモデルや音声リソースを取得すると、オフラインでモデルを試したり録音を書き起こしたりできます。
- SSH で自分の Linux コンピュートノードに接続できます。端末や遠隔での操作には権限が必要で、内容に応じて確認が表示されます。

<p align="center">
  <img src="screenshots/en/resources.webp" width="260" alt="リソースとツール">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/resources.webp">リソースとツール</a>
</p>

</details>

### 会話を保存・バックアップする

Mulin の利用にアプリのアカウント登録は不要です。会話、記憶、ナレッジベースは初期設定では端末に保存されます。ホームのレイアウトや外観は変更でき、データのバックアップや別の端末への移行もできます。

機種変更の前に暗号化バックアップをエクスポートし、新しい端末で会話をプレビューしてから復元できます。

<p align="center">
  <img src="screenshots/en/home.webp" width="260" alt="チャットのホーム">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/home.webp">チャットのホーム</a>
</p>

<details>
<summary>ホームの外観、バックアップ、移行</summary>

- タブ型ホームやドロワー型ホームを選び、テーマ、吹き出し、動的な配色を調整できます。
- 暗号化したローカルデータの書き出しや WebDAV・S3 へのバックアップ、対応形式のチャット履歴の取り込みができます。
- API キーは Android Keystore で保護されます。送信前の機密情報マスクを有効にできます。送信される内容は「データと接続」に記載しています。

<p align="center">
  <img src="screenshots/en/settings.webp" width="260" alt="設定">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/settings.webp">設定</a>
</p>

</details>

## ダウンロードとインストール

最新の公開版は **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)** です。**Android 8.0（API 26）以降**で利用できます。

| 端末 | 選ぶ APK |
| --- | --- |
| 一般的な Android スマートフォン | [`arm64-v8a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_arm64-v8a.apk) |
| 旧型の 32 ビット ARM 端末 | [`armeabi-v7a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_armeabi-v7a.apk) |
| アーキテクチャが不明、または x86/x86_64 エミュレーター | [`universal`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_universal.apk)（容量大） |

- [GitHub リリース](https://github.com/Zer0Qing/Mulin/releases/latest)
- [公式ダウンロードページ](https://museai.ltd/download/)

上記の公式リンクから入手してください。更新時は、先にローカルデータをバックアップしてから、既存の公開版と同じ署名の APK を上書きインストールしてください。

## クイックスタート

1. **モデルを接続する**。初回設定の案内に従うか、あとで設定からモデル提供元を追加します。アプリの無料モデルを試すほか、DeepSeek、Qwen、OpenAI、Anthropic、Gemini や互換 API を利用できます。必要な場合は API キーを入力し、接続をテストしてモデル一覧を取得します。
2. **最初のメッセージを送る**。チャット用モデルを選んで会話を始めます。

## データと接続

モデルへのリクエストは、選んだプロバイダーに直接送信されます。回答に必要なメッセージ、資料の抜粋、添付ファイルが含まれる場合があります。利用枠と料金はプロバイダーが決めます。自前の接続先を使う場合は、スマホからアクセスできるようにしてください。

ウェブ検索、クラウドバックアップ、メッセージチャネルは必要なときに設定します。送信したデータは設定先のサービスで処理されます。端末操作やスクリプトには、対応する権限や実行環境が必要です。

## 技術スタックとモジュール

| 領域 | 技術 |
|---|---|
| 言語 / UI | Kotlin 2.4 · Jetpack Compose · Material 3 |
| アーキテクチャ | MVVM + 単方向データフロー · Koin |
| データ / 検索 | Room (SQLite) · DataStore · ONNX Runtime · HNSW + FTS |
| 通信 / リモート | OkHttp · Ktor · JSch（SSH トンネル） |
| ランタイム / 解析 | `proot` Ubuntu ランタイム · PDFBox · ML Kit OCR · 独自 PTY/xterm |
| 品質チェック | detekt · ktlint · Android Lint · カスタム CI スクリプト |

```text
:app                        本体アプリ（UI・セッション・ツール実行・チャネル・設定）
:ai                         モデルプロバイダー抽象層（OpenAI / Anthropic / Gemini）
:memory                     メモリエンジン（事実ストア・要約・Dream 整理）
:conversation-core          モジュール共通の会話状態・契約
:material3                  ダイナミックカラー・カスタムテーマ拡張
:miniphone                  独立ミニスマホモジュール
:accessibility(+provider)   アクセシビリティサービスと別プロセス常駐プロバイダー
:virtual-display-*          仮想ディスプレイプロトコルとサーバー
:common                     ロギング・Result・プロセス書き込みゲート等の共通基盤
```

---

## ソースからビルド

必要環境：**JDK 21**、**Android SDK**（Platform 36 / Build-Tools 36.0.0）。

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

リリースビルドにはバージョン指定とルート直下の `keystore.properties` が必要です：

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<number>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## コントリビュート

Issue、PR、プラグインや翻訳の貢献を歓迎します：

- [コントリビュートガイド](CONTRIBUTING.md) · [セキュリティポリシー](SECURITY.md) · [プラグイン開発ドキュメント](docs/plugin/)
- PR を出す前に `ci/script/` のチェックスクリプトと単体テストの通過を確認してください。

---

## サポートと連絡先

Mulin は個人で開発・保守している完全無料のオープンソースプロジェクトです。役に立ったと感じたら、コーヒー一杯分の支援をいただけると励みになります：

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="WeChat Pay">
  <img src="art/support/alipay.jpg" width="180" alt="Alipay">
  <img src="art/support/wechat-group.jpg" width="180" alt="WeChat Group">
  <img src="art/support/qq-group.jpg" width="180" alt="QQ Group">
</p>

<p align="center">
  <a href="https://museai.ltd">公式サイト</a> · <a href="art/support/qq-group.jpg">QQ グループの QR コード</a>
</p>

成都の個人開発者が保守しています。連絡先 WeChat：`QingTian07707`。

---

## ライセンス

**GNU General Public License v3**（GPL v3）。詳細は [LICENSE](LICENSE) と [NOTICE](NOTICE) をご覧ください。
