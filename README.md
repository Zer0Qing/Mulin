<h1 align="center">
  <img src="assets/readme/banner.png" width="100%" alt="沐聆（Mulin）">
</h1>
<p align="center">在 Android 上使用你选的模型，保留自己的对话和记忆</p>

<p align="center">
  <b>中文</b> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0">Mulin v2.8.0</a> · <a href="https://museai.ltd/download/">官网下载 APK</a> · Android 8.0+ · <a href="LICENSE">GPLv3</a><br>
  <a href="https://museai.ltd">官网</a> · <a href="https://qm.qq.com/q/905451314">QQ群 905451314</a>
</p>

<p align="center">
  <a href="#认识沐聆">认识沐聆</a> ·
  <a href="#下载安装">下载安装</a> ·
  <a href="#快速开始">快速开始</a> ·
  <a href="#模型和外部服务怎么连接">连接原理</a> ·
  <a href="#功能细节">功能细节</a> ·
  <a href="#界面截图">界面截图</a> ·
  <a href="用户手册.md">用户手册</a> ·
  <a href="#参与贡献">参与贡献</a>
</p>

---

## 认识沐聆

<strong>沐聆（Mulin，原名 Muse）</strong>是一个开源的 Android 个人 AI 助手。你可以接入自己的模型，用它聊天、查资料，或在授权后让助手帮你处理手机上的任务。应用无需注册账号，对话、记忆和知识库默认保存在手机上。

- **聊天和记忆**。为不同助手选择模型和角色，按需启用长期记忆。把资料放进知识库后，可以在对话中检索引用。
- **群聊和跟进**。让多个助手在同一群聊里讨论，或设置提醒与定时任务，之后回到来源会话查看结果。
- **工具和自动化**。助手可以搜索网页、处理获准访问的文件，并生成互动卡片。按需扩展 MCP、技能和插件，或在授权后操作设备。

---

## 下载安装

最新公开版为 **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)**，支持 **Android 8.0（API 26）及以上**。

长按消息可以选段复制，双击打开更多操作。知识库引用会标出这条回复实际查阅并采用的资料。

| 你的设备 | 选择的 APK |
| --- | --- |
| 大多数 Android 手机 | `arm64-v8a` |
| 较旧的 32 位 ARM 设备 | `armeabi-v7a` |
| 不确定架构，或使用 x86/x86_64 模拟器 | `universal`（体积较大） |

