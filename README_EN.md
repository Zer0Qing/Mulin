<h1 align="center">Mulin</h1>
<p align="center">Use your choice of AI models on Android. Bring assistants into a group chat, ask questions about your documents, or schedule tasks on your phone.</p>

<p align="center">
  <strong><a href="https://github.com/Zer0Qing/Mulin/releases/latest">Download APK</a></strong> · Android 8.0+
</p>

<p align="center">
  <a href="README.md">中文</a> · <b>English</b> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <img src="screenshots/en/chat.webp" width="124" alt="Chat with an assistant">
  <img src="screenshots/en/group-chat.webp" width="124" alt="Group chat with assistants">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/chat.webp">Chat with an assistant</a> · <a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">Group chat with assistants</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="assets/readme/apk-downloads.png" width="16" height="16" alt=""> <strong>29,407 APK downloads</strong></a><br>
  Total APK file downloads from stable GitHub Releases as of 2026-12-13.
</p>

<p align="center">
  <a href="#features">Features</a> · <a href="#download-and-install">Download and install</a> · <a href="#quick-start">Quick start</a> · <a href="#data-and-connections">Data and connections</a> · <a href="#contributing">Contributing</a>
</p>

## Features

### Chat with one assistant or a group

Choose a model and role for each assistant, then chat one-on-one or bring several into the same group. Hold a message to select text or double-tap it for actions. You can also send images, files, and voice messages when configured.

<p align="center">
  <img src="screenshots/en/assistants.webp" width="152" alt="Assistant management">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/assistants.webp">Assistant management</a>
</p>

### Find answers in your own documents

Import documents into a knowledge base, search them from chat, and open the sources cited in a reply. New knowledge bases support offline keyword search by default. Turn on long-term memory if you want an assistant to remember information you use repeatedly.

<p align="center">
  <img src="screenshots/en/knowledge.webp" width="152" alt="Knowledge base">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">Knowledge base</a>
</p>

### Schedule reminders and phone tasks

Assign reminders or scheduled tasks to an assistant and return to the original conversation from the inbox. Add web search, MCP tools, skills, or plugins as needed. With permission, an assistant can also operate your phone.

<p align="center">
  <img src="screenshots/en/automation.webp" width="124" alt="Automation">
  <img src="screenshots/en/resources.webp" width="124" alt="Resources and tools">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/automation.webp">Automation</a> · <a href="https://museai.ltd/assets/screenshots/en/resources.webp">Resources and tools</a>
</p>

### Keep and back up your conversations

Mulin requires no app account. Chats, memory, and knowledge bases are stored on your phone by default. You can change the home layout and appearance or back up your data and move it to another device.

<p align="center">
  <img src="screenshots/en/home.webp" width="124" alt="Chats home">
  <img src="screenshots/en/settings.webp" width="124" alt="Settings">
  <br>
  <a href="https://museai.ltd/assets/screenshots/en/home.webp">Chats home</a> · <a href="https://museai.ltd/assets/screenshots/en/settings.webp">Settings</a>
</p>

## Download and install

The latest public release is **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)**, for **Android 8.0 (API 26) or later**.

| Your device | APK to choose |
| --- | --- |
| Most Android phones | [`arm64-v8a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_arm64-v8a.apk) |
| Older 32-bit ARM devices | [`armeabi-v7a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_armeabi-v7a.apk) |
| Unsure, or using an x86/x86_64 emulator | [`universal`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_universal.apk) (larger download) |

- [GitHub Releases](https://github.com/Zer0Qing/Mulin/releases/latest)
- [Official download page](https://museai.ltd/download/)

Use either official source above. To upgrade, install an APK signed with the same key over your existing release. Back up your local data first.

## Quick start

1. **Connect a model.** Follow the initial setup or return to **Settings** and open the model provider settings later. Try the app’s free model option or add DeepSeek, Qwen, OpenAI, Anthropic, Gemini or a compatible endpoint. Enter an API key if your provider requires it, test the connection and fetch the model list.
2. **Send your first message.** Pick a chat model and start a conversation.

## Data and connections

Model requests go directly to the provider you choose. Relevant messages, document excerpts, and attachments may be included. Your provider sets quotas and fees. For a self-hosted endpoint, make sure your phone can reach it.

Web search, cloud backup, and messaging channels are optional. The services you configure handle the data they receive. Device actions and scripts require the appropriate permissions or runtime.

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
