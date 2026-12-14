# Mulin v2.9.0

现在，你可以把一件事交给助手，接着聊别的，想起细节再补一句。助手会把进展和结果带回原对话。想回顾最近的讨论，可以翻翻「今日拾光」，从日报里的某一段回到当时的消息，继续聊下去。

## 助手可以在后台办事了

- 在助手专聊的「更多」里为当前助手开启「后台办事」。助手接下任务后会先回话，你可以继续聊天、追问进度或补充要求。同时有几件事在办时，可以先选择要补充的任务。
- 点顶部状态胶囊，查看正在回复、执行中或等你确认的事项。点头像仍可打开助手资料。助手列表也恢复了一键新建入口。
- 重要进展和结果会回到原对话。「主动汇报进度」和「任务接收表情」可以分别关闭。停止当前回复、隐藏进度和取消后台任务各自独立。
- 任务可以暂停、继续、取消，符合条件时可以重新开始。中断后若无法判断某项操作是否已生效，助手会先请你核对，避免重复执行。
- 助手需要补充资料时，可以在对话里给你一张表单。遇到登录或验证，可以在支持的网页上接手操作，再明确交还助手。打开网页或返回应用本身不会被当作验证成功。
- 在支持的站点，助手可以核对要交付的 CSV 或 TSV 报表。需要登录的私有站点由你选择文件。
- 「后台办事」「网页操作」和「自动续办」默认关闭。开启自动续办后，对于支持的终端任务，助手可在核实执行结果后继续你事先同意的下一步。

## 计划、团队与交付

- 执行前可查看「任务计划」里的目标、范围、步骤、交付物和完成标准。计划可以收藏，符合条件时可再次执行并重新确认授权。
- 输入栏上方直接显示计划进度。点标题展开步骤，点计划栏右侧的 × 隐藏当前计划，可立即撤销，也能从「更多」找回。隐藏后任务继续执行，审批和需要回答的问题仍会出现。
- 可以在对话中要求查看、隐藏、暂停或启动计划。涉及执行时，先选定计划并确认。任务详情可查看每一步的结果、用时、用量和相关文件。
- 交给团队执行时，可以另选一位主审，按完成标准核对成员的结果。需要补做时，主审可退回相关步骤一次。证据不足的结果会标为待确认。
- 团队计划可手动指定最多三组公开搜索词，报告列出实际查到的来源。保存到工作区的 Markdown 报告会在写入后重新读取核对。
- **「重启上下文」现在保留聊天记录。** 重启后，当前对话从新的起点继续，旧计划卡收回到历史里。你仍可从聊天记录和工作台查阅之前的消息与任务。清空记录需要单独确认。

## 今日拾光

- 「每日简报」升级为「今日拾光」。右上角切换「动态」和「日报」。读日报时，左滑移开当前一页，右滑放回上一页。长文可上下滚动，还能调整字号、切换明暗。
- 日报从获准使用的近期对话、记忆和资料中选题。模型可以跳过缺少内容的回顾。已经解决的事会减少重复推荐，有新进展时可以再次出现。
- 长按一条内容，可以查看「为何出现」、核对来源、收藏、归档、隐藏，或在七天内少看同类内容。支持筛选未读、归档和隐藏记录。
- 点「接着聊」会回到原会话，先填入可编辑的草稿，由你决定何时发送。已有草稿、引用和附件会保留。卡片里的待办可直接勾选，与原会话同步。对于带计划的卡片，可以核对选中的摘录和步骤，再交给模型整理，回到原卡片看结果。
- 可以按助手和记忆空间设置兴趣，手动查找公开更新。随日报自动查询默认关闭，开启前会列出发给搜索服务的关键词、服务商和可能产生的费用。
- 修复没有内容的回顾仍占位置和翻页时过早标为已读的问题。关闭记忆或暂停后台调度后，仍可阅读已有内容。

## 聊天、语音和图片

