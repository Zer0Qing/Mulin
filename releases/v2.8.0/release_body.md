# Mulin v2.8.0

Muse 更名为 **Mulin（沐聆）**，沿用原 Android 包名和签名，已有用户可以覆盖升级。打开首页，你可以看到助手最近写下的总结；编辑旧提问、切换回答版本后，也可以沿着自己选中的那条对话继续聊。

## 首页、外观与桌宠

- 标签首页和抽屉首页都重新排了版。对话、助手和群聊可以快速切换；抽屉会列出自己的助手，并集中提供工作区、定时任务、收件箱、资源与工具和创作工坊。
- 每日总结直接显示正文、助手和时间，没有内容时自动收起标题。问候区显示日期和农历，授权城市且取得天气后才展示天气。每日简报另外保留历史，可点「顺着这个话题聊」，由原助手带着相关消息开启新对话。
- 桌宠轻点后先展开快捷菜单，贴近屏幕左右边缘时会向内排列。可选最多四个动作，包括收件箱、简报、工作区和定时任务。新装默认随机播放待机动作。
- 重做设置目录、搜索和使用教程，支持搜索后直达对应页面。液态玻璃等子页可以逐级返回；液态玻璃可预览，支持选择关闭、柔雾或通透等效果。新增陶红配色，自己和助手的气泡可分别调色，也可使用无气泡排版。改善大字号、窄屏、深色模式及减少动态时的显示。
- 可更换桌面图标，导入字体并预览后应用。首页顶部的设置、搜索和更多入口在三个标签间保持位置；中间的品牌或助手头像按屏幕中线对齐。

## 聊天、输入与历史

- 长按消息可拖动选区复制，双击打开该条消息的更多操作。长按右边缘能在普通对话和助手对话中快速定位；长消息列表保持原来的宽度。
- 修复编辑早期提问后两条分支互相串入、预先准备请求时带上多个版本，以及多轮工具调用生成多个答案的问题。切换版本时，正文、心情、思考信息和后续提问跟随选中的回答。
- 普通对话、助手和群聊共用收起与展开的输入栏。语音可长按说话、松手发送、上滑取消。群聊展开后可从加号旁进入会议，照片、相机、文件、模板和成员模型等操作使用当前群的草稿与发送目标。
- 待发消息可调整顺序、立即发送或移除。改进草稿、附件和引用在切换会话、发送失败及重启后的恢复；待发图片支持标注并另存副本。
- 支持多级会话文件夹。全局搜索可查到资料、工具和任务回执，收藏、归档和最近删除的记录有各自入口；从结果返回时保留查询和位置。翻译失败或取消时保留原文与草稿。
- 加号菜单中可直接取景拍照或选最近照片，取消后回到原草稿。可按会话调整提示词注入方案。回复下方的「显示思考请求详情」在新装和本次升级后默认关闭，仍可在聊天设置中自行开启。

## 助手、群聊与主动跟进

- 可指定助手或团队处理任务，成员按自己的角色和模型执行。部分成员失败时仍可查看成功成员的原文，比较结果、重试指定成员或停止单个成员。审批、迟到回信和通知能回到对应会话与任务。
- 可在助手头像下查看当前状态，点开状态条即可在底部面板逐项查看待处理事项；滑动隐藏提示不会取消任务或批准操作。「重启上下文」需二次确认，确认后清空当前助手会话的消息。
- 普通对话和公开群聊中，助手可以给对应的用户消息贴 emoji。群聊支持按成员切换模型、私语、共享资料和引用附件；群草稿分别保存，重开时恢复。
- 主动跟进账本支持围绕有时间线索的事情安排后续联系，并遵守免打扰与有效期。移除「相伴第 N 天」提醒，简化主动程度选择。
- 助手资源、角色卡导入和版本历史更容易找到。导入前可预览，用户可保存多份画像，按助手选择；「聊天与助手」中可分别进入普通聊天偏好、助手管理和 Agent 设置。设备设置中可分别授权大致城市和当日健康摘要，撤回后停止在后续请求中使用相应数据。
- 默认助手预选内置工具和技能。升级会保留已明确修改过的选择，具体操作仍按相应权限执行。编辑角色规则时，可用示例文字预览正则替换；世界书会提示缺少触发词或正则表达式无效。
- 在支持的配对电脑上，可从助手会话继续 ACP 任务，查看输出或请求取消。启用 A2A 的对端也可接收委派，核对完成后的产物可带回原会话。

