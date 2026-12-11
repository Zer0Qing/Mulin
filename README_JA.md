<h1 align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin">
</h1>
<p align="center">Android 向けのオープンソース個人用 AI アシスタント</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <b>日本語</b> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0">Mulin v2.8.0</a> · <a href="https://museai.ltd/download/">APK をダウンロード</a> · Android 8.0+ · <a href="LICENSE">GPLv3</a><br>
  <a href="https://museai.ltd">公式サイト</a> · <a href="https://qm.qq.com/q/905451314">QQ グループ 905451314</a>
</p>

<p align="center">
  <a href="#mulin-とは">Mulin とは</a> ·
  <a href="#ダウンロード">ダウンロード</a> ·
  <a href="#クイックスタート">クイックスタート</a> ·
  <a href="#接続のしくみ">接続のしくみ</a> ·
  <a href="#機能一覧">機能一覧</a> ·
  <a href="#スクリーンショット">スクリーンショット</a> ·
  <a href="#ソースからビルド">ソースからビルド</a> ·
  <a href="#コントリビュート">コントリビュート</a>
</p>

---

## Mulin とは

<strong>Mulin（旧称 Muse）</strong>は、好きな AI モデルを Android スマートフォンで使える個人用アシスタントです。会話や資料の検索ができ、権限を許可すれば端末の操作も任せられます。アカウント登録は不要で、会話履歴、記憶、ナレッジベースは既定で端末内に保存されます。

- **チャットと記憶**。アシスタントごとにモデルや役割を設定し、必要に応じて長期記憶を有効にできます。チャットからナレッジベースも検索できます。
- **グループとフォローアップ**。複数のアシスタントでグループチャットをしたり、リマインダーやタスクを予約したりできます。結果は元の会話から確認できます。
- **ツールと自動化**。ウェブ検索、許可したファイルの処理、対話型カードの作成ができます。MCP、スキル、プラグインで機能を追加し、必要に応じて端末操作を許可できます。

---

## ダウンロード

最新の公開版は **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)** です。**Android 8.0（API 26）以降**で利用できます。

メッセージを長押しすると範囲を選んでコピーでき、ダブルタップでその他の操作が開きます。回答には、アシスタントが実際に参照して使った資料の出典が表示されます。

| 端末 | 選ぶ APK |
| --- | --- |
| 一般的な Android スマートフォン | `arm64-v8a` |
| 旧型の 32 ビット ARM 端末 | `armeabi-v7a` |
| アーキテクチャが不明、または x86/x86_64 エミュレーター | `universal`（容量大） |