- 普通对话新增「对比回复版本」，可集中查看同一问题的不同回答，选定一版继续聊。从某条消息分叉时，新会话沿着选中的版本复制历史，原会话里的其他版本仍会保留。
- 引用消息可查看原文，定位后会短暂高亮。快捷消息可以置顶，选中后先填入草稿。
- 模型只返回思考、表情或工具结果时，符合条件的回复会尝试补答一次。也可以用已有工具结果「仅补答正文」，避免为补一句回答重新执行已经完成的操作。
- 回复中途断开时保留已收到的正文，手动恢复会另存为可切换的版本。失败提示先说明原因，再提供适用的重试、模型设置、MCP 设置和诊断详情。
- 翻看助手历史时，新消息不会把页面拉到底。点未读数可跳到第一条未读。回复生成时仍能输入和发送消息，点「采纳」可把输入建议填进草稿，再编辑发送。
- 普通对话和群聊默认合并显示思考和操作，可在设置中拆开。助手专聊的「显示思考摘要」默认关闭，开启后只展示模型提供的公开摘要。可以分别控制是否显示模型名和心情。思考面板移除了单独的复制按钮。
- 三种聊天统一了按住说话的波形和计时。上滑取消，滑回可继续录音。助手办事模式会先把识别结果放进草稿，等你确认再交办。
- 打开加号菜单后，点相机才开始取景。移除了应用内原有的 4 张和 10 张选图限制，多图按选择顺序排列，可展开预览、移除和收起。系统相册和模型服务各自的限制仍然适用。
- 修复重开群聊后历史图片变灰、重复点选附件入列两次等问题。图片标注保存失败时保留画面和撤销记录。模型无法读取图片时，普通对话会给出提示并保留本地原图。

## 群聊、定时任务与主动消息

- 可为每位群成员设置分工，暂停某位成员自动发言后仍可单独 @。改善同名和带标点昵称的识别。成员漏回时，可只让该成员重试。
- 可以收藏群里的公开文字消息，为群聊开启免打扰或创建定时任务。可指定助手按一次、每天或每周执行，使用群内近期公开消息，把结果发回原群。可从执行记录定位已发消息。
- 定时任务可在列表和月历中查看。输入「每个工作日上午九点整理待办」这类描述，会先在本机生成可编辑的草稿，核对助手、时间和通知方式后再保存。
- 暂停的任务也能单独运行一次。恢复周期任务会跳过暂停期间错过的时间。执行记录显示触发方式和失败环节，重试保留原记录，后台检查可查看唤醒与省电限制。
- 主动消息可以送到对话、收件箱或两处，系统通知单独控制。关闭某个会话的主动消息后，重新开启时不会补发之前积压的内容。
- 可以为特定约定设置触发短语和送达方式。「牵挂账本」增加送达记录，可回看原文和已打开、已回复、已忽略或已过期等状态。收件箱支持同时按发件人和未读筛选。

## 首页、外观与桌宠

- 在「启动页面 → 首页布局」里可以选择「Muse 经典」。从顶部切换任务、Agent 和群聊，长按底部加号收放快捷入口。首页保留问候和每日总结，也能直接进入今日拾光。
- 「经典三页」的加号会随页面切换，在对话页新建会话、在助手页聚焦输入框、在群聊页建群。「更多」里可以直接打开定时任务。「极简抽屉」把置顶会话放在日期分组前。
- 新增长耳兔桌宠「小沐」。可以在设置里预览眨眼、伸懒腰等动作，也可把搜索和助手管理加到快捷菜单。
- 可分别设置自己和助手的文字颜色，选择智能反色或自定义颜色。心情和思考过程可使用半透明背景。「页面显示」可分别控制拾光未读标记、文件类型图标和外观摘要。
- 下拉菜单在按钮旁展开，滚动到当前选项并用勾选标明。改进页面切换、抽屉、底部面板、照片发送和计划展开的动画，跟随系统动画设置。修复快速重开抽屉时点按无效的问题。
- 设置搜索显示选项路径，可直接定位到匹配项。改善窄屏、大字号、键盘焦点和读屏提示。相识日期可用月历选择，教程可以接着读，反馈可以先存为草稿。

