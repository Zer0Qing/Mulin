<h1 align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin">
</h1>
<p align="center">An open-source personal AI assistant for Android</p>

<p align="center">
  <a href="README.md">中文</a> · <b>English</b> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0">Mulin v2.8.0</a> · <a href="https://museai.ltd/download/">Download APK</a> · Android 8.0+ · <a href="LICENSE">GPLv3</a><br>
  <a href="https://museai.ltd">Website</a> · <a href="https://qm.qq.com/q/905451314">QQ Group 905451314</a>
</p>

<p align="center">
  <a href="#what-is-mulin">What is Mulin</a> ·
  <a href="#download">Download</a> ·
  <a href="#quick-start">Quick Start</a> ·
  <a href="#how-connections-work">Connections</a> ·
  <a href="#features">Features</a> ·
  <a href="#screenshots">Screenshots</a> ·
  <a href="#build-from-source">Build from Source</a> ·
  <a href="#contributing">Contributing</a>
</p>

---

## What is Mulin

**Mulin (formerly Muse)** brings the AI models you choose to your Android phone. You can chat, work with documents, or give an assistant permission to help with tasks on your device. The app requires no account, and conversations, memory and the knowledge base stay on your phone by default.

- **Chat and memory.** Set up assistants with their own models and roles, enable long-term memory when you need it, and search your knowledge base from a conversation.
- **Groups and follow-ups.** Let several assistants discuss a topic in one group chat, or schedule reminders and tasks whose results you can find in the original conversation.
- **Tools and automation.** Search the web, work with files you authorize, and create interactive cards in chat. Add MCP tools, skills or plugins, and grant device permissions when you want an assistant to operate your phone.

---

## Download

The latest public release is **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)**, for **Android 8.0 (API 26) or later**.

Long-press a message to select and copy text, or double-tap for more actions. Knowledge citations show the sources the assistant consulted and used for that reply.

| Your device | APK to choose |
| --- | --- |
| Most Android phones | `arm64-v8a` |
| Older 32-bit ARM devices | `armeabi-v7a` |
| Unsure, or using an x86/x86_64 emulator | `universal` (larger download) |

