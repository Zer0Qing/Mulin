<p align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin">
</p>

<p align="center">An open-source, local-first AI assistant for Android</p>

<p align="center">
  <a href="README.md">中文</a> · <b>English</b> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/latest"><img src="assets/readme/badges/release-v2.8.0.png" width="83" height="20" alt="Release v2.8.0"></a>
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="https://img.shields.io/github/downloads/Zer0Qing/Mulin/total?style=flat-square" alt="GitHub release asset downloads"></a>
  <a href="https://github.com/Zer0Qing/Mulin"><img src="assets/readme/badges/stars-2026-12-13-116.png" width="59" height="20" alt="116 GitHub stars"></a>
  <a href="LICENSE"><img src="assets/readme/badges/license-gplv3-v1.png" width="80" height="20" alt="GPLv3 license"></a>
  <img src="assets/readme/badges/android-8.0-plus-v1.png" width="78" height="20" alt="Android 8.0 or later">
  <img src="assets/readme/badges/kotlin-2.4.0.png" width="70" height="20" alt="Kotlin 2.4.0">
</p>
<p align="center">
  <a href="art/support/qq-group.jpg"><img src="assets/readme/badges/qq-group-v1.png" width="157" height="28" alt="QQ group 905451314 QR code"></a>
  <a href="https://museai.ltd"><img src="assets/readme/badges/website-v1.png" width="153" height="28" alt="Mulin website"></a>
  <a href="https://museai.ltd/download/"><img src="assets/readme/badges/download-apk-v1.png" width="121" height="28" alt="Download APK from the official site"></a>
</p>

<p align="center">
  <a href="#what-is-mulin">What is Mulin</a> ·
  <a href="#feature-details">Feature details</a> ·
  <a href="#download-and-install">Download and install</a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#data-and-connections">Data and connections</a> ·
  <a href="#screenshots">Screenshots</a> ·
  <a href="#build-from-source">Build from Source</a> ·
  <a href="#contributing">Contributing</a>
</p>

---

## What is Mulin

Use your choice of models on Android to chat with several assistants, work with your documents, or schedule tasks on your phone. Mulin requires no app account and stores chats, memory, and knowledge bases on your device by default.

## Feature details

### Chat with one assistant or a group

Choose a model and role for each assistant, then chat one-on-one or bring several into the same group. Hold a message to select text or double-tap it for actions. You can also send images, files, and voice messages when configured.

In a group chat, try “Have one assistant write instructions for folding a paper boat and another turn them into a museum label for children.”

<details>
<summary>Reading, interactive cards, and media</summary>

- Read long replies full screen. Chat supports syntax highlighting, KaTeX, Mermaid, and spacing for mixed scripts. When you switch between answers, your next message follows the answer you chose.
- HTML and SVG cards can save progress and ask an assistant questions in the background. Try asking for flip cards for paper-craft terms that remember where you left off.
- Choose separate models for chat, titles, conversation summaries, or memory. Configure image understanding, voice input, and text-to-speech as needed, or work with PDF, DOCX, EPUB, and offline OCR.

</details>

<details>
<summary>Assistant teams and messaging channels</summary>

- Give each assistant its own model, role, memory, and tools. Mention another assistant with `@` in a chat, or share material and divide up work in a group.
- Connect WeChat, QQ, Feishu, Telegram, or DingTalk. Channel settings are per assistant, and contacts keep separate conversation histories.

</details>

### Find answers in your own documents

Import documents into a knowledge base, search them from chat, and open the sources cited in a reply. New knowledge bases support offline keyword search by default. Turn on long-term memory if you want an assistant to remember information you use repeatedly.

After importing an event guide, ask “What should I prepare in advance? Make a checklist and cite the relevant parts of the PDF.”

<details>
<summary>Long-term memory and document search</summary>

- An assistant can extract facts, summarize conversations, and organize memories. Open a memory to see its source message and revision history.
- The About You profile is stored separately on your device and has its own switch.
- New libraries default to offline keyword search. You can set up hybrid semantic and keyword search, scope a query with `@document`, and open sources cited in replies.

</details>

### Schedule reminders and phone tasks

Assign reminders or scheduled tasks to an assistant and return to the original conversation from the inbox. Add web search, MCP tools, skills, or plugins as needed. With permission, an assistant can also operate your phone.

Try “Remind me to check the event supplies at 5 p.m. on Friday.” Open scheduled tasks to see the next run and its history.

<details>
<summary>Reminders, extensions, and local runtimes</summary>

- Schedule reminders or proactive messages and set quiet hours as needed.
- Manage MCP, skills, and plugins under Tools and Plugins. Import `.skill.json` files, record steps as reusable skills, and grant permissions required by each extension.
- Set up Accessibility, Shizuku, Root, or Termux as needed. Run Node.js and Python in an optional Ubuntu runtime, or run screen tasks on a virtual display.
- Download a text model or speech resources in the local resource center to try a model offline or transcribe a recording on your phone.
- Connect your own Linux compute node over SSH. Device and remote actions require the appropriate access and may prompt for approval.

</details>

### Keep and back up your conversations

Mulin requires no app account. Chats, memory, and knowledge bases are stored on your phone by default. You can change the home layout and appearance or back up your data and move it to another device.

When moving phones, export an encrypted backup. On the new phone, preview the chats before restoring.

<details>
<summary>Home layouts, backups, and migration</summary>

- Switch between the tabbed home and drawer, or adjust your theme, chat bubbles, and dynamic colors.
- Export an encrypted local backup, configure a WebDAV or S3 cloud backup, or import supported chat history.
- API keys are protected with Android Keystore. You can enable masking for sensitive information before sending a request. See Data and connections for what gets sent.