- [GitHub リリース](https://github.com/Zer0Qing/Mulin/releases/latest)
- [公式ダウンロードページ](https://museai.ltd/download/)

上記の公式リンクから入手してください。更新時は、先にローカルデータをバックアップしてから、既存の公開版と同じ署名の APK を上書きインストールしてください。

---

## クイックスタート

1. **モデルを接続する**。初回設定の案内に従うか、あとで設定からモデル提供元を追加します。アプリの無料モデルを試すほか、DeepSeek、Qwen、OpenAI、Anthropic、Gemini や互換 API を利用できます。必要な場合は API キーを入力し、接続をテストしてモデル一覧を取得します。
2. **最初のメッセージを送る**。チャット用モデルを選んで会話を始めます。ホーム画面のレイアウトは外観設定で変更できます。
3. **必要なツールを有効にする**。テキストチャットに端末の自動操作権限は不要です。画面操作の自動化やスクリプトの実行は、アプリの案内に沿って設定します。

---

## 接続のしくみ

- **モデルへのリクエスト**。Mulin は、メッセージと回答に必要な文脈を端末から選択したモデルの接続先に送信します。クラウドモデルの場合、リクエストの処理や利用枠、料金は提供元が管理します。自分で運用する接続先を使う場合は、端末から到達できる必要があります。
- **端末内のデータ**。会話履歴、記憶、ナレッジベースは既定で端末に保存されます。記憶やナレッジ検索、添付ファイルを使うと、関連する内容がモデルへのリクエストに含まれる場合があります。外部検索、クラウドバックアップ、メッセージ連携は、設定したサービスに該当するデータを送ります。
- **外部連携**。MCP は外部ツールの接続に使います。接続サービスは、メッセージングのコールバックや A2A 接続を扱い、必要に応じて認証情報を設定します。リモート処理には自分の Linux コンピュートノードを SSH で接続できます。

---

## 機能一覧

<details>
<summary><b>チャットと閲覧体験</b> —— デュアルホーム、文字組み、対話カード、音声・ビジョン</summary>

- **2 種類のホームレイアウト**：3 タブ構成と、開いてすぐ話せるドロワー構成を切り替え可能。
- **途切れにくいストリーミング**：SSE ストリーミングの中断・再開、空応答時の非ストリーミングフォールバック、思考レベル設定（`OFF`〜`XHIGH`）に対応。
- **読みやすいレイアウトとリーダー**：日中英・数字・インラインコード間の余白調整（URL や `$...$` 数式は壊しません）、20 以上の言語のシンタックスハイライト、KaTeX、Mermaid、全画面アーティファクトリーダーを搭載。
- **カード内サイレント対話**：HTML/SVG カード内から `window.muse.ask` / `saveState` で裏側から AI に問い合わせて進捗を保存できます。
- **マルチモデルとビジョン補助**：会話・タイトル・圧縮・記憶整理でモデルを分けられ、非対応モデルへ画像を渡す際は自動で視覚説明を生成します。
- **検索・音声・ドキュメント**：Web 検索、セッションごとの内蔵ブラウザ、ストリーミング音声入力、TTS・音声クローン、PDF / DOCX / EPUB / オフライン OCR に対応。

</details>

<details>
<summary><b>記憶とナレッジベース</b> —— 4 層記憶、独立プロファイル、ローカル RAG、定時リマインド</summary>

- **4 層メモリ**：会話ストリーム → 事実抽出 → ローリング要約 → 夜間/手動の Dream 整理（ロールバック対応）。
- **独立した「あなたについて」保存**：習慣・健康・対人・仕事/学習・好みの 5 領域をナレッジベースから切り離したローカルファイルで管理し、専用スイッチで制御できます。
- **ローカル RAG**：ハイブリッド検索（ベクトル + キーワード）、`@ドキュメント` 指定、大容量ファイル向けストリーミング索引、大型フォルダの一括削除に対応。
- **時刻指定のプロアクティブ通知**：分単位の遅延や指定時刻でのウェイクアップに対応し、おやすみ時間帯は自動で繰り延べます。

</details>

<details>
<summary><b>端末操作とクラウド PC</b> —— 180+ ツール、proot ランタイム、仮想ディスプレイ、SSH</summary>

- **階層化ツールボックス**：180 以上の内蔵ツール（MCP / プラグイン / スキルで 200+ に拡張可能）を `find_tools` で必要時のみ読み込みます。
- **複数チャネルとオンデマンド環境**：別プロセス動作のアクセシビリティサービス（アプリ更新でも維持）、Shizuku、Root、Termux に加え、アプリ内から `proot` Ubuntu ランタイム（Node / Python）をオンデマンド導入可能。
- **仮想ディスプレイ & GUI Agent**：メイン画面を奪わずにバックグラウンドの仮想画面上で操作を完結できます。
- **軽量 Linux クラウド PC（Compute Node）**：自分の Linux サーバーへ SSH トンネル接続し、重い処理の委譲やリモートブラウザのライブ操作が可能です。
- **安全境界**：`device_shell` のホワイトリスト制限、4 段階ツール権限、承認ポリシー、ワークスペースサンドボックス、各社 ROM 向けバックグラウンド制限診断を備えています。

</details>

<details>
<summary><b>マルチエージェント・チャネル・プラグイン</b> —— WeChat / QQ / Feishu / Telegram / DingTalk</summary>

- **マルチアシスタント & `@` 委譲**：アシスタントごとに人格・モデル・記憶空間を分離し、`@名前` でタスクを委譲したりグループ会議で議論させたりできます。
- **5 つの外部チャットチャネル**：WeChat、QQ、Feishu、Telegram、DingTalk と連携し、連絡先ごとに履歴を分けながら同じ人格・記憶を共有します。
- **MCP・スキル・JS プラグイン**：外部 MCP サーバー（OAuth / SSE）、`.skill.json`、操作録画からのスキル化、サンドボックス化された JS プラグインに対応。

</details>

<details>
<summary><b>外観・バックアップ・プライバシー</b> —— テーマ、インポート、暗号化バックアップ</summary>

- **外観カスタム**：12 種のライト/ダークテーマ、色覚配慮パレット、Android 12+ ダイナミックカラー、179 種の独自アイコン（[muse-icons](https://github.com/Zer0Qing/muse-icons)）、7 言語 UI。
- **バックアップと移行**：暗号化ローカル書き出し、WebDAV / S3 同期、ChatGPT / CherryStudio / Chatbox / RikkaHub / Kelivo からのインポートに対応。
- **プライバシー設計**：アカウント不要、テレメトリなし、Android Keystore による機密情報保護、送信前の個人情報マスキングに対応。

</details>

---

## スクリーンショット

エミュレーターで撮影した画面です。表示内容には架空のデータを使用しています。

<p align="center">
  <img src="screenshots/en/home.webp" width="180" alt="チャットのホーム">
  <img src="screenshots/en/chat.webp" width="180" alt="アシスタントとのチャット">
  <img src="screenshots/en/group-chat.webp" width="180" alt="複数のアシスタントとのグループチャット">
  <img src="screenshots/en/knowledge.webp" width="180" alt="ナレッジベース">
</p>
<p align="center">公式サイトで原寸画像を見る<br>
  <a href="https://museai.ltd/assets/screenshots/en/home.webp">チャットのホーム</a> · <a href="https://museai.ltd/assets/screenshots/en/chat.webp">アシスタントとのチャット</a> · <a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">複数のアシスタントとのグループチャット</a> · <a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">ナレッジベース</a>
</p>

<details>
<summary>その他のスクリーンショットを見る</summary>

<p align="center">
  <img src="screenshots/en/assistants.webp" width="180" alt="アシスタントの管理">
  <img src="screenshots/en/resources.webp" width="180" alt="リソースとツール">
  <img src="screenshots/en/automation.webp" width="180" alt="自動化">
  <img src="screenshots/en/settings.webp" width="180" alt="設定">
</p>
<p align="center">公式サイトで原寸画像を見る<br>
  <a href="https://museai.ltd/assets/screenshots/en/assistants.webp">アシスタントの管理</a> · <a href="https://museai.ltd/assets/screenshots/en/resources.webp">リソースとツール</a> · <a href="https://museai.ltd/assets/screenshots/en/automation.webp">自動化</a> · <a href="https://museai.ltd/assets/screenshots/en/settings.webp">設定</a>
</p>

</details>

---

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

成都の個人開発者が保守しています。連絡先 WeChat：`QingTian07707`。

---

## ライセンス

**GNU General Public License v3**（GPL v3）。詳細は [LICENSE](LICENSE) と [NOTICE](NOTICE) をご覧ください。
