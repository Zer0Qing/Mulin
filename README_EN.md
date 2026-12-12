<p align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin, a local-first AI assistant for Android">
</p>

<p align="center">An open-source, local-first AI assistant for Android</p>

<p align="center">
  <a href="README.md">中文</a> · <b>English</b> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/latest"><img src="https://img.shields.io/github/v/release/Zer0Qing/Mulin?style=flat-square&amp;label=release" alt="Latest public release"></a>
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="https://img.shields.io/github/downloads/Zer0Qing/Mulin/total?style=flat-square" alt="GitHub release asset downloads"></a>
  <a href="https://github.com/Zer0Qing/Mulin"><img src="https://img.shields.io/github/stars/Zer0Qing/Mulin?style=flat-square" alt="GitHub stars"></a>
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
  <a href="#screenshots">Screenshots</a> ·
  <a href="#download-and-install">Download and install</a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#build-from-source">Build from Source</a> ·
  <a href="#contributing">Contributing</a>
</p>

---

## What is Mulin

Mulin is a local-first AI assistant for Android. Chat with one assistant or bring several together to read documents, discuss a question, or follow up on a task.

Mulin requires no app account. Chats, memory and knowledge bases stay on your device by default. Connect the model provider you prefer or download a supported offline model from the resource center.

- **Pick up a familiar conversation.** Review what an assistant remembers, trace it to the original message, and correct or remove it.
- **Read through your material together.** Import documents into a knowledge base, ask for sources, or have different assistants check the material in a group chat.
- **Hand off a task.** Review the run history for scheduled reminders. Open the original task or conversation from the inbox.
- **Keep the result in the conversation.** Replies can include formulas, diagrams and interactive cards. Try turning an event handbook into a sourced checklist and a study card that remembers your progress.

