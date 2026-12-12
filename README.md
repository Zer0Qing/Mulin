<h1 align="center">沐聆 Mulin</h1>
<p align="center">在 Android 上接入你选的模型，让多个助手一起讨论、查阅你的资料，或按计划处理手机上的任务。</p>

<p align="center">
  <strong><a href="https://github.com/Zer0Qing/Mulin/releases/latest">下载 APK</a></strong> · Android 8.0+
</p>

<p align="center">
  <b>中文</b> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <img src="screenshots/zh/chat.webp" width="124" alt="与助手对话">
  <img src="screenshots/zh/group-chat.webp" width="124" alt="多助手群聊">
  <br>
  <a href="https://museai.ltd/assets/screenshots/zh/chat.webp">与助手对话</a> · <a href="https://museai.ltd/assets/screenshots/zh/group-chat.webp">多助手群聊</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="assets/readme/apk-downloads.png" width="16" height="16" alt=""> <strong>29,407 次 APK 下载</strong></a><br>
  截至 2026-12-13，GitHub 正式发布页中 APK 文件的累计下载次数。
</p>

<p align="center">
  <a href="#功能">功能</a> · <a href="#下载安装">下载安装</a> · <a href="#快速开始">快速开始</a> · <a href="#数据与连接">数据与连接</a> · <a href="用户手册.md">用户手册</a> · <a href="#参与贡献">参与贡献</a>
</p>

## 功能

### 用一个或多个助手聊天

给每位助手选择模型和角色，单独聊或拉进同一个群聊。长按消息可选段复制，双击可打开更多操作。发送图片、文件或语音时，可按需配置对应能力。

<p align="center">
  <img src="screenshots/zh/assistants.webp" width="152" alt="助手管理">
  <br>
  <a href="https://museai.ltd/assets/screenshots/zh/assistants.webp">助手管理</a>
</p>

### 从自己的资料里找答案

把文档导入知识库，在对话里检索并打开回复采用的引用。新建知识库默认可离线按关键词搜索。按需启用长期记忆，让助手记住反复用到的信息。

<p align="center">
  <img src="screenshots/zh/knowledge.webp" width="152" alt="知识库">
  <br>
  <a href="https://museai.ltd/assets/screenshots/zh/knowledge.webp">知识库</a>
</p>

### 安排提醒和手机任务

为助手设置提醒或定时任务，完成后从收件箱回到来源。按需为助手添加网页搜索、MCP 工具、技能或插件。授权后，助手也可以操作手机。

<p align="center">
  <img src="screenshots/zh/automation.webp" width="124" alt="自动化">
  <img src="screenshots/zh/resources.webp" width="124" alt="资源与工具">
  <br>
  <a href="https://museai.ltd/assets/screenshots/zh/automation.webp">自动化</a> · <a href="https://museai.ltd/assets/screenshots/zh/resources.webp">资源与工具</a>
</p>

### 保留对话并备份

使用沐聆无需注册应用账号。对话、记忆和知识库默认保存在手机上。你可以切换首页布局、调整外观，也可以备份或迁移数据。

<p align="center">
  <img src="screenshots/zh/home.webp" width="124" alt="对话首页">
  <img src="screenshots/zh/settings.webp" width="124" alt="设置">
  <br>
  <a href="https://museai.ltd/assets/screenshots/zh/home.webp">对话首页</a> · <a href="https://museai.ltd/assets/screenshots/zh/settings.webp">设置</a>
</p>

## 下载安装

最新公开版为 **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)**，支持 **Android 8.0（API 26）及以上**。

| 你的设备 | 选择的 APK |
| --- | --- |
| 大多数 Android 手机 | [`arm64-v8a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_arm64-v8a.apk) |
| 较旧的 32 位 ARM 设备 | [`armeabi-v7a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_armeabi-v7a.apk) |
| 不确定架构，或使用 x86/x86_64 模拟器 | [`universal`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_universal.apk)（体积较大） |

- [GitHub Releases](https://github.com/Zer0Qing/Mulin/releases/latest)
- [官网下载安装包](https://museai.ltd/download/)

从上方任一官方入口下载。已有正式版时，安装同签名的新版 APK 即可覆盖升级，建议先备份本地数据。

## 快速开始

1. **连接模型**。按首启提示选择模型，或稍后到 **设置 → 模型与能力 → 供应商** 配置。可以试用应用提供的免费模型，也可以添加 DeepSeek、通义千问、OpenAI、Anthropic、Gemini 或自定义兼容接口。按供应商要求填写 API Key，测试连接并获取模型列表。
2. **发第一条消息**。选一个可用的对话模型，打开会话开始聊天。

## 数据与连接

模型请求直接发往你选的供应商。用于回答的对话、资料片段和附件可能随请求发送；供应商决定额度和费用。使用自建接口时，手机需要能访问该接口。

搜索、云备份和消息渠道按需开启，相关数据由所选服务处理。设备操作和脚本需要相应权限或运行环境。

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

<p align="center">
  <a href="https://museai.ltd">官网</a> · <a href="art/support/qq-group.jpg">QQ 群二维码</a>
</p>

> 赞助纯属自愿，不解锁任何隐藏功能，不赞助完全不影响使用。

我在成都，目前主要写 Android / Kotlin 和各类 Agent 工具链路。如果你们团队在找人，或者单纯想聊聊技术，欢迎联系微信：`QingTian07707`。

---

## 开源协议

本项目基于 **GNU General Public License v3**（GPL v3）开源，详见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)。