## 知识库、记忆与文件

- 修复聊天引用无关文档的问题。引用绑定到具体回复，只展示本轮成功查阅、且答案明确采用的资料片段；切换分支和重开历史时仍可核对来源。助手查询内置产品帮助时会隐藏过程卡，用户知识库查询仍可查看。
- 知识库批量导入会保留成功项，并可只重试失败文件。专题可绑定资料、生成带出处的简报和复习卡；资料换版后可重新生成。文档摘录可定位到 PDF 页、文字段落、演示页或表格单元格。
- 记忆详情可查看原消息、修改历史和关联关系；更正、删除或切换空间后使用相应的有效记录。改进后台判断记忆关联的方式，减少对同一批资料反复调用辅助模型。
- 从系统分享接收文字、链接、图片或文件后，可保留原件、整理为清单或日历草稿，并由回执回到来源。改进混合附件部分失败、重复分享和提醒重复投递的处理。
- 新建知识库默认使用本地关键词检索，可离线查找，无需先下载向量模型。已有的检索设置会保留。会话附件按所属会话检索；知识库和对话记忆分别检查云端向量使用权限。
- 阅读 PDF 时可从摘录跳回原页，并另存连续页面。跨设备导出材料时，可将原文件和选定的任务回执一起打包，导入时核对来源和内容，重复导入复用已有记录。

## 模型、创作与本地资源

- 首次启动可添加自己的模型供应商，也可跳过，稍后在设置中配置。运行环境和离线模型由用户选择下载。供应商图标统一为单色线稿；显式测试完成后可刷新模型列表，再决定默认模型。
- 模型能力优先读取服务器上该供应商、该模型线路的目录。区分上下文长度、最大输出、工具调用、视觉和推理能力；同名中转线路分别匹配。保留用户手动设置，离线时沿用有效缓存。
- 创作工坊分为「创作」和「作品」，图像与视频分别保存草稿，可从已有作品复用生成参数。工作区在文件移动或授权变化后会重新核对可访问范围。产物中心支持调整流程图布局、导出图形，演示稿可逐页编辑和排序后导出。改善图像预览、视频远端任务续查，以及远端完成但文件尚未保存时的提示。
- 本地资源中心集中管理安装、下载和恢复。录音支持时间点、章节、续听及离线转写，按需下载相应资源后可标注说话人；语音克隆和试听有更明确的授权与失败反馈。
- 供应商的配置页与模型页分开，切换时保留草稿、查询和滚动位置。默认模型选择器可按完整模型 ID 搜索，点确认后才替换默认项。
- 关于页增加反馈入口，并可切换支付宝和微信赞赏码。在本地资源页可以试用已下载的文本模型并测量本机速度。支持多条下载线路的资源会按同一文件选择来源，断点恢复时检查已有分片。流程图除布局外还可导出 Mermaid 源文件或 SVG，演示稿可导出为可编辑的 PPTX。

## 自动化、渠道与工具

