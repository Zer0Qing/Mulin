<p align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin、端末内保存を基本とする Android 向け AI アシスタント">
</p>

<p align="center">端末内保存を基本とする Android 向けのオープンソース AI アシスタント</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <b>日本語</b> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/latest"><img src="https://img.shields.io/github/v/release/Zer0Qing/Mulin?style=flat-square&amp;label=release" alt="最新の公開リリース"></a>
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="https://img.shields.io/github/downloads/Zer0Qing/Mulin/total?style=flat-square" alt="GitHub リリースの添付ファイルのダウンロード数"></a>
  <a href="https://github.com/Zer0Qing/Mulin"><img src="https://img.shields.io/github/stars/Zer0Qing/Mulin?style=flat-square" alt="GitHub のスター"></a>
  <a href="LICENSE"><img src="assets/readme/badges/license-gplv3-v1.png" width="80" height="20" alt="GPLv3 ライセンス"></a>
  <img src="assets/readme/badges/android-8.0-plus-v1.png" width="78" height="20" alt="Android 8.0 以降">
  <img src="assets/readme/badges/kotlin-2.4.0.png" width="70" height="20" alt="Kotlin 2.4.0">
</p>
<p align="center">
  <a href="art/support/qq-group.jpg"><img src="assets/readme/badges/qq-group-v1.png" width="157" height="28" alt="QQ グループ 905451314 の QR コード"></a>
  <a href="https://museai.ltd"><img src="assets/readme/badges/website-v1.png" width="153" height="28" alt="Mulin 公式サイト"></a>
  <a href="https://museai.ltd/download/"><img src="assets/readme/badges/download-apk-v1.png" width="121" height="28" alt="公式サイトから APK をダウンロード"></a>
</p>

<p align="center">
  <a href="#mulin-とは">Mulin とは</a> ·
  <a href="#機能の詳細">機能の詳細</a> ·
  <a href="#スクリーンショット">スクリーンショット</a> ·
  <a href="#ダウンロードとインストール">ダウンロードとインストール</a> ·
  <a href="#クイックスタート">クイックスタート</a> ·
  <a href="#ソースからビルド">ソースからビルド</a> ·
  <a href="#コントリビュート">コントリビュート</a>
</p>

---

## Mulin とは

Mulin は、端末内保存を基本とする Android 向け AI アシスタントです。ひとりのアシスタントと会話したり、複数のアシスタントと資料を調べたり、あとで対応する作業を任せたりできます。

アプリのアカウント登録は不要です。会話、記憶、ナレッジベースは既定で端末に保存されます。使いたいモデル提供元を設定でき、対応するオフラインモデルはリソースセンターから入手できます。

- **前の話題を続ける。** アシスタントの記憶を確認し、元のメッセージに戻って内容を修正・削除できます。
- **資料を一緒に読む。** ファイルをナレッジベースに取り込み、出典つきで回答させたり、グループで分担して確認させたりできます。
- **あとで行う作業を任せる。** 定時タスクの実行履歴から結果を確認し、受信箱から元の会話やタスクを開けます。
- **会話に成果を残す。** 数式、図、対話型カードを返信に表示できます。たとえばイベントの手引きから、出典つきのチェックリストと進み具合を保存できる復習カードを作れます。