## 记忆、画像和角色

- 记忆中心集中展示「关于我」、近期变化、记忆流、经验与知识、记忆星图。可按助手和空间查看，点星图中的记忆就能核对依据，返回时保留缩放和位置。
- 「小聆眼中的我」会把有原话可查的印象列出来。你可以先看出处，再确认、修正或撤回。已经确认的印象也可以撤销。
- 「长期偏好」可以全局生效，也可以只给指定助手使用。支持设优先级、临时停用、查看原话和恢复旧版本。使用画像时点整行即可选用，编辑和删除收进对应菜单。
- 助手可单独设置空对话的开场白。替换角色指令前可预览完整模板。导入角色卡保存失败后，可以在原预览里重试。
- 角色书支持分册，可把指定分册授权给助手。世界书支持选择助手、输入示例，预演哪些规则会命中。列表会提示哪些已启用条目还没有关联助手。
- 减少普通聊天、助手和群聊重复发送的记忆内容，合并重复的后台整理请求。修复切换助手或空间后旧搜索结果、置顶和星图操作仍可能生效的问题。

## 知识库、阅读和全局搜索

- 知识库可切换书架和列表，按可提问、可阅读、待识别或导入失败查看资料。导入记录能回到目标库和文件夹。停止导入时保留已完成的资料。
- 可按助手调整整库和文件夹权限，也能在导入或阅读时单独关闭一份资料的「供助手查找」。关闭后自己仍可阅读和搜索，助手问答、专题和拾光不再使用这份资料。
- 在知识库里选定助手，可以问一份资料，也可以按当前范围提问。回答旁可打开实际引用的来源。普通聊天、助手和群聊均可一次选入多份资料。
- 阅读器增加目录、正文搜索、高亮、笔记和收藏，可接着上次的位置阅读。搜索结果列出文内多处命中，点选可跳到对应段落，也可把选段带到对话里提问。
- 学习专题支持逐题作答、核对解析和回看原文，显示待复习数与进度。重新生成时，内容未变的题目保留进度。
- 全局搜索增加群聊公开消息、可访问的工作区文件、记忆、计划和收藏。群聊悄悄话不会出现在全局结果里。返回列表时保留查询与位置。

## 模型、联网搜索与本地资源

- 首次设置可以直接添加供应商、打开已有配置或选择默认对话模型。选模型时可跨供应商搜索、收藏、按能力筛选或查看最近使用。切换时标明影响当前会话、助手默认还是全局默认。修复不同供应商的同名模型可能选错的问题。
- 供应商设置可分别检查模型列表、真实回复和流式响应。获取列表失败时可重试，支持的服务也能按模型 ID 手动添加。高级设置新增回复超时、重试次数、间隔和流式显示。
- 遇到请求限流时，会参考服务商给出的等待时间。对已经开始输出、执行过工具或可能产生重复操作的请求，限制自动重发。
- 联网搜索可调整服务回退顺序，查看最近实际使用的服务和结果数。Brave、Serper、SearXNG 和 Bing 可设搜索地区。服务详情可直接试搜，查看标题、摘要和链接。
- 听写设置可录制最长 10 秒的样本，先试听再试转写。云端转写会先确认发送对象。已就绪的离线模型可直接试用，无需切换默认引擎。云端播报音色支持重新获取和手动填写。通话重连时保留静音和手动模式。
- 本地模型按进行中、可下载和已安装分组，支持筛选语音与文本模型。点资源看详情，行尾可单独暂停。改进语音模型断点续传失败后的恢复，修复取消下载时误报网络错误的问题。
- 本机运行环境可查看安装来源、选择适配设备的离线安装包，分别检查 Node.js 和 Python 3。Python 需要安装包含该能力的环境。

## 工作区、速记与创作