- 定时任务可查看绑定助手、下次执行和每次运行结果。修复暂停、改绑、积压恢复和多助手配额竞争的问题。外部动作结果不明时会提示核对。Tasker 触发和插件后台任务改进了去重、重启恢复与回执。
- 改进手机自动化的授权、设备就绪检查、截图新鲜度及人工接管反馈。惯例支持检查触发条件、参数和执行记录；已连接的 Home Assistant 场景、配对电脑的任务与文件可从原任务跟进。
- 渠道中心默认选中可用的默认助手，各助手分别查看自己的渠道和消息。改善无渠道时的引导、筛选标签、人工接管后的停发，以及从通知和统一收件箱回到原会话。联网搜索在「连接与工作」中有独立入口。
- 「工具与插件」集中管理工具、技能、插件和 MCP。改进插件安装前的权限核对、签名兼容和中断恢复，以及 MCP 的发现、连接、绑定和首次调用反馈。停用扩展后，相应工具及时退出可用列表。
- 模型可以连续复查同一状态。一项脚本出错后，其他独立工具仍能执行；只有确实需要用户决定时才显示等待审批。修复工具卡遮住最终答案、必须重进聊天才能看到正文的问题，也减少了完整工具调用触发额外模型请求的情况。
- 本机自检会分别显示 Node、npm、Python 和设备通道的可用状态。修复了 Node 脚本首次执行时的工作目录问题，并补充了异步 JavaScript 示例。
- 已安装运行环境的用户打开应用时，如果有适配设备的新版，会看到更新提示。点「更新」后在后台下载，期间可继续使用旧环境；新版通过校验和启动检查后才切换。选「稍后」可在运行环境管理页手动更新。
- 市场可预检投稿包并查看提交回执。应用可适配受支持的 Operit 工具包，识别 Mika 能力包后会引导到技能入口。安装包的发布者、权限或内容变化时，需要重新确认。
- MCP 重连时会区分可重试的查询和可能已生效的操作。为连接器设置 API 地址时会校验 HTTPS 来源。收回通知读取权限后，缓存的通知正文也会从相应入口隐藏。

## 备份与其他改进

- 可只读搜索备份快照中的会话标题和正文，再决定是否恢复。改进便携备份预览、覆盖恢复失败后的回滚，以及恢复后重复排提醒的问题。
- 云备份补充设备授权、撤销与恢复流程；跨设备交接材料和任务回执时核对签名与文件内容，支持断线后继续。撤销设备作用于后续授权，已复制的旧备份仍需自行管理。
- 改进小手机已有数据的角色隔离、动态重复投递、备忘保存及阅读位置恢复。跑团记录可从旧回合分出独立存档；修复红包重复领取，并支持撤回尚未领取的红包。本版暂时隐藏助手详情中的小手机入口。设置中的统计和诊断也更清楚地区分本机记录、连接检查和真实模型调用。

---

# Mulin v2.8.0 (English)

Muse is now **Mulin**. The Android package name and signing identity stay the same, so existing installations can be upgraded in place. The home screen shows recent summaries from your assistants. When you edit an earlier question or switch between answers, your next message follows the version you selected.

## Home, appearance and desktop pet

- Both the tabbed and drawer layouts have been redesigned. Switch between conversations, assistants and groups, or open the drawer for your assistants, workspace, scheduled tasks, inbox, resources and creative tools.
- Home summaries show the text, author and time inline. The heading disappears when there is nothing to show. The greeting includes the date and lunar calendar, with weather when city access is enabled and data is available. Daily briefings keep their own history. Continue a topic in a new conversation with its original assistant and relevant messages.
- Tap the desktop pet to open up to four shortcuts arranged toward the inside of the screen. Options include the inbox, briefings, workspace and scheduled tasks. New installations shuffle idle animations by default.
- Settings search and the rewritten guide take you to the relevant page. Nested settings such as liquid glass return one level at a time. Preview liquid-glass effects and choose a soft, clear or disabled appearance. There is a new terracotta accent, separate bubble colors for you and your assistant, and a bubble-free assistant layout. Large text, narrow screens, dark mode and reduced motion have received layout improvements.
- Choose a launcher icon or import and preview a custom font. Settings, search and the overflow menu stay in place as you switch home tabs. The wordmark or assistant avatar stays centered on the screen.

## Conversations, input and history

