<p align="center">
  <img src="assets/readme/banner.png" width="100%" alt="沐聆 Mulin，本地优先的 Android AI 助手">
</p>

<p align="center">本地优先的开源 Android AI 助手</p>

<p align="center">
  <b>中文</b> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/latest"><img src="https://img.shields.io/github/v/release/Zer0Qing/Mulin?style=flat-square&amp;label=release" alt="最新公开版本"></a>
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="https://img.shields.io/github/downloads/Zer0Qing/Mulin/total?style=flat-square" alt="GitHub 发布附件下载量"></a>
  <a href="https://github.com/Zer0Qing/Mulin"><img src="https://img.shields.io/github/stars/Zer0Qing/Mulin?style=flat-square" alt="GitHub 星标"></a>
  <a href="LICENSE"><img src="assets/readme/badges/license-gplv3-v1.png" width="80" height="20" alt="GPLv3 许可证"></a>
  <img src="assets/readme/badges/android-8.0-plus-v1.png" width="78" height="20" alt="Android 8.0 及以上">
  <img src="assets/readme/badges/kotlin-2.4.0.png" width="70" height="20" alt="Kotlin 2.4.0">
</p>
<p align="center">
  <a href="https://qm.qq.com/q/1E0hVqxkOs"><img src="assets/readme/badges/qq-group-zh-v1.png" width="123" height="28" alt="点击加入 QQ 群 905451314"></a>
  <a href="https://getmulin.com"><img src="assets/readme/badges/website-zh-v1.png" width="121" height="28" alt="沐聆官网 getmulin.com"></a>
  <a href="https://getmulin.com/download/"><img src="assets/readme/badges/download-apk-v1.png" width="121" height="28" alt="官网下载 APK"></a>
</p>

<p align="center">
  <a href="#认识沐聆">认识沐聆</a> ·
  <a href="#功能细节">功能细节</a> ·
  <a href="#界面截图">界面截图</a> ·
  <a href="#下载安装">下载安装</a> ·
  <a href="#快速开始">快速开始</a> ·
  <a href="用户手册.md">用户手册</a> ·
  <a href="#参与贡献">参与贡献</a>
</p>

---

## 认识沐聆

沐聆是一个本地优先的 Android AI 助手。你可以在手机上和一个助手对话，也可以让几个助手一起处理资料、讨论问题或跟进任务。

使用沐聆无需注册应用账号。聊天、记忆和知识库默认保存在设备上。你可以接入自己选的模型服务，也可以在本地资源中心按需下载支持的离线模型。

- **继续聊熟悉的话题**。助手可以整理长期记忆，你可以查看它记住了什么、来自哪条消息，再更正或移除。
- **一起看资料**。把文件导入知识库，让助手给出带来源的回答，或在群聊里让不同助手各自核对材料。
- **把待办交给助手**。定时提醒的结果可在执行记录中核对，从收件箱可以打开原会话或任务。
- **把结果留在对话里**。回复可以包含公式、流程图和可交互卡片。比如请助手把演出手册做成带出处的清单，再配一张能记住进度的复习卡。