[Browse releases on GitHub](https://github.com/Zer0Qing/Mulin/releases) · The badge counts downloads of all files attached to public GitHub releases.

---

## Feature details

- **Long-term memory.** Try “Use plain language when writing labels for children.” An assistant can recall that preference for a new exhibit. Open the memory to correct or unpin it.
- **Automation.** Every Friday, have an assistant with access to your knowledge base read the event handbook, pull out the supplies needed next week and turn them into a checklist. Open the result in Run history.

<details>
<summary><b>Chat and reading</b> · Home, reply branches, interactive cards and media</summary>

- **Home and briefings.** Switch among conversation, assistant and group tabs, or use the drawer to find assistants, the workspace, tasks and the inbox. Open a past daily briefing and continue a topic with its original assistant.
- **Messages and branches.** Hold to select text or double-tap for message actions. Edit an earlier question or choose another reply to continue that branch. Reorder, send or remove queued messages.
- **Reading and cards.** Open long replies full screen with code highlighting, KaTeX and Mermaid. HTML or SVG cards can save progress and ask an assistant questions from within the card.
- **Images, speech and models.** Capture a photo or pick a file from the plus menu. Hold to speak, release to send or swipe up to cancel. Configure models for chats, titles, summaries, memory, images and speech.
- **Workspace and creative tools.** Keep image and video drafts. Export flowcharts as Mermaid or SVG, and edit a slide deck before exporting it as PPTX.

</details>

<details>
<summary><b>Memory and knowledge bases</b> · Sources, batch imports, offline search and follow-ups</summary>

- **How memories form.** With long-term memory enabled, Mulin can extract facts, preferences and relationships from conversations. Longer chats get rolling summaries, and memory organization can merge duplicates. You can also add a fact manually.
- **Keep the important parts.** Edit, delete, adjust the importance of or pin a saved fact. An authorized assistant can pin something you explicitly ask it to remember. Review the original message, changes and links from the memory you opened.
- **Recall.** A new turn looks for facts related to your question. It can include pinned items, organized memory and conversation summaries within the allotted context. From the memory page, search, switch spaces or run a manual update.
- **Scope and controls.** Facts are organized by assistant and selected space. Personal profiles are managed separately. Settings control long-term memory, conversation recall and how much memory is used. Memory is stored on your device by default. If you use an external model, relevant excerpts may be sent with its request.
- **Import and search.** Import files in batches and retry individual failures. New libraries support offline keyword search. Configure an embedding model for hybrid search and use `@document` to narrow a query.
- **Citations.** Citations belong to the selected reply. They can open a PDF page, document paragraph, slide or spreadsheet cell. Use material linked to a topic to create sourced briefings and study cards.
- **Follow-ups.** An assistant can track a time-sensitive matter and schedule a reminder that respects quiet hours and expiry.

</details>

<details>
<summary><b>Automation and device control</b> · Scheduled tasks, runtimes, virtual screens and your own host</summary>

From the drawer, open Scheduled tasks, create a task with an assistant that can read the material, enter the steps, and set it to repeat weekly.

- **When a task starts.** Run a scheduled task once, on a repeat schedule or manually. Assign an assistant and check the next run. Some assistant routines can also use configured time or event rules. Set quiet hours and expiry separately for follow-ups.
- **What it can do.** Tools need to be enabled and authorized for that task and entry point. Configure the relevant workspace files, channel or device access. Actions that require approval wait for it. You can take over supported virtual screen sessions.
- **Check or stop a task.** View scheduled times, actual runs, failures and uncertain results. Go back to the task or conversation from the inbox. Pause the schedule to stop future triggers. Check actions already sent to another service at their destination.
- **What affects delivery.** Android background and battery settings, notification permission, network access, model availability and device readiness affect execution or delivery. Check the run history for the outcome.
- **Scripts and offline resources.** Download the optional Ubuntu runtime for Node.js or Python. Manage offline text models and transcription resources from the resource center.
- **Your own devices.** Connect a Linux host you control. Supported paired computers can continue an ACP task. Compatible A2A peers can accept delegated work and return artifacts to the original conversation.

</details>

<details>
<summary><b>Assistants, groups, channels and plugins</b> · Teamwork, channel inbox and extensions</summary>

- **Divide up work.** Give assistants separate models, roles, memory and tools. Delegate with `@` or bring them into a group. Open individual team results and retry a selected member.
- **Messaging channels.** Connect WeChat, QQ, Feishu, Telegram or DingTalk. Each assistant manages its own channels and messages. Open the source conversation from the inbox.
- **Tools and extensions.** Manage MCP, skills and plugins from Tools and Plugins. Review requested permissions when installing an extension. Recorded phone actions can be turned into a skill.

</details>

<details>
<summary><b>Appearance, backup and privacy</b> · Home layout, reading appearance, backup previews and permissions</summary>

- **Adjust your layout.** Switch between tabbed and drawer home, choose themes, fonts, bubbles and launcher icons, or assign shortcuts to the desktop pet.
- **Preview before restoring.** Export an encrypted local backup or configure WebDAV or S3. Search chats in a backup before restoring, or import supported chat histories.
- **Decide what to share.** Android Keystore protects API keys. You can enable masking before sending a request and grant city and health summary access independently.

</details>

---

## Screenshots

These emulator screenshots use sample data. Open any caption to see the full-size screenshot on the official site. [Open the Mulin website](https://museai.ltd)

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/en/home.jpg" width="176" alt="Chats home"><br><a href="https://museai.ltd/assets/screenshots/en/home.webp">Chats home</a></td>
    <td align="center"><img src="screenshots/readme/en/chat.jpg" width="176" alt="Chat with an assistant"><br><a href="https://museai.ltd/assets/screenshots/en/chat.webp">Chat with an assistant</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/en/group-chat.jpg" width="176" alt="Group chat with assistants"><br><a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">Group chat with assistants</a></td>
    <td align="center"><img src="screenshots/readme/en/knowledge.jpg" width="176" alt="Knowledge base"><br><a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">Knowledge base</a></td>
  </tr>
</table>

<details>
<summary>Show more screenshots</summary>

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/en/assistants.jpg" width="176" alt="Assistant management"><br><a href="https://museai.ltd/assets/screenshots/en/assistants.webp">Assistant management</a></td>
    <td align="center"><img src="screenshots/readme/en/resources.jpg" width="176" alt="Resources and tools"><br><a href="https://museai.ltd/assets/screenshots/en/resources.webp">Resources and tools</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/en/automation.jpg" width="176" alt="Automation"><br><a href="https://museai.ltd/assets/screenshots/en/automation.webp">Automation</a></td>
    <td align="center"><img src="screenshots/readme/en/settings.jpg" width="176" alt="Settings"><br><a href="https://museai.ltd/assets/screenshots/en/settings.webp">Settings</a></td>
  </tr>
</table>

</details>

---

## Download and install

Mulin requires Android 8.0 (API 26) or later. Choose an APK for your device from Assets on GitHub’s latest release page, or download it from the official site.

| Your device | APK to choose | Notes |
| --- | --- | --- |
| Most recent Android phones | `arm64-v8a` | For most 64-bit ARM phones |
| Older 32-bit ARM devices | `armeabi-v7a` | For 32-bit ARM only |
| Unsure, or using an x86/x86_64 emulator | `universal` | Includes several architectures and is larger |

- [Latest GitHub release](https://github.com/Zer0Qing/Mulin/releases/latest)
- [Official download page](https://museai.ltd/download/)

Back up your local data before upgrading, then install an APK signed with the same key as the installed app.

---

## Quick start

1. **Connect a model.** Add a provider during onboarding or from model and provider settings. Enter an API key if needed, test the connection and refresh the model list.
2. **Choose a home layout.** Pick tabbed home or the drawer in appearance settings. Use the layout to find your assistants, conversations and groups.
3. **Send a message.** Try a question in a regular chat, start an assistant group, or import a document into a knowledge base.
4. **Enable tools as needed.** Set up the relevant permission or download resources when you want device automation, scripts or offline transcription.

> You can also open the guide from Settings in the app.

---

## On-device data and external connections

| | On your device | When a service is used |
| --- | --- | --- |
| Chats, memory and knowledge bases | Stored on your device by default | Requests to the chosen model can include relevant messages, excerpts or attachments |
| Search and files | New knowledge bases support offline keyword search | Cloud embeddings and web search use the services you configure |
| Tasks and backups | Review task receipts and export local backups | Messaging channels, paired devices and cloud backups connect once configured |

---

## Tech Stack & Modules

| Area | Stack |
|---|---|
| Language & UI | Kotlin · Jetpack Compose · Material 3 |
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

JDK 21, Android SDK Platform 36, and the NDK and CMake versions configured in the project.

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

# Debug build
./gradlew :app:assembleDebug

# Install to connected device
./gradlew :app:installDebug
```

A signed release build requires `keystore.properties` and explicit version flags.

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<number>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## Contributing

Issues, plugins and translations are welcome. Read the contribution guide and run the relevant checks and tests before opening a PR.

- [Contributing Guide](CONTRIBUTING.md) · [Security Policy](SECURITY.md) · [Plugin Docs](docs/plugin/)

---

## Support & Contact

Mulin is independently maintained, open-source and free to use. Join a group or post in GitHub Discussions to compare notes. Support is voluntary.

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="WeChat Pay">
  <img src="art/support/alipay.jpg" width="180" alt="Alipay">
  <img src="art/support/wechat-group.jpg" width="180" alt="WeChat Group">
  <img src="art/support/qq-group.jpg" width="180" alt="QQ Group">
</p>

<p align="center">
  <a href="https://museai.ltd">Website</a> · <a href="art/support/qq-group.jpg">QQ group QR code</a> · <a href="https://github.com/Zer0Qing/Mulin/discussions">GitHub Discussions</a> · <a href="assets/readme/social-preview.png">Share image</a>
</p>

---

## License

Mulin is licensed under the GNU General Public License, version 3 or later. [LICENSE](LICENSE) · [NOTICE](NOTICE)