- Hold message text to select and copy it. Double-tap for message actions. Hold the right edge to move through a scrollable chat or assistant conversation without narrowing the messages.
- Editing an earlier question keeps each branch separate. Preparing the next request uses the selected version, and a multi-step tool run produces one answer. Its text, mood, reasoning details and follow-up all stay with that version.
- Chats, assistants and groups share the expandable composer. Hold to speak, release to send or slide up to cancel. In groups, open meetings beside the expanded plus menu. Photos, camera captures, files, templates and member model selections stay with the current group.
- Reorder, send or remove queued messages. Drafts, attachments and quotes recover more reliably after switching conversations, a failed send or a restart. Annotated images can be saved as separate copies before sending.
- Organize chats in nested folders and search across materials, tools and task receipts. Favorites, archived chats and recently deleted items have dedicated entries. Returning from a result preserves your query and position. Canceling a translation or encountering an error preserves the original text and draft.
- Open the camera or pick a recent photo from the plus menu; canceling returns to the same draft. Prompt injection can be configured per conversation. Reasoning request details below replies are off on fresh installs and after this upgrade. You can turn them on in chat settings.

## Assistants, groups and follow-ups

- Assign work to an assistant or team. Each member uses its own role and model. If one fails, you can still read successful members’ original responses, compare them, retry a selected member or stop one member. Approvals, late replies and notifications lead back to the relevant conversation or task.
- Tap the status strip below the assistant header to review pending activities in a bottom sheet. Select an item to open its action, and dismissing a status leaves the task and its approval untouched. Restarting context now asks for confirmation before clearing that assistant conversation’s messages.
- Assistants can react with emoji to the relevant user message in chats and public group discussions. Group conversations support member-specific models, whispers, shared material and quoted attachments. Each group restores its own draft.
- The follow-up ledger can track dated events and schedule a later message, subject to quiet hours and expiry. Anniversary reminders based on days spent together have been removed, and the initiative levels use shorter labels.
- Assistant resources, character-card imports and version history are easier to find. Preview imports and select a user persona for each assistant. Chat preferences, assistant management and Agent settings have separate entries in settings. Approximate city and daily health summaries have independent permissions. Revoking one removes that information from subsequent requests.
- The default assistant starts with built-in tools and skills selected. Upgrades preserve explicit selections, and actions still follow their permission settings. Preview character-rule replacements against sample text; world book entries flag missing trigger words or invalid regular expressions.
- Continue an ACP task on a supported paired computer from an assistant conversation, inspect its output or request cancellation. Compatible A2A peers can also accept delegated work and return verified artifacts to the originating conversation.

## Knowledge, memory and files

- Fixed unrelated documents appearing under an answer. A citation belongs to a specific reply and points to material successfully retrieved and explicitly cited in that answer. Sources can be checked after switching branches or reopening a chat. Built-in product-help lookups run quietly; searches of your own library still show their activity.
- Batch imports keep successful files and let you retry only failures. Bind material to a topic to generate sourced briefings and study cards, and regenerate them when the material changes. Excerpts can lead back to a PDF page, a document paragraph, a slide or a spreadsheet cell.
- Inspect the source message, revision history and relationships behind a memory. Corrections, deletions and space changes are reflected in retrieval. Background relationship checks now make fewer repeated auxiliary-model requests for the same material.
- Share text, links, images or files into Mulin, keep the originals and turn them into checklists or calendar drafts. Receipts lead back to the source. Mixed-attachment failures, duplicate shares and repeated reminder delivery are handled more reliably.
- New knowledge libraries default to local keyword search, which works offline without a vector model download. Existing search settings are preserved. Attachment retrieval stays within its conversation, and cloud embedding permissions are checked separately for library and conversation memory.
- Jump from a PDF excerpt to its original page and save a consecutive range of pages. Export original files together with selected task receipts for another device. Imports check their source and contents and reuse existing records when repeated.

## Models, creative tools and local resources