</details>

## Download and install

The latest public release is **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)**, for **Android 8.0 (API 26) or later**.

| Your device | APK to choose |
| --- | --- |
| Most Android phones | [`arm64-v8a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_arm64-v8a.apk) |
| Older 32-bit ARM devices | [`armeabi-v7a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_armeabi-v7a.apk) |
| Unsure, or using an x86/x86_64 emulator | [`universal`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_universal.apk) (larger download) |

- [GitHub Releases](https://github.com/Zer0Qing/Mulin/releases/latest)
- [Official download page](https://museai.ltd/download/)

[Browse releases on GitHub](https://github.com/Zer0Qing/Mulin/releases) · The badge counts downloads of all files attached to public GitHub releases.

Use either official source above. To upgrade, install an APK signed with the same key over your existing release. Back up your local data first.

## Quick start

1. **Connect a model.** Follow the initial setup or return to **Settings** and open the model provider settings later. Try the app’s free model option or add DeepSeek, Qwen, OpenAI, Anthropic, Gemini or a compatible endpoint. Enter an API key if your provider requires it, test the connection and fetch the model list.
2. **Send your first message.** Pick a chat model and start a conversation.

## Data and connections

Model requests go directly to the provider you choose. Relevant messages, document excerpts, and attachments may be included. Your provider sets quotas and fees. For a self-hosted endpoint, make sure your phone can reach it.

Web search, cloud backup, and messaging channels are optional. The services you configure handle the data they receive. Device actions and scripts require the appropriate permissions or runtime.

## Screenshots

These emulator screenshots use sample data. Open any caption to see the full-size screenshot on the official site.

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/en/home.webp" width="176" alt="Chats home"><br><a href="https://museai.ltd/assets/screenshots/en/home.webp">Chats home</a></td>
    <td align="center"><img src="screenshots/en/chat.webp" width="176" alt="Chat with an assistant"><br><a href="https://museai.ltd/assets/screenshots/en/chat.webp">Chat with an assistant</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/en/group-chat.webp" width="176" alt="Group chat with assistants"><br><a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">Group chat with assistants</a></td>
    <td align="center"><img src="screenshots/en/knowledge.webp" width="176" alt="Knowledge base"><br><a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">Knowledge base</a></td>
  </tr>
</table>

<details>
<summary>Show more screenshots</summary>

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/en/assistants.webp" width="176" alt="Assistant management"><br><a href="https://museai.ltd/assets/screenshots/en/assistants.webp">Assistant management</a></td>
    <td align="center"><img src="screenshots/en/resources.webp" width="176" alt="Resources and tools"><br><a href="https://museai.ltd/assets/screenshots/en/resources.webp">Resources and tools</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/en/automation.webp" width="176" alt="Automation"><br><a href="https://museai.ltd/assets/screenshots/en/automation.webp">Automation</a></td>
    <td align="center"><img src="screenshots/en/settings.webp" width="176" alt="Settings"><br><a href="https://museai.ltd/assets/screenshots/en/settings.webp">Settings</a></td>
  </tr>
</table>

</details>

## Tech Stack & Modules

| Area | Stack |
|---|---|
| Language & UI | Kotlin 2.4 · Jetpack Compose · Material 3 |
| Architecture | MVVM + unidirectional data flow · Koin |
| Data & Search | Room (SQLite) · DataStore · ONNX Runtime · HNSW + FTS |
| Network & Remote | OkHttp · Ktor · JSch (SSH Compute Node tunnel) |
| Runtime & Parsing | `proot` Ubuntu runtime · PDFBox · ML Kit OCR · custom PTY/xterm |
| Quality Gates | detekt · ktlint · Android Lint · custom CI check scripts |

```text
:app                        Main app (UI, sessions, tool orchestration, channels, compute node, settings)
:ai                         Model provider layer (OpenAI / Anthropic / Gemini streaming & tools)
:memory                     Memory engine (facts, summaries, compilation, Dream)
:conversation-core          Shared conversation state & message contracts
:material3                  Dynamic color & custom theme extensions
:miniphone                  Standalone mini-phone sandbox module
:accessibility(+provider)   Accessibility service & separate-process keep-alive provider
:virtual-display-*          Virtual display protocol & server
:common                     Logging, result wrappers, write gates & utilities
```

---

## Build from Source

Requires **JDK 21** and **Android SDK** (Platform 36, Build-Tools 36.0.0).

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

# Debug build
./gradlew :app:assembleDebug

# Install to connected device
./gradlew :app:installDebug
```

Release builds require explicit version flags and `keystore.properties` at the repo root:

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<number>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## Contributing

Issues, PRs, plugins, and translations are welcome:

- [Contributing Guide](CONTRIBUTING.md) · [Security Policy](SECURITY.md) · [Plugin Docs](docs/plugin/)
- Please run the check scripts under `ci/script/` and unit tests before opening a PR.

---

## Support & Contact

Mulin is built and maintained independently, free and open-source with no paywalls or accounts. If you find it useful, voluntary support is appreciated:

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="WeChat Pay">
  <img src="art/support/alipay.jpg" width="180" alt="Alipay">
  <img src="art/support/wechat-group.jpg" width="180" alt="WeChat Group">
  <img src="art/support/qq-group.jpg" width="180" alt="QQ Group">
</p>

<p align="center">
  <a href="https://museai.ltd">Website</a> · <a href="art/support/qq-group.jpg">QQ group QR code</a>
</p>

Built by an independent developer in Chengdu (Android / Kotlin & agent tooling). Contact on WeChat: `QingTian07707`.

---

## License

Licensed under the **GNU General Public License v3** (GPL v3). See [LICENSE](LICENSE) and [NOTICE](NOTICE).