- 工作区文件可查看来源、回到关联回复、创建处理清单、加入知识库或交给助手。交给助手时先打开草稿，只授权指定会话在一小时内读取该版本，授权可随时撤回。
- 产物库里的网页、代码和文档可以切换已有版本，定位到生成对应版本的原消息。普通聊天中已生成的 Markdown 表格可单独保存为 CSV。
- 速记支持编辑标签。可从待办清单勾选要交给助手的几项，确认内容和助手后再安排执行。笔记里能回看任务和最近结果。
- 翻译历史可单条删除，也可取回原文、语言和风格重新翻译。改善跨应用快速记录的开关、授权和失败反馈。
- 创作工坊将创作、作品和队列分开。可以套用提示词模板、复用作品参数和仍可用的参考图。提交前会列出供应商、模型、参数、上传内容和可能的费用。
- 区分生成失败、结果待查询、图片未下载完整和链接失效。已保存的图片会保留，可只补下载缺少的部分。重新生成需单独确认，停止本机等待后，服务端可能仍在处理。
- 克隆音色前可以先在本机试听样本，确认上传对象。

## 消息渠道、工具与自动化

- 渠道中心可按联系人或摘要搜索，筛选未读和待处理会话。接入时分别显示账号验证、监听和实际来信。更换绑定助手后，原助手名下的旧对话保留为只读。
- 微信扫码接入时，先核对本次识别到的联系人和回复范围。可以在渠道会话里调整允许回复的联系人或群。接管后暂停该会话的自动回复，交还助手后从新消息开始处理。修复部分 Telegram 绑定恢复和手动重连问题。
- 每位助手可为单个工具选择「使用前确认」「按全局规则允许」或「禁止」。全局限制仍然有效。本机普通对话和助手专聊可在你确认后更改支持的界面显示选项。
- 「资源与工具」可搜索、置顶或查看最近使用的项目。工具详情先列出用途、风险和来源，展开后可查看参数和复制工具 ID。从 GitHub 导入技能时先预览，再确认安装。
- 插件更新会列出保留、移除和新增的权限。新增权限默认关闭，之前拒绝的权限继续保留。技能和插件可查看脱敏的运行记录。
- 扩展了对部分 Operit 工具包的支持。按工具包声明和授权，可使用独立面板、聊天菜单、桌面小组件或模型服务。部分工具包需要 Node.js 环境。
- MCP 详情可查看连接、工具发现、调用及资源读取记录。更换连接目标时，旧的自定义请求头不会带到新目标。「资料连接」可为指定会话单独授权飞书文档或本机文本文件。
- 权限向导分别显示独立无障碍组件的安装、系统授权和连接状态，提示音量下键急停是否可用。使用云端视觉模型前会说明可能发送的屏幕画面和界面摘要。
- 录制示范步骤时，空录制可直接退出，有内容时先核对再保存。终端新增「预览发送」，确认目标对话、命令和输出末尾后再发给 AI。切换对话、清屏或重启会使旧预览失效。

## 数据导入、备份与隐私

- 第三方导入会先识别文件，列出目标助手、会话和消息数。会话与配置可以分开导入。重名会话可跳过或另存副本，已有的同 ID 配置保留本机版本。
- 增加对部分 RikkaHub 数据库备份、Cherry Studio 和 Chatbox 导出文件中会话正文的支持。文件变化后需要重新核对。会话写入失败会回滚本批会话，后续配置导入失败时已保存的会话仍在。
- 本机和普通云备份支持按范围导出并估算大小，可选择符合条件的会话与小图、纯文字速记、旧版纯文本知识资料、助手名称与简介、独立记忆或部分显示设置。完整助手配置、知识库原件和其他附件仍需完整备份。
- 恢复前可核对新增、保留和可替换的数量，再按类别选择处理方式。可手动创建本机数据库快照。WebDAV 和 S3 上传前会显示目标及加密状态，修复切换目标后旧记录可能指向新位置的问题。
- 分享模板按 Markdown、纯文本和 HTML 分页。可以预览哪些字段会随对话分享，包括时间、模型、图片和可见的思考内容。支持分享单条消息的 TXT 正文。分享包含悄悄话的群聊内容前会再次确认。
- 桌面助手小组件默认只显示助手名，可自行开启最近回复。通知历史可按筛选范围导出或标为已读，收回权限后旧记录也遵守新的范围。开启聊天隐私保护后，普通对话发给模型的历史消息也会遮盖可识别的个人信息。
- 存储管理区分数据库与可清理缓存，清理后显示实际释放的空间。
- 可在保存代理设置前测试连接，区分超时、域名解析与代理认证等问题。运行诊断先显示检查结果，点开再看明细。复制和分享 JSON 前可预览同一份脱敏报告，导出 ZIP 单独确认。