[GitHub でリリース一覧を見る](https://github.com/Zer0Qing/Mulin/releases) · バッジには、GitHub の公開リリースに添付されたすべてのファイルの累計ダウンロード数が表示されます。

---

## 機能の詳細

- **長期記憶。** たとえば「子ども向けの展示ラベルでは専門用語を控えて」。別の展示の話でも同じ好みを参照できます。記憶の詳細から修正や固定の解除ができます。
- **自動化。** たとえば毎週金曜に、ナレッジベースの閲覧を許可したアシスタントがイベントの手引きを確認し、翌週に必要な備品を抜き出してチェックリストにまとめます。結果は実行履歴で確認できます。

<details>
<summary><b>チャットと閲覧</b> · ホーム、回答の分岐、対話型カード、メディア</summary>

- **ホームと日次ブリーフィング。** 会話・アシスタント・グループのタブを切り替えるか、ドロワーで作業スペース、タスク、受信箱を開きます。以前のブリーフィングは元のアシスタントと話を続けられます。
- **メッセージと回答の分岐。** 長押しで文字を選択し、ダブルタップで操作を開けます。以前の質問を編集したり回答を切り替えたりすると、選んだ分岐から会話が続きます。送信待ちのメッセージは並べ替え、送信、取り消しができます。
- **閲覧とカード。** 長文は全画面で読めます。コードの強調表示、KaTeX、Mermaid に対応し、HTML や SVG のカード内で進捗の保存や追加の質問ができます。
- **画像、音声、モデル。** ＋メニューから撮影やファイル選択ができます。音声は長押しで録音し、離すと送信、上にスライドするとキャンセルできます。会話、タイトル、要約、記憶、画像理解、音声のモデルは用途別に設定できます。
- **作業スペースと制作。** 画像や動画の下書きを保存できます。フローチャートは Mermaid や SVG に、編集したスライドは PPTX に書き出せます。

</details>

<details>
<summary><b>記憶とナレッジベース</b> · 出典、一括取り込み、オフライン検索、フォローアップ</summary>

- **記憶の作り方。** 長期記憶を有効にすると、会話から事実、好み、関係を取り出せます。長い会話は継続的に要約され、記憶を整理すると重複をまとめられます。事実の手動追加にも対応します。
- **大事な情報を残す。** 保存した事実を編集・削除したり、重要度を変えたり、固定したりできます。明示的に覚えてほしいと伝えた内容は、許可されたアシスタントが固定できます。詳細から元のメッセージ、変更、関連する記憶を確認できます。
- **呼び出し方。** 次の会話では質問に関係する事実を探し、使える文脈の範囲で固定した記憶、整理済みの情報、会話の要約を使います。記憶の画面から検索、スペースの切り替え、手動更新ができます。
- **範囲と設定。** 事実はアシスタントと選択したスペースごとに整理され、個人プロフィールは別に管理されます。長期記憶と会話の呼び出しは設定から切り替え、参照量も調整できます。記憶は既定で端末内に保存されます。外部モデルを使う場合、関連する抜粋がリクエストに含まれることがあります。
- **取り込みと検索。** ファイルをまとめて取り込み、失敗した項目だけやり直せます。新規のナレッジベースはオフラインのキーワード検索に対応します。埋め込みモデルを設定して混合検索を使ったり、`@文書` で対象を指定したりできます。
- **引用から原文へ。** 引用は選んだ回答に対応し、PDF のページ、文書の段落、スライド、表計算のセルを開けます。テーマに関連づけた資料から、出典つきの要約や復習カードを作れます。
- **フォローアップ。** 日時の手がかりがある事柄を記録し、通知を控える時間帯や有効期限を守ってリマインダーを送れます。

</details>

<details>
<summary><b>自動化と端末操作</b> · 定時タスク、実行環境、仮想画面、自分のホスト</summary>

ドロワーの「スケジュールされたタスク」でタスクを作成し、資料の閲覧を許可したアシスタントを選び、手順を入力して毎週の実行を設定します。

- **起動する条件。** 定時タスクは一度だけ、繰り返し、または手動で実行できます。担当を指定して次回の時刻を確認できます。一部のルーチンは設定済みの時刻やイベントでも起動します。フォローアップの通知を控える時間帯や期限は別に指定できます。
- **実行できる範囲。** 現在のタスクと入口で有効かつ許可されたツールだけを使います。作業スペースのファイル、チャネル、端末へのアクセスは必要に応じて設定します。承認が必要な操作は確認を待ち、対応する仮想画面では手動操作に切り替えられます。
- **確認と停止。** 予定時刻、実行結果、失敗や結果が不明な記録を確認できます。受信箱から元のタスクや会話に戻れます。スケジュールを停止すると次回以降の起動を止められます。すでに外部へ送った操作は接続先で確認してください。
- **実行に影響する条件。** Android のバックグラウンド設定、省電力、通知権限、ネットワーク、モデル、端末の準備状況によって実行や通知が変わります。結果は実行履歴で確認してください。
- **スクリプトとオフラインリソース。** Ubuntu 実行環境を追加して Node.js や Python を使えます。オフラインのテキストモデルや文字起こし用リソースも管理できます。
- **自分の機器に接続。** 自分の Linux ホストに接続できます。対応するペアリング済み PC で ACP タスクを続けたり、互換性のある A2A 接続先に作業を委任して元の会話で成果物を受け取ったりできます。

</details>

<details>
<summary><b>複数のアシスタント、グループ、チャネル、プラグイン</b> · 分担、受信箱、拡張機能</summary>

- **作業の分担。** アシスタントごとにモデル、役割、記憶、ツールを設定できます。`@` で依頼したり、同じグループに集めたりできます。メンバーごとに結果を確認し、個別に再試行できます。
- **メッセージチャネル。** WeChat、QQ、Feishu、Telegram、DingTalk を接続できます。チャネルとメッセージはアシスタントごとに管理し、受信箱から元の会話を開けます。
- **ツールの拡張。** MCP、スキル、プラグインを同じ画面で管理できます。追加時は必要な権限を確認でき、記録した端末操作はスキルにまとめられます。

</details>

<details>
<summary><b>外観、バックアップ、プライバシー</b> · ホーム、表示、復元前の確認、権限</summary>

- **外観。** タブとドロワーを切り替え、テーマ、フォント、吹き出し、アイコンを調整できます。デスクトップペットにショートカットを割り当てることもできます。
- **復元前に確認。** 暗号化したローカルバックアップの書き出しや、WebDAV・S3 の設定ができます。復元前に会話を検索したり、対応する履歴を取り込んだりできます。
- **共有する内容と権限。** API キーは Android Keystore で保護されます。送信前のマスキングを有効にでき、都市と健康サマリーの利用は個別に許可できます。

</details>

---

## スクリーンショット

サンプルデータを使ったエミュレーターの画面です。各キャプションから公式サイトの原寸画像を開けます。 [Mulin の公式サイトを開く](https://museai.ltd)

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/en/home.jpg" width="176" alt="チャットのホーム"><br><a href="https://museai.ltd/assets/screenshots/en/home.webp">チャットのホーム</a></td>
    <td align="center"><img src="screenshots/readme/en/chat.jpg" width="176" alt="アシスタントとのチャット"><br><a href="https://museai.ltd/assets/screenshots/en/chat.webp">アシスタントとのチャット</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/en/group-chat.jpg" width="176" alt="複数のアシスタントとのグループチャット"><br><a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">複数のアシスタントとのグループチャット</a></td>
    <td align="center"><img src="screenshots/readme/en/knowledge.jpg" width="176" alt="ナレッジベース"><br><a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">ナレッジベース</a></td>
  </tr>
</table>

<details>
<summary>その他のスクリーンショットを見る</summary>

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/en/assistants.jpg" width="176" alt="アシスタントの管理"><br><a href="https://museai.ltd/assets/screenshots/en/assistants.webp">アシスタントの管理</a></td>
    <td align="center"><img src="screenshots/readme/en/resources.jpg" width="176" alt="リソースとツール"><br><a href="https://museai.ltd/assets/screenshots/en/resources.webp">リソースとツール</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/en/automation.jpg" width="176" alt="自動化"><br><a href="https://museai.ltd/assets/screenshots/en/automation.webp">自動化</a></td>
    <td align="center"><img src="screenshots/readme/en/settings.jpg" width="176" alt="設定"><br><a href="https://museai.ltd/assets/screenshots/en/settings.webp">設定</a></td>
  </tr>
</table>

</details>

---

## ダウンロードとインストール

Android 8.0（API 26）以降が必要です。GitHub の最新リリースの Assets で端末に合う APK を選ぶか、公式サイトから入手してください。

| 端末 | 選ぶ APK | 補足 |
| --- | --- | --- |
| 最近の Android スマートフォン | `arm64-v8a` | 多くの 64 ビット ARM 端末向け |
| 古い 32 ビット ARM 端末 | `armeabi-v7a` | 32 ビット ARM 専用 |
| アーキテクチャが不明、または x86/x86_64 エミュレーターを利用 | `universal` | 複数のアーキテクチャを含むため容量が大きめ |

- [GitHub の最新リリース](https://github.com/Zer0Qing/Mulin/releases/latest)
- [公式ダウンロードページ](https://museai.ltd/download/)

更新前にローカルデータをバックアップし、現在のアプリと同じ署名の APK を上書きインストールしてください。

---

## クイックスタート

1. **モデルに接続する。** 初回設定か「モデルとプロバイダー」の設定でサービスを追加します。必要な場合は API キーを入力し、接続をテストしてモデル一覧を更新します。
2. **ホームのレイアウトを選ぶ。** 外観設定でタブまたはドロワーを選びます。よく使うアシスタント、会話、グループを探せます。
3. **メッセージを送る。** まず会話で質問するか、アシスタントのグループを作る、または資料をナレッジベースに取り込みます。
4. **必要に応じてツールを有効にする。** 端末操作、スクリプト、オフライン文字起こしに必要な権限やリソースを設定します。

> アプリの設定からも使い方を確認できます。

---

## 端末内のデータと外部接続

| | 端末内での処理 | 外部サービスに接続する場面 |
| --- | --- | --- |
| 会話、記憶、ナレッジベース | 既定で端末に保存 | 選んだモデルへのリクエストには会話、抜粋、添付ファイルなどが含まれることがあります |
| 検索とファイル | 新しいナレッジベースはオフラインのキーワード検索に対応 | クラウド埋め込みやウェブ検索は設定したサービスを利用します |
| タスクとバックアップ | タスクの処理結果を確認し、ローカルバックアップを書き出せます | メッセージチャネル、ペアリング済み機器、クラウドバックアップは設定後に接続します |

---

## 技術スタックとモジュール

| 領域 | 技術 |
|---|---|
| 言語 / UI | Kotlin · Jetpack Compose · Material 3 |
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

JDK 21、Android SDK Platform 36、プロジェクトで指定された NDK と CMake が必要です。

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

署名つきリリースのビルドには `keystore.properties` の設定とバージョン指定が必要です。

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<number>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## コントリビュート

不具合の報告やプラグイン、翻訳への参加を歓迎します。PR を送る前に、貢献ガイドを読み、関連するチェックとテストを実行してください。

- [コントリビュートガイド](CONTRIBUTING.md) · [セキュリティポリシー](SECURITY.md) · [プラグイン開発ドキュメント](docs/plugin/)

---

## サポートと連絡先

Mulin は個人で開発・保守する無料のオープンソースアプリです。使い方や感想はグループや GitHub のディスカッションで共有できます。支援は任意です。

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="WeChat Pay">
  <img src="art/support/alipay.jpg" width="180" alt="Alipay">
  <img src="art/support/wechat-group.jpg" width="180" alt="WeChat Group">
  <img src="art/support/qq-group.jpg" width="180" alt="QQ Group">
</p>

<p align="center">
  <a href="https://museai.ltd">公式サイト</a> · <a href="art/support/qq-group.jpg">QQ グループの QR コード</a> · <a href="https://github.com/Zer0Qing/Mulin/discussions">GitHub のディスカッション</a> · <a href="assets/readme/social-preview.png">共有用画像</a>
</p>

---

## ライセンス

Mulin は GNU General Public License バージョン 3 以降で公開されています。 [LICENSE](LICENSE) · [NOTICE](NOTICE)