- [GitHub Releases](https://github.com/Zer0Qing/Mulin/releases/latest)
- [Official download page](https://museai.ltd/download/)

Use either official source above. To upgrade, install an APK signed with the same key over your existing release. Back up your local data first.

---

## Quick Start

1. **Connect a model.** Follow the initial setup or return to **Settings** and open the model provider settings later. Try the app’s free model option or add DeepSeek, Qwen, OpenAI, Anthropic, Gemini or a compatible endpoint. Enter an API key if your provider requires it, test the connection and fetch the model list.
2. **Send your first message.** Pick a chat model and start a conversation. You can change the home layout later in Appearance settings.
3. **Enable tools when needed.** Text chat needs no device automation permissions. Follow the app’s setup prompts when you want to automate screen actions or run scripts.

---

## How connections work

- **Model requests.** Mulin sends messages and the context needed for a reply from your phone to the model endpoint you select. A cloud provider processes those requests and sets its own limits and charges. Your phone needs network access to any self-hosted endpoint you use.
- **Local data.** Chat history, memory and the knowledge base are stored on your phone by default. With memory, knowledge retrieval or attachments enabled, relevant content can be included in model requests. Optional searches, cloud backups and messaging integrations send the corresponding data to the configured service.
- **Optional integrations.** MCP connects assistants to external tools. The Connection Service handles messaging callbacks and A2A connections with credentials configured as needed. For remote execution, you can connect your own Linux compute node over SSH.

---

## Features

<details>
<summary><b>Chat & Reading</b> — dual home layouts, typography, interactive cards, voice & vision</summary>

- **Two home layouts**: Classic 3-Tab (Agent / Chat / Group Chat) or Minimal Drawer (chat-first canvas with a slide-out sidebar).
- **Resilient streaming**: SSE streaming with stop/resume, automatic non-streaming fallback on empty streams, and configurable thinking budgets (`OFF` to `XHIGH`).
- **Clean typography & reader**: automatic spacing between CJK text, Latin words, numbers, and inline code (without breaking URLs or `$...$` math), syntax highlighting for 20+ languages, KaTeX, Mermaid, and a full-screen long-text artifact reader.
- **Silent interactive cards**: HTML/SVG cards can query the assistant silently in the background (`window.muse.ask` / `saveState`) for multi-turn games or tools without cluttering the chat timeline.
- **Multi-model routing & vision assist**: separate models for chat, titles, compression, and memory; automatic 8-part visual description when sending images to text-only models.
- **Search, voice & files**: configurable web search (including custom JSON endpoints), per-session browser preview, streaming ASR, local/cloud TTS + voice cloning, and PDF / DOCX / EPUB / offline OCR parsing.

</details>

<details>
<summary><b>Memory & Knowledge Base</b> — four-tier memory, standalone profile shards, local RAG, proactive wake-ups</summary>

- **Four-tier memory**: conversation stream → fact extraction → rolling summaries → periodic/manual Dream organization (with rollback).
- **Standalone "About You" profile**: five personal domains (habits, health, interpersonal, work/study, preferences) stored in private local files outside the knowledge base, with an independent toggle.
- **Local RAG knowledge base**: hybrid vector + keyword retrieval, `@document` scoping, streaming indexing for large files, and fast batch deletion for large folders/bases.
- **Scheduled proactive messages**: reminders and check-ins triggered at exact minute offsets or timestamps, respecting quiet hours and user dismissal feedback.

</details>

<details>
<summary><b>Device Automation & Compute Node</b> — 180+ tools, proot runtime, virtual display, SSH Compute Node</summary>

- **Tiered toolset**: 180+ built-in tools (200+ with MCP, plugins, and skills), loaded on demand via `find_tools` to save context tokens.
- **Multiple execution channels**: separate-process Accessibility provider (survives app updates), Shizuku, Root, Termux, plus an on-demand `proot` Ubuntu rootfs for Node/Python without bloating the base APK.
- **Virtual display & GUI Agent**: run multi-step screen tasks on a hidden background display without taking over your phone.
- **Lightweight Linux Compute Node**: attach your own Linux machine over SSH for heavy tasks and live remote browser takeover.
- **Safety boundaries**: allowlisted `device_shell` verbs, four-tier tool permissions, risk-based approvals, workspace sandboxing, and OEM battery/background wake diagnostics.

</details>

<details>
<summary><b>Multi-Agent, Group Chats, Channels & Plugins</b> — WeChat / QQ / Feishu / Telegram / DingTalk</summary>

- **Multi-agent & `@` delegation**: per-assistant personas, models, memory scopes, and `@name` task delegation; multi-assistant group meetings with debate/rotation/host modes, voting, and shared docs.
- **Five chat platforms**: connect WeChat, QQ, Feishu, Telegram, and DingTalk, sharing one local persona while isolating per-contact history.
- **MCP, Skills & JS Plugins**: connect external MCP servers (OAuth/SSE), import `.skill.json` workflows, record UI steps into reusable skills, or extend tools, panels, and bubble skins via sandboxed JS plugins.

</details>

<details>
<summary><b>Appearance, Backup & Privacy</b> — themes, imports, local encryption</summary>

- **Customization**: 12 light/dark themes, 8 color-blind-friendly palettes, Android 12+ dynamic color, 179 custom icons ([muse-icons](https://github.com/Zer0Qing/muse-icons)), and 7 UI languages.
- **Backup & migration**: encrypted local export, WebDAV / S3 sync, and one-click import from ChatGPT, CherryStudio, Chatbox, RikkaHub, and Kelivo.
- **Privacy by default**: no sign-up, no analytics, Android Keystore encryption for secrets, and automatic PII masking before requests leave the device.

</details>

---

## Screenshots

Emulator screenshots with fictional sample data.

<p align="center">
  <img src="screenshots/en/home.webp" width="180" alt="Chats home">
  <img src="screenshots/en/chat.webp" width="180" alt="Chat with an assistant">
  <img src="screenshots/en/group-chat.webp" width="180" alt="Group chat with assistants">
  <img src="screenshots/en/knowledge.webp" width="180" alt="Knowledge base">
</p>
<p align="center">Open originals on the website<br>
  <a href="https://museai.ltd/assets/screenshots/en/home.webp">Chats home</a> · <a href="https://museai.ltd/assets/screenshots/en/chat.webp">Chat with an assistant</a> · <a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">Group chat with assistants</a> · <a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">Knowledge base</a>
</p>

<details>
<summary>Show more screenshots</summary>

<p align="center">
  <img src="screenshots/en/assistants.webp" width="180" alt="Assistant management">
  <img src="screenshots/en/resources.webp" width="180" alt="Resources and tools">
  <img src="screenshots/en/automation.webp" width="180" alt="Automation">
  <img src="screenshots/en/settings.webp" width="180" alt="Settings">
</p>
<p align="center">Open originals on the website<br>
  <a href="https://museai.ltd/assets/screenshots/en/assistants.webp">Assistant management</a> · <a href="https://museai.ltd/assets/screenshots/en/resources.webp">Resources and tools</a> · <a href="https://museai.ltd/assets/screenshots/en/automation.webp">Automation</a> · <a href="https://museai.ltd/assets/screenshots/en/settings.webp">Settings</a>
</p>

</details>

---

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

Built by an independent developer in Chengdu (Android / Kotlin & agent tooling). Contact on WeChat: `QingTian07707`.

---

## License

Licensed under the **GNU General Public License v3** (GPL v3). See [LICENSE](LICENSE) and [NOTICE](NOTICE).