---

# Mulin v2.9.0 (English)

Give your assistant a task, keep chatting, and add details as they come to mind. Progress and results come back to the conversation where you started. To revisit a recent discussion, open Daily Highlights and jump from a passage in the digest back to the original message.

## Background tasks for assistants

- Turn on Background tasks in the More menu of a private assistant chat. Once the assistant accepts a task, it can acknowledge it and continue working while you chat. Ask how things are going or add instructions. If several tasks are running, choose which one you mean.
- Tap the status pill at the top to see replies in progress, running tasks and requests for your input. The avatar opens the assistant’s profile. You can also create an assistant directly from the assistant list again.
- Major updates and results return to the original chat. You can switch off progress updates and acceptance reactions separately. Stopping a reply, hiding progress and canceling a task are separate actions.
- Pause, resume or cancel a task, and restart eligible tasks. If an interruption leaves the outcome of an action uncertain, the assistant asks you to check before it repeats the action.
- The assistant can ask you to fill out a form in the conversation. On supported websites, you can take over to sign in or complete a verification step, then explicitly hand control back. Returning from the browser alone does not count as a verified sign-in.
- On supported sites, assistants can check CSV or TSV reports before delivering them. For private sites that require sign-in, you select the file yourself.
- Background tasks, Website actions and Continue tasks automatically are off by default. If you enable automatic continuation, supported terminal jobs can use a verified result to proceed with follow-up steps you agreed to in the original request.

## Plans, teams and deliverables

- Review the objective, scope, steps, deliverables and completion criteria before starting a plan. Save plans to favorites and run eligible plans again after confirming access.
- Plan progress appears above the input field. Tap the title to expand the steps or tap × to hide the plan. Undo immediately or bring it back from More. Work continues, and approvals and questions remain visible.
- Ask to see, hide, pause or start a plan in chat. Select the plan and confirm before execution. Task details show step results, elapsed time, usage and related files.
- When assigning a plan to a team, you can choose an independent reviewer to check members’ work against your criteria. The reviewer can send specific steps back for one round of revisions. Results with insufficient evidence remain open for review.
- You can specify up to three public search queries for a team plan. The report lists sources actually retrieved. Mulin reads back Markdown reports saved to the workspace to verify the write.
- **Restart Context now keeps your chat history.** Start fresh in the current conversation and find earlier messages and plans in chat history and the task dashboard. Clearing the history requires separate confirmation.

## Daily Highlights

- Daily Briefing is now Daily Highlights. Switch between Feed and Digest in the upper right. Swipe left to lift the current page away or right to bring the previous one back. Scroll through longer pieces, adjust type size or switch between light and dark reading modes.
- The digest selects topics from recent conversations, memories and documents the assistant may use. The model can skip thin recaps. Resolved topics appear less often and can return when there is news.
- Long-press an item to see why it appeared, check its sources, save it, archive it, hide it or see fewer similar items for seven days. Filter by unread, archived or hidden items.
- Continue in the original conversation with an editable draft. Your existing text, quotes and attachments are preserved. Check off to-dos in a card and see the change in the original conversation. For cards with a plan, review the excerpts and steps before asking the model to work through them, then read the result on the card.
- Set interests by assistant and memory space, and look up public updates manually. Scheduled searches alongside your digest are off by default. Review the public keywords, provider and possible costs before enabling them.
- Fixed empty recaps taking up space and pages being marked as read too early. Previous items remain available when memory is off or background scheduling is paused.