- Connect your own model provider during onboarding or skip setup until later. Choose which runtimes and offline models to download. Providers have monochrome line icons. Run a provider test, refresh its models and choose whether to set a default.
- Model capabilities use the server catalog for the specific provider and model route. Context length, maximum output, tool use, vision and reasoning are tracked separately, including for relays that share model names. Explicit user settings are preserved, and a valid cached catalog remains available offline.
- Creative tools separate creation from saved works. Image and video drafts are kept separately, and generation settings can be reused from a saved work. The workspace rechecks access after files move or permissions change. Edit flowchart layouts, export diagrams, and edit or reorder slides before exporting a presentation. Image previews and video task recovery have improved, including the status shown when a remote video is ready but has not yet been saved locally.
- The local resource center brings installation, downloads and recovery together. Recordings support timestamps, chapters, playback resumption and offline transcription. Optional resources enable speaker labels. Voice cloning and previews give clearer permission and error feedback.
- Provider configuration and model lists have separate tabs that preserve drafts, queries and scroll position. Search for a default model by its full ID; the existing default changes only when confirmed.
- The About page adds a feedback entry and lets you switch between Alipay and WeChat support codes. Try a downloaded text model and measure its speed on your device. Resources with multiple download routes compare sources for the same file and check saved data when resuming. Export a flowchart as Mermaid source or SVG, or a slide deck as an editable PowerPoint file.

## Automation, channels and tools

- Scheduled tasks show their assigned assistant, next run and execution history. Pausing, reassignment, backlog recovery and quotas shared across assistants have been fixed. Uncertain external results can be reviewed. Tasker triggers and background plugin tasks improve deduplication, restart recovery and receipts.
- Phone automation improves permission and readiness checks, screen capture freshness and manual takeover feedback. Inspect triggers, parameters and run histories for routines. Follow connected Home Assistant scenes and paired-computer tasks or files from the originating task.
- The channel center starts with the available default assistant and separates each assistant’s channels and messages. Empty states, filters, pausing automatic replies after manual takeover, and navigation back from notifications or the unified inbox have improved. Web search has its own entry under connections and work.
- Tools and Plugins brings together tools, skills, plugins and MCP. Plugin installation improves permission review, signature compatibility and recovery. MCP shows discovery, connection, binding and first-call status. Disabling an extension removes its tools from the available list.
- Models can repeat a status check. A failed script no longer blocks unrelated tools, and an approval appears only when a decision is needed. Fixed task cards hiding the final answer until a chat was reopened, and reduced unnecessary model requests after complete tool calls.
- Local diagnostics show the availability of Node, npm, Python and device access separately. This update fixes the working directory on the first Node script run and adds examples for asynchronous JavaScript.
- If you have a local runtime installed, Mulin offers an update at startup when a newer version is available for your device. Choose Update to download it in the background. You can keep using the current runtime until the new one passes verification and startup checks. Choose Later to update from runtime settings when convenient.
- The marketplace can check a package before submission and show its submission receipt. Mulin can adapt supported Operit tool packages and directs recognized Mika capability packages to skill import. Changes to a package’s publisher, permissions or contents require fresh approval.
- MCP reconnection distinguishes retryable queries from actions that may already have taken effect. Connector configuration validates the HTTPS API origin. Revoking notification access also hides cached notification text from the affected views.

## Backup and other improvements

- Search chat titles and text in a read-only backup snapshot before choosing to restore it. Portable backup previews, rollback after a failed restore, and duplicate reminders after restoration have been improved.
- Cloud backups add device authorization, revocation and recovery workflows. Cross-device transfers of materials and receipts verify signatures and file contents and can resume after disconnection. Revocation applies to future access; previously copied backups remain under your control.
- Mini Phone improvements cover data separation between characters, duplicate posts, saved notes and reading position. Fork a role-playing session from an earlier turn into a separate save. Duplicate red packet claims have been fixed, and unclaimed packets can be withdrawn. Its entry in assistant details is temporarily hidden. Usage statistics and diagnostics distinguish local records, connection checks and actual model calls.