- [GitHub Releases](https://github.com/Zer0Qing/Mulin/releases/latest)
- [官网下载安装包](https://museai.ltd/download/)

从上方任一官方入口下载。已有正式版时，安装同签名的新版 APK 即可覆盖升级，建议先备份本地数据。

---

## 快速开始

1. **连接模型**。按首启提示选择模型，或稍后到 **设置 → 模型与能力 → 供应商** 配置。可以试用应用提供的免费模型，也可以添加 DeepSeek、通义千问、OpenAI、Anthropic、Gemini 或自定义兼容接口。按供应商要求填写 API Key，测试连接并获取模型列表。
2. **发第一条消息**。挑一个可用的对话模型，打开会话开始聊天。首页布局可稍后在外观设置中切换。
3. **按需开启工具**。纯文字聊天无需开启设备自动化。需要操作屏幕或运行脚本时，再按应用提示配置相应权限或运行环境。

---

## 模型和外部服务怎么连接

- **模型请求**。沐聆从手机向你选的模型端点发送消息和生成回复所需的上下文。选用云模型时，这些内容由该供应商处理，额度和费用也由它决定。使用自建兼容端点时，手机须能访问该地址。
- **本地数据**。历史记录、记忆和知识库默认留在手机上。开启记忆、知识检索或附件功能时，用于回答的相关片段可随请求发给模型。启用外部搜索、云备份或渠道后，相应内容会交给所配置的服务处理。
- **可选连接**。MCP 为助手接入外部工具。「连接服务」用于渠道回调与 A2A 连接，按服务要求配置账号或凭据。需要远程执行时，可以通过 SSH 接入自己的 Linux 计算节点。

---

## 功能细节

<details>
<summary><b>聊天与阅读体验</b> —— 双首页、混排间距、互动卡片、产物中心、语音与视觉</summary>

- **两种首页布局**：既保留了「Agent / 对话 / 群聊」三页切换，也提供打开即聊的「极简抽屉」模式。
- **稳定的流式输出**：支持随时打断与断网重连续写；遇到空流、断流会自动切回非流式兜底。支持思考强度分级（OFF 到 XHIGH），推理过程默认折叠。
- **顺手的排版与阅读**：自动在中文、英文单词、数字和行内代码之间留出合适间距（不会破坏链接和数学公式）；支持代码高亮（20+ 语言）、KaTeX 公式、Mermaid 图表与全屏长文阅读器。
- **会互动的卡片**：助手可以输出 HTML/SVG 卡片，卡片内部支持直接向助手静默提问并保存进度（适合做五子棋、单词卡片、小工具），不会每点一下就往聊天区发一堆废话。
- **多模型与辅助路由**：主对话、标题生成、对话压缩、记忆整理可以分开配模型；不支持看图的模型发图片时，会自动借用视觉模型转述图片内容。
- **搜索、语音与多模态**：支持联网搜索（内置多种引擎及自定义 JSON 检索）、内置浏览器实时预览、流式语音输入、本地/云端 TTS 与音色克隆，以及 PDF / DOCX / EPUB / 离线 OCR 解析。

</details>

<details>
<summary><b>记忆与知识库</b> —— 四层记忆、独立「关于你」、本地 RAG、主动消息</summary>

- **四层记忆**：对话流 → 自动提取事实 → 滚动摘要 → 夜间/手动整理（Dream，支持回滚）。重要事实不衰减，普通琐事按使用情况淡忘。
- **「关于你」独立存储**：习惯、健康、工作、人际、偏好五大维度的个人画像单独保存在本地私有分片文件里，有独立开关，**不混进知识库**，也不会污染日常检索。
- **本地知识库（RAG）**：导入文档后在本地分块建索引，支持语义 + 关键词混合检索和 `@文档` 定向引用；支持批量删除大知识库与文件夹。
- **主动消息与定时唤醒**：助手把记挂的事情记在账本里，可以精确到几分钟后或某个具体时间点唤醒提醒；支持免打扰时段与五档主动程度调节。

</details>

<details>
<summary><b>动手能力与云电脑</b> —— 180+ 工具、proot 运行时、虚拟屏、SSH 云电脑</summary>

- **分层工具箱**：内置 180+ 工具（接上 MCP、插件和技能后超过 200 个），默认只暴露常用工具避免撑爆上下文，冷门工具按需加载。
- **多通道控制手机**：支持独立进程的无障碍服务（主应用覆盖更新也不掉线）、Shizuku、Root、Termux；需要跑 Node / Python 脚本时，可在应用内按需下载 `proot` Ubuntu 运行时，不塞进主包占体积。
- **后台虚拟屏与 GUI Agent**：可在后台虚拟屏里操作其他应用并按需截帧，不抢你的主屏幕。
- **轻量 Linux 云电脑（Compute Node）**：填上你自己的 Linux 主机 SSH 信息，就能把耗时任务转给云端机器跑，并支持远程浏览器画面实时接管。
- **安全边界**：`device_shell` 只放行白名单命令，拒绝管道和拼接；高危操作默认弹窗确认；支持按「信任 / 询问 / 严格」切档位；所有文件读写默认锁在工作区沙箱内。
- **国产系统保活自检**：工作台内置电池优化与自启动限制检测，一键跳到对应系统设置页。

</details>

<details>
<summary><b>多助手、群聊、渠道与插件</b> —— 微信 / QQ / 飞书 / Telegram / 钉钉</summary>

- **多助手与 `@` 委派**：每个助手可以有独立人设、模型、记忆空间和工具权限；对话里可以直接 `@另一个助手` 帮忙干活，也能把多个助手拉进群里开会讨论或辩论。
- **五个聊天渠道打通**：支持接入微信、QQ、飞书、Telegram、钉钉。各个渠道里的每个联系人都有独立上下文，同时共用你本地的人格和记忆。
- **插件、技能与 MCP**：支持外部 MCP Server（含 OAuth / SSE）、`.skill.json` 技能包、以及沙箱化的 JS 插件（可以扩展工具、面板和气泡皮肤）。工作台支持录制手机操作步骤并编译成可复用技能。

</details>

<details>
<summary><b>外观、备份与隐私</b> —— 主题、迁移导入、加密导出</summary>

- **外观定制**：12 套亮暗双色主题 + 8 套色盲友好配色 + Android 12+ 动态取色 + 179 枚自绘图标（开源于 [muse-icons](https://github.com/Zer0Qing/muse-icons)）；支持 7 种界面语言（中 / 英 / 日 / 韩 / 西 / 葡 / 俄）。
- **备份与迁移**：支持本地加密导出和 WebDAV / S3 云备份；支持从 ChatGPT、CherryStudio、Chatbox、RikkaHub、Kelivo 一键迁移历史记录。
- **隐私默认**：无账号、无埋点、无遥测；API Key 走 Android Keystore 加密；发送消息前支持对手机号、身份证、银行卡自动打码脱敏。

</details>

---

## 界面截图

模拟器实拍，使用虚构资料。

<p align="center">
  <img src="screenshots/zh/home.webp" width="180" alt="对话首页">
  <img src="screenshots/zh/chat.webp" width="180" alt="与助手对话">
  <img src="screenshots/zh/group-chat.webp" width="180" alt="多助手群聊">
  <img src="screenshots/zh/knowledge.webp" width="180" alt="知识库">
</p>
<p align="center">在官网查看原图<br>
  <a href="https://museai.ltd/assets/screenshots/zh/home.webp">对话首页</a> · <a href="https://museai.ltd/assets/screenshots/zh/chat.webp">与助手对话</a> · <a href="https://museai.ltd/assets/screenshots/zh/group-chat.webp">多助手群聊</a> · <a href="https://museai.ltd/assets/screenshots/zh/knowledge.webp">知识库</a>
</p>

<details>
<summary>展开查看更多页面截图</summary>

<p align="center">
  <img src="screenshots/zh/assistants.webp" width="180" alt="助手管理">
  <img src="screenshots/zh/resources.webp" width="180" alt="资源与工具">
  <img src="screenshots/zh/automation.webp" width="180" alt="自动化">
  <img src="screenshots/zh/settings.webp" width="180" alt="设置">
</p>
<p align="center">在官网查看原图<br>
  <a href="https://museai.ltd/assets/screenshots/zh/assistants.webp">助手管理</a> · <a href="https://museai.ltd/assets/screenshots/zh/resources.webp">资源与工具</a> · <a href="https://museai.ltd/assets/screenshots/zh/automation.webp">自动化</a> · <a href="https://museai.ltd/assets/screenshots/zh/settings.webp">设置</a>
</p>

</details>

---

## 技术栈与模块

| 方向 | 用了什么 |
|---|---|
| 语言与界面 | Kotlin 2.4 · Jetpack Compose · Material 3 |
| 架构与注入 | MVVM + 单向数据流 · Koin |
| 本地存储与检索 | Room (SQLite) · DataStore · ONNX Runtime · HNSW + FTS |
| 网络与远程 | OkHttp · Ktor · JSch（SSH 隧道） |
| 运行时与解析 | `proot` Ubuntu 运行时 · PDFBox · ML Kit OCR · 自研 PTY/xterm |
| 代码检查 | detekt · ktlint · Android Lint · 自定义静态检查脚本 |

```text
:app                        主应用（界面、会话、工具编排、渠道、云电脑、设置）
:ai                         模型协议层（OpenAI / Anthropic / Gemini 流式与工具调用）
:memory                     记忆引擎（事实库、摘要、编译与 Dream 整理）
:conversation-core          跨模块复用的会话状态与消息契约
:material3                  动态取色与主题配色扩展
:miniphone                  独立小手机沙箱模块
:accessibility(+provider)   无障碍服务与独立进程保活模块
:virtual-display-*          后台虚拟屏协议与服务端
:common                     日志、结果包装、进程写闸等基础工具
```

---

## 自己编译

环境要求：**JDK 21**、**Android SDK**（Platform 36 / Build-Tools 36.0.0）。

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

# 编译 Debug 包
./gradlew :app:assembleDebug

# 直接装到连着的手机上
./gradlew :app:installDebug
```

打正式 Release 包必须显式传入版本号和签名配置（根目录放好 `keystore.properties`）：

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<数字>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## 参与贡献

欢迎提 Issue、PR，或者一起折腾插件和本地化：

- 规范与文档：[贡献指南](CONTRIBUTING.md) · [安全说明](SECURITY.md) · [UI 组件规范](UI组件库维护规范.md) · [插件开发文档](docs/plugin/)
- 提 PR 前建议跑一遍 `ci/script/` 下的检查脚本与单元测试，新增界面文案请同步补齐英文资源。

---

## 支持一下 & 联系作者

沐聆由我一个人在业余和全职之余独立开发维护，完全开源免费、没有内购和会员。如果这个工具帮到了你，欢迎请我喝杯咖啡，或者进群一起交流折腾：

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="微信赞赏">
  <img src="art/support/alipay.jpg" width="180" alt="支付宝赞赏">
  <img src="art/support/wechat-group.jpg" width="180" alt="微信交流群">
  <img src="art/support/qq-group.jpg" width="180" alt="QQ 交流群">
</p>

> 赞助纯属自愿，不解锁任何隐藏功能，不赞助完全不影响使用。

我在成都，目前主要写 Android / Kotlin 和各类 Agent 工具链路。如果你们团队在找人，或者单纯想聊聊技术，欢迎联系微信：`QingTian07707`。

---

## 开源协议

本项目基于 **GNU General Public License v3**（GPL v3）开源，详见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)。