## Chat, voice and photos

- In a regular chat, compare different replies to the same question and choose which version to continue from. Forking at a message copies the selected branch into a new conversation and keeps the alternative versions in the original.
- Jump to a quoted message and see it briefly highlighted. Pin quick messages and insert them into a draft.
- If a model returns only reasoning, a reaction or tool results, eligible replies get one attempt to fill in the missing answer. You can also request just the reply text using saved results, without running completed tools again.
- An interrupted stream keeps the text already received. Manual recovery creates a separate reply version. Error banners explain the issue first, with relevant options to retry, open provider or MCP settings, or inspect diagnostics.
- New replies no longer pull you to the bottom while you read older assistant messages. Tap the unread count to find the first unread message. Keep typing and sending while a reply is being generated. Tap Use suggestion to put suggested text into an editable draft.
- Regular and group chats now show reasoning and actions together by default. You can separate them in settings. Reasoning summaries in assistant chats are off by default and only show public summaries supplied by the model. Model names and mood have separate display controls. The dedicated copy button for reasoning has been removed.
- Voice input uses the same waveform and timer across all three chat types. Slide up to cancel or back down to continue recording. When giving an assistant a task, review the transcript in your draft first.
- The camera starts only when you choose it from the plus menu. The previous in-app limits of four and ten photos have been removed. Preview, remove or collapse photos in selection order. System pickers and model providers may have their own limits.
- Fixed older group photos appearing gray after reopening a chat and repeated taps adding the same attachment twice. A failed annotation save keeps your edits and undo history. Regular chats explain when a model cannot read an image and keep the local original.

## Groups, schedules and proactive messages

- Assign roles to individual group members. You can still mention a member whose automatic participation is paused. Mentions handle duplicate names and punctuation better. Retry a missing reply for just the member who missed it.
- Save public group text to favorites, mute group notifications and schedule one-time, daily or weekly tasks. The selected assistant uses recent public messages and sends the result to that group. Open the posted message from the run history.
- View scheduled tasks in a list or monthly calendar. A request such as “Review my to-dos every weekday at 9 AM” becomes an editable draft on your device. Check the assistant, schedule and notification settings before saving.
- Run a paused task once without resuming its schedule. Recurring tasks skip missed runs when resumed. History shows the trigger and where a run failed. Retrying keeps the earlier record. Background checks show wake-up and battery restrictions.
- Send proactive messages to the conversation, Inbox or both, with separate notification controls. Turning proactive messages back on for a conversation no longer delivers the backlog from when they were off.
- Set trigger phrases and delivery preferences for individual follow-ups. The Thought ledger now shows delivery history, including the original text and whether an item was opened, answered, ignored or expired. Filter the Inbox by sender and unread status together.

## Home, appearance and desktop pet

- Choose Muse Classic under Startup page → Home layout. Switch between Tasks, Agent and Groups at the top. Long-press the bottom plus button to expand or collapse shortcuts. The greeting and daily summary stay on the home screen, with direct access to Daily Highlights.
- In the three-tab layout, the plus button starts a conversation, focuses the assistant input or creates a group depending on the tab. More includes Scheduled tasks. The drawer places pinned conversations above date groups.
- Meet Xiaomu, a long-eared rabbit. Preview movements such as blinking and stretching in desktop pet settings. Add Search and Manage assistants to the shortcut menu.
- Set separate colors for your text and assistant replies, with automatic contrast or custom colors. Choose a translucent background for mood and reasoning. Toggle the Daily Highlights unread indicator, workspace file icons and appearance summary in settings.
- Drop-down menus open beside their controls and scroll to the checked option. Page transitions, the drawer, sheets, photo sending and plans follow system animation settings. Fixed missed taps when reopening the drawer quickly.
- Settings search shows each option’s path and takes you to the matching control. Improved narrow layouts, large text, keyboard focus and screen reader labels. Use a calendar to set the date you met your assistant. Resume tutorials and save feedback drafts.