[查看 GitHub 发布记录](https://github.com/Zer0Qing/Mulin/releases) · 徽章汇总 GitHub 所有公开发布附件的下载次数。

---

## 功能细节

- **四层记忆。** 事实、今天、近期（本周早些时候）和长期。比如下次聊儿童展览时，助手可以找回你偏好的展签写法。
- **知识库。** 导入活动手册 PDF，在聊天里用「引用知识库」选中它，再问「志愿者几点到场，要带什么？」沐聆从指定资料里找相关段落，随问题交给模型。回答带有引用时，点开就能核对原文。
- **自动化。** 例如每周五让获准访问知识库的助手查阅活动手册，提取下周要用的物料，整理成备料清单。结果可在执行历史中查看。

<details>
<summary><b>四层记忆</b> · 怎样记住、找回和管理</summary>

- **对话怎样变成记忆。** 开启长期记忆后，沐聆可以从对话中提取你明确表达的事实、偏好和关系，随着对话推进滚动更新摘要，再做长期整理，归并重复内容。
- **以一次筹展为例。** 下面是四层里可能留下的记录。
  - **重要事实**。你喜欢给孩子写展签时少用术语。
  - **今天**。今天完成了展签初稿。
  - **近期（本周早些时候）**。这几天一直在核对志愿者安排。
  - **长期**。你长期负责儿童科普展。
- **下次怎么用。** 新一轮对话会按问题查找相关事实，并在可用篇幅内选用置顶条目、整理后的记忆或会话摘要。
- **查看和更正。** 在记忆页搜索或手动添加事实，也可手动更新。打开有来源的记录可回看原消息，还可以查看修改历史和关联。已保存的事实可以编辑、删除、调整重要度、置顶或取消置顶。获准的助手也能固定你明确要求记住的内容。
- **空间和隐私。** 你可以在记忆页切换空间。事实按助手和所选空间组织，个人画像单独管理。你可在设置中开关长期记忆和会话召回，并调整记忆用量。记忆默认保存在本机，使用外部模型时，相关内容可能随模型请求发送。
- **主动跟进**。助手可以记录有时间线索的事项并安排提醒，发送时遵守免打扰时段和有效期。

</details>

<details>
<summary><b>知识库</b> · 从导入资料到核对原文</summary>

- **导入后怎样建索引。** 可以批量导入 PDF、Word（DOCX）、PPTX、XLSX、Markdown、纯文本和 EPUB 等支持的文件，只重试失败项。沐聆提取能读到的正文，切成便于查找的小段，建立本机索引，并尽量保留页码、段落或单元格等位置。图片和扫描件可能需要文字识别，索引只覆盖成功读出的内容。
- **只查你选的资料。** 等活动手册建好索引，打开聊天输入框旁的加号菜单，点「引用知识库」并选中手册。输入框会加上这份资料的 `@` 引用，接着就可以提问。助手只能查阅获准访问的资料。新建知识库默认支持离线关键词检索，比如在库里搜「签到」。启用语义向量模型和混合检索后，还能按意思匹配措辞不同的段落。
- **从答案回到出处。** 沐聆把找到的相关片段随问题交给所选模型。回答明确引用了查到的片段时，引用会随那条回复显示。点开能查看摘录，并在来源和定位可用时回到 PDF 页、文字段落、演示页或表格单元格核对。
- **把资料留作专题。** 例如把活动手册和志愿者须知绑定为一个「活动培训」专题，生成带出处的简报和复习卡。材料换版后可以重新生成。
- **什么时候会联网。** 关键词索引和检索可以在本机完成。使用已配置的云端文档解析时，文件可能上传给解析服务。获准使用云端语义向量时，文段或查询会交给对应服务。所选模型在云端时，用于回答或制作专题的资料摘录也可能随请求发送。

</details>

<details>
<summary><b>聊天与阅读体验</b> · 首页、对话分支、互动卡片与媒体</summary>

- **首页与简报**。在对话、助手和群聊标签之间切换，或打开抽屉查找助手、工作区、任务和收件箱。每日简报保留历史，可由原来的助手接着聊。
- **消息与版本**。长按选择文字，双击查看消息操作。编辑旧提问或切换回答版本后，继续沿选中的分支聊。待发消息可以排序、立即发送或移除。
- **阅读与卡片**。长回复可全屏阅读，支持代码高亮、KaTeX 和 Mermaid。HTML 或 SVG 卡片可以保存进度，也可以在卡片内向助手提问。
- **图片、语音与模型**。从加号菜单拍照或选文件。长按说话，松手发送、上滑取消。可分别配置对话、标题、摘要、记忆、图像理解和语音所用模型。
- **工作区与创作**。在创作工坊保留图像和视频草稿。流程图可导出 Mermaid 或 SVG，演示文稿可编辑后导出 PPTX。

</details>

<details>
<summary><b>自动化与设备操作</b> · 定时任务、运行环境、虚拟屏与自有主机</summary>

从抽屉打开「定时任务」并新建任务，选择已获准读取资料的助手，填入要完成的步骤，再设为每周运行。

- **何时触发。** 定时任务支持单次、周期或手动运行，选定执行的助手后可查看下一次时间。部分助手任务还可用已配置的周期或事件规则触发。主动跟进可另设免打扰和有效期。
- **能做哪些事。** 模型只能用当前入口已启用且获准的工具。按任务配置工作区文件、消息渠道和设备通道。需要确认的动作会等待审批。受支持的后台虚拟屏可以让你接管操作。
- **如何核对或停止。** 在定时任务查看已排定时间、实际运行和失败或结果不明的记录。收件箱可回到对应任务或会话。暂停定时任务可停掉后续触发；已发出的外部操作要到目标服务核对。
- **哪些情况会影响执行。** Android 后台与省电设置、系统通知许可、网络、模型和设备就绪情况都会影响运行或投递。确认实际记录后再判断是否完成。
- **运行脚本与离线资源**。从应用内按需下载 Ubuntu 运行环境运行 Node.js 或 Python。资源中心也可以管理离线文本模型和录音转写资源。
- **连接自己的设备**。可配置自己的 Linux 主机。兼容的配对电脑可接续 ACP 任务，支持的 A2A 对端可接收任务并把产物带回原会话。

</details>

<details>
<summary><b>多助手、群聊、渠道与插件</b> · 分工、渠道收件箱与扩展</summary>

- **给团队分工**。每位助手可用不同模型、角色、记忆和工具。在对话里用 `@` 委派，或把助手加到同一群聊；团队任务可以单独查看成员结果和重试。
- **接入消息渠道**。支持微信、QQ、飞书、Telegram 和钉钉。各助手分别管理自己的渠道和消息，可从收件箱返回原会话。
- **扩展工具**。在「工具与插件」中管理 MCP、技能和插件，安装时核对所需权限。录制的手机操作也可以按需整理成技能。

</details>

<details>
<summary><b>外观、备份与隐私</b> · 首页、阅读外观、备份预览与权限</summary>

- **换成顺手的外观**。可切换标签首页和抽屉，调整主题、字体、对话气泡和桌面图标，或给桌宠配置常用入口。
- **换机前先预览**。可导出加密本地备份，或配置 WebDAV / S3。恢复前可以在备份中查找会话，也可导入受支持的聊天记录。
- **按需发送和授权**。API Key 由 Android Keystore 保护。发送前可启用敏感信息遮掩，城市和健康摘要各有独立权限。

</details>

---

## 界面截图

点击图注可在官网查看原图。 [打开沐聆官网](https://getmulin.com)

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/zh/home.jpg" width="176" alt="对话首页"><br><a href="https://getmulin.com/assets/screenshots/zh/home.webp">对话首页</a></td>
    <td align="center"><img src="screenshots/readme/zh/chat.jpg" width="176" alt="与助手对话"><br><a href="https://getmulin.com/assets/screenshots/zh/chat.webp">与助手对话</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/zh/group-chat.jpg" width="176" alt="多助手群聊"><br><a href="https://getmulin.com/assets/screenshots/zh/group-chat.webp">多助手群聊</a></td>
    <td align="center"><img src="screenshots/readme/zh/knowledge.jpg" width="176" alt="知识库"><br><a href="https://getmulin.com/assets/screenshots/zh/knowledge.webp">知识库</a></td>
  </tr>
</table>

<details>
<summary>展开更多截图</summary>

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/zh/assistants.jpg" width="176" alt="助手管理"><br><a href="https://getmulin.com/assets/screenshots/zh/assistants.webp">助手管理</a></td>
    <td align="center"><img src="screenshots/readme/zh/resources.jpg" width="176" alt="资源与工具"><br><a href="https://getmulin.com/assets/screenshots/zh/resources.webp">资源与工具</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/zh/automation.jpg" width="176" alt="自动化"><br><a href="https://getmulin.com/assets/screenshots/zh/automation.webp">自动化</a></td>
    <td align="center"><img src="screenshots/readme/zh/settings.jpg" width="176" alt="设置"><br><a href="https://getmulin.com/assets/screenshots/zh/settings.webp">设置</a></td>
  </tr>
</table>

</details>

---

## 下载安装

需要 Android 8.0（API 26）或以上。进入 GitHub 的最新发布页，在附件里按设备架构选 APK，也可以从官网下载。

| 你的设备 | 下载哪个 APK | 说明 |
| --- | --- | --- |
| 近几年的 Android 手机 | `arm64-v8a` | 适合大多数 64 位 ARM 手机 |
| 较老的 32 位 ARM 设备 | `armeabi-v7a` | 仅适用于 32 位 ARM |
| 不确定架构，或使用 x86 / x86_64 模拟器 | `universal` | 包含多种架构，安装包更大 |

- [GitHub 最新发布](https://github.com/Zer0Qing/Mulin/releases/latest)
- [国内官网下载](https://getmulin.com/download/)

升级前先备份本地数据，再安装与现有应用签名一致的新版 APK。

---

## 快速开始

1. **连接模型**。在首次引导或设置中的模型与供应商页面添加服务，按需填入 API Key，测试连接后刷新模型列表。
2. **选个首页**。在外观设置中选择标签首页或抽屉首页，常用助手、对话和群聊各有入口。
3. **发一条消息**。先在普通对话尝试一个问题，也可以建一个助手群聊或把一份资料导入知识库。
4. **按需开启工具**。想让助手操作设备、运行脚本或离线转写时，再配置对应权限或下载资源。

> [用户手册](用户手册.md) · 可在应用内打开使用教程。

---

## 本机与外部连接

| | 本机处理 | 何时连接外部服务 |
| --- | --- | --- |
| 聊天、记忆和知识库 | 默认保存在设备上 | 调用所选模型时，会发送相关消息、资料片段或附件 |
| 检索和文件 | 新知识库默认支持离线关键词检索 | 云端向量、联网搜索等功能按配置连接对应服务 |
| 任务和备份 | 可查看任务回执，导出本地备份 | 消息渠道、配对设备和云备份在配置后连接 |

---

## 技术栈与模块

| 方向 | 用了什么 |
|---|---|
| 语言与界面 | Kotlin · Jetpack Compose · Material 3 |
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

JDK 21、Android SDK Platform 36，以及工程配置的 NDK 和 CMake。

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

# 编译 Debug 包
./gradlew :app:assembleDebug

# 直接装到连着的手机上
./gradlew :app:installDebug
```

构建正式包需要配置 `keystore.properties` 并传入版本号。

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<数字>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## 参与贡献

反馈、插件和翻译都可以通过公开仓库参与。提交改动前请阅读贡献指南，并运行相应的检查和测试。

- 规范与文档：[贡献指南](CONTRIBUTING.md) · [安全说明](SECURITY.md) · [UI 组件规范](UI组件库维护规范.md) · [插件开发文档](docs/plugin/)

---

## 支持一下 & 联系作者

沐聆独立维护，开源免费。想交流使用经验，可以进群或到 GitHub 讨论区留言。支持开发是自愿的。

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="微信赞赏">
  <img src="art/support/alipay.jpg" width="180" alt="支付宝赞赏">
  <img src="art/support/wechat-group.jpg" width="180" alt="微信交流群">
  <a href="https://qm.qq.com/q/1E0hVqxkOs"><img src="art/support/qq-group.jpg" width="180" alt="点击加入 QQ 群 905451314"></a>
</p>

<p align="center">
  <a href="https://getmulin.com">官网</a> · <a href="art/support/qq-group.jpg">QQ 群二维码</a> · <a href="https://github.com/Zer0Qing/Mulin/discussions">GitHub 讨论区</a> · <a href="assets/readme/social-preview.png">分享图</a>
</p>

---

## 开源协议

沐聆采用 GNU 通用公共许可证第 3 版或更高版本。 [LICENSE](LICENSE) · [NOTICE](NOTICE)