## Memory, profiles and characters

- The memory center brings together About me, recent changes, the memory feed, experience and knowledge, and the memory constellation. Filter by assistant and space. Open a memory to check its evidence, then return to the same zoom level and position.
- How the assistant sees me lists impressions you can trace to your own words. Read the source, confirm or correct an impression, withdraw it or undo a confirmation.
- Apply long-term preferences globally or to selected assistants. Set priorities, disable a preference temporarily, check the original wording or restore a previous version. Tap a profile row to select it, or use its menu to edit or delete it.
- Set a greeting for an assistant’s empty conversations. Preview the full template before replacing character instructions. If saving an imported character card fails, retry from the preview.
- Organize character entries into volumes and grant assistants access to selected volumes. In Lorebook, choose an assistant and enter sample text to preview which rules match. The list flags enabled entries that have no assistant assigned.
- Reduced duplicate memory content sent in regular, assistant and group chats, and combined repeated background processing requests. Fixed stale search results, pins and graph actions carrying over after switching assistants or spaces.

## Knowledge bases, reading and search

- Switch between shelf and list views. See which documents are searchable by an assistant, ready to read, awaiting recognition or failed to import. Return to the destination library and folder from import history. Stopping an import keeps completed documents.
- Set library and folder access per assistant. Turn off Allow assistant lookup for a single document during import or while reading. You can still read and search it yourself. Assistant answers, study topics and Daily Highlights respect that choice.
- Pick an assistant to ask about a single document or the current selection. Open cited sources beside the answer. Select several documents at once in regular, assistant and group chats.
- The reader adds a table of contents, in-text search, highlights, notes, bookmarks and reading position. See multiple matches in one document, jump to a passage or bring the selection into a chat as a question.
- Study topics let you answer questions one at a time, check explanations and revisit the original text. See upcoming reviews and progress. Regenerating a set preserves progress for unchanged questions.
- Global search now covers public group messages, accessible workspace files, memories, plans and favorites. Private group messages stay out of global results. Returning to the list preserves the query and position.

## Models, web search and local resources

- Add a provider, open an existing configuration or choose a default chat model during setup. Search across providers, save favorites, filter by capability and see recently used models. The picker shows whether a change affects this chat, the assistant default or the global default. Fixed mix-ups between models with the same name from different providers.
- Test the model list, an actual reply and streaming separately. Retry a failed model list or enter a model ID manually where supported. Advanced settings add reply timeouts, retry count and delay, and streaming display.
- When a provider rate-limits a request, Mulin takes its suggested wait time into account. Automatic retries are restricted after output arrives, a tool runs or a repeated request could cause duplicate actions.
- Reorder search providers for fallback and check the last service used and result count. Choose a search region for Brave, Serper, SearXNG and Bing. Try a query in provider settings and inspect titles, snippets and links.
- Record up to ten seconds in dictation settings, listen locally and try transcription. Confirm the destination before cloud transcription. Try an installed offline model without changing the default. Refresh cloud voice lists or enter a voice manually. Calls retain mute and manual mode after reconnecting.
- Local models are grouped by downloads in progress, available downloads and installed models. Filter by voice or text, tap for details or pause a download separately. Improved recovery when a voice model download cannot resume and fixed misleading network errors on cancellation.
- Check where your runtime came from, choose a compatible offline installer and test Node.js and Python 3 separately. Python requires a runtime that includes it.

## Workspace, notes and creative tools

- Inspect a file’s origin, return to the associated reply, create a checklist, add it to a knowledge base or hand it to an assistant. A handoff opens a draft and grants the selected conversation read access to that version for one hour. You can revoke access at any time.
- Switch between available versions of web pages, code and documents in Artifacts and jump to the message that produced each one. Save a completed Markdown table from a regular chat as a CSV file.
- Edit tags in Quick Notes. Select individual to-dos to hand off, then confirm the content and assistant before scheduling. Check the task and latest result from the note.
- Delete a single translation from history or translate again using its original text, languages and style. Improved permissions, controls and error feedback for taking notes over other apps.
- Media Studio separates creation, saved work and the queue. Use prompt templates or reuse settings and available reference images. Check the provider, model, parameters, uploads and potential charges before submitting.
- Tell a failed generation from a pending result, incomplete download or expired link. Keep saved images and download only the missing ones. Regeneration requires separate confirmation. The provider may continue processing after you stop waiting locally.
- Preview voice samples on your device and check where they will be uploaded before cloning a voice.

## Channels, tools and automation

- Search channels by contact or message summary and filter unread conversations or those needing attention. Setup shows account verification, listening status and incoming messages separately. After reassignment, the previous assistant’s conversations remain read-only.
- When pairing WeChat by QR code, review the recognized contact and reply permissions. Adjust which contacts or groups can receive replies from the channel conversation. Taking over pauses automatic replies for that chat. Once you hand it back, the assistant handles new messages. Fixed issues restoring some Telegram connections and reconnecting manually.
- Set a tool to ask before use, follow the global policy or be blocked for a particular assistant. Global restrictions still apply. In local regular and assistant chats, you can confirm changes to supported app display settings.
- Search, pin or revisit recently used items in Resources and Tools. Tool details show purpose, risks and source first. Expand to inspect parameters and copy the tool ID. Preview a skill from GitHub before installing it.
- Plugin updates list retained, removed and new permissions. New permissions start off and previous denials stay in place. Skills and plugins show redacted run histories.
- Expanded support for selected Operit tool packages. Depending on declared capabilities and permissions, packages can offer panels, chat menus, home screen widgets or model services. Some require Node.js.
- MCP details show connection checks, tool discovery, calls and resource access. Changing the connection target clears the previous custom headers. File connector lets you grant a specific conversation access to a Feishu document or a local text file.
- The permissions wizard distinguishes installation, system authorization and connection status for the standalone accessibility component. It shows whether the volume-down emergency stop is available and explains what screen images and interface summaries may go to a cloud vision model.
- Exit an empty demonstration recording immediately, or review recorded steps before saving. In Terminal, preview the destination conversation, command and end of the output before sending them to AI. Switching conversations, clearing the screen or restarting invalidates an old preview.

## Import, backup and privacy

- Third-party import detects the file format and previews the destination assistant, conversations and message counts. Import chats and settings separately. Skip duplicate titles or save copies. Local settings win when IDs match.
- Added support for reading conversation text from supported RikkaHub database backups and Cherry Studio and Chatbox exports. Changed files require a fresh review. A failed conversation write rolls back the batch. If a later settings import fails, the conversations already saved remain available.
- Choose what to include in a local or standard cloud backup and see the estimated size. Options include eligible chats and small images, text notes, legacy plain-text knowledge documents, assistant names and descriptions, standalone memories and selected display settings. Full assistant configurations, original knowledge files and other attachments require a full backup.
- Before restoring, check how many items will be added, kept or can be replaced. You can also create a local database snapshot manually. WebDAV and S3 uploads show the destination and encryption status. Fixed old backup records pointing to a newly configured destination.
- Sharing templates have separate tabs for Markdown, plain text and HTML. Preview whether timestamps, models, images and visible reasoning will be included. Share a single message as a TXT file. Sharing private group messages requires another confirmation.
- The assistant widget shows only the assistant’s name by default. You can opt in to displaying the latest reply. Export filtered notification history or mark it as read. Permission changes apply to earlier records too. With chat privacy protection enabled, regular chats also mask recognizable personal information in history sent to the model.
- Storage management separates databases from removable cache and shows space actually freed.
- Test proxy settings before saving and distinguish timeouts, DNS errors and proxy authentication problems. Diagnostics show results first, with details on demand. Preview the same redacted report before copying or sharing JSON. ZIP export requires separate confirmation.
