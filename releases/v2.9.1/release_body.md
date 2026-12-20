# Mulin v2.9.1

这次更新把“聊到一半继续处理”的流程做得更完整，也重新整理了今日拾光、助手任务、模型选择和群聊体验。同时修复了一批消息发送、后台运行、附件处理和问题反馈相关的问题。

## 一条消息可以继续聊、继续办

- 长按回复中的一段文字，可以单独开一段新对话，不打断原来的聊天。
- 在新对话里整理出的结论，可以带回原消息的输入框，原有草稿会保留。
- 可以把某条消息交给指定助手处理。发送前能核对消息版本、附件、接手助手和交付位置。
- 助手会先列出准备执行的计划，确认后才开始处理。
- 对回答不确定时，可以请另一位助手复核。复核过程只读取选中的材料，不会直接调用工具。
- 复核结果会回到原消息下方，方便查看共识、分歧和仍需确认的地方。

## 今日拾光加入发现内容

- 今日拾光现在可以在「回顾」和「发现」之间切换。
- 发现页支持公开内容源，也支持添加 HTTPS 的 RSS 或 Atom 订阅。
- 每个空间和助手可以分别设置兴趣、来源和探索比例。
- 文章可以收藏、打开原文，或带着标题和链接交给助手继续聊。
- 可以减少相似内容、屏蔽话题或屏蔽来源。
- 开启自动更新后，可以设置每天更新，也可以限制在 Wi-Fi 下更新。
- AI 导读属于可选功能。导读失败时仍然可以阅读原文。
- 回顾内容保留日期、来源和关联助手，旧内容可以继续聊天或安排任务。

## 助手任务和群聊更清楚

- 助手专聊支持短时间连续发送几句话后合并理解，减少刚说半句就被打断。
- 可以隐藏助手的首页入口，历史消息、任务和主动消息仍会保留。
- 任务历史按待处理、待核对、进行中和已交付分类。
- 进行中的任务可以补充要求，也可以留到下一轮处理。
- 停止任务后，可以查看执行端是否确认、是否已经产生部分结果。
- 助手整理待办时会先列出准备修改的项目，用户可以在执行前调整。
- 团队任务支持改派其他成员重试，并限制助手之间无休止地相互追问。
- 群聊输入栏会显示本次会唤醒的成员和使用的模型。
- 群聊现在可以单独设置是否显示心情卡片和思考过程，不会影响普通聊天。
- 清理群聊输入栏里的重复提示，发送区域更简洁。

## 模型和供应商信息更可靠

- 模型列表会区分服务商声明的能力、已经实测的能力和还没有检查的能力。
- 用户可以覆盖模型的能力标记，模型目录和本地设置会保持一致。
- 测试连接时，模型列表、普通文字回复和流式回复分别显示结果。
- 切换模型后，可以分清下次准备使用的模型和上一次实际回复使用的模型。
- 隐藏模型支持逐个恢复，也支持一次性恢复全部模型。
- 余额查询不会打乱多把密钥的轮换顺序。
- 用量统计支持按时间和来源筛选，也能查看模型排行和首字等待时间。
- 后台任务、失败请求和重试请求产生的用量会更容易区分。

## 阅读、选字和搜索体验调整

- 长按正文选字时，选区使用蓝灰色高亮。
- 拖动选字手柄时会显示放大镜，菜单暂时收起，松手后恢复。
- 复制操作只会复制选中的内容。
- 关闭显示过程后，可以收起常规工具调用、思考过程、模型和用量信息。
- 审批请求、错误和引用来源仍然会保留。
- 很长的回复支持按段展开，长表格可以继续加载更多行。
- 回复完成后，已经展开的正文、表格和代码块会保持展开。
- 调整字号、纸感和对比度时，可以直接预览正文、引用和代码。
- 高对比度和减少动态效果时，会使用更稳定的实色背景。
- 改进中文、日文和韩文正文搜索。
- 离线或只找到部分内容时，会明确提示当前结果范围。
- 设置项支持使用中文或英文关键词搜索。
- 桌面小组件可以直接打开「快速问一句」，旧草稿也更容易找回。

## 图片和附件

- 从加号菜单打开相册时，会优先使用系统照片选择器。
- 普通聊天、群聊、助手专聊和创作参考图都调整了附件选择流程。
- 发送前可以看到附件会以原件、链接还是图片说明交给模型。
- 原件失效、只剩预览、电脑离线或授权撤回时，会分别显示原因。
- 同一条消息里的图片可以逐张设置是否允许辅助识图。
- 修复部分 Android 设备选中文件后无法导入工作区的问题。

## 听写和语音通话

- 听写结果可以先修改草稿再发送。
- 文字整理过标点后，可以恢复原始说法进行对照。
- 开始通话前会检查模型是否支持流式回复，以及语音服务是否可用。
- 打断助手时，可以看到已经播报到的位置。
- 挂断电话后，已经交给助手的后台任务会继续运行。
- 通话记录写入失败时支持重试。
- 可以只删除逐字稿，保留通话时长、摘要和已确认任务。

## 记忆、知识库和文件工作区

- 记忆中心支持分别查看置顶、今天、本周、长期记忆和经验。
- 可以查看记忆来源，存在原文时可以跳回对应消息。
- 暂时读不到置顶记忆时，会保留上一次可用内容。
- 长对话整理时，可以核对压缩前后的消息范围。
- 世界书导入会说明不支持的条件、跳过数量和递归触发限制。
- 导出角色卡前可以预览导出内容，密钥和私人记忆不会随卡导出。
- 收藏支持核对来源会话和当时的回复版本。
- 卡片支持继续使用原卡、另存副本和从回收站恢复。
- 知识库文档重新打开时，会核对标注所在段落，减少文档更新后的错位。
- 文本文件支持查看历史版本、比较改动、恢复旧版和另存副本。
- 工作区授权会区分单个文件和整个目录，发送前会再次检查授权是否有效。
- 大目录浏览会保留翻页位置，搜索范围不完整时会明确提示。

## 消息发送和稳定性修复

- 发送中断后，可以在原位置核对待发内容，再确认重发。
- 已经输入的草稿不会被重试操作覆盖。
- 交办创建新对话后，如果第一条消息没有送达，可以单独补发。
- 已经送达的消息不会因为重新打开页面再次发送。
- 修复部分 OpenAI 兼容服务返回 HTTP 400 的问题。
- 清理历史消息中没有实际内容的工具调用记录，兼容自定义请求模板。
- 模型明确拒绝回复时，会提示调整问题，避免自动重复请求。
- 修复部分 Gemini 工具参数无法识别的问题。
- 修复人格卡、提示词和对话模板在部分请求中没有生效的问题。
- 修复部分设备从最近任务划掉应用后，后台保活服务超时崩溃的问题。
- 放宽部分设备上的内部资源限制，减少长会话和大量记忆关系加载时的无谓降级。
- 重做全应用按钮按压反馈，改为轻微缩放和柔和压感，移除生硬的黑白边缘光晕。
- 普通聊天顶栏支持消息滑入后方的渐进毛玻璃效果。
- 助手跟进胶囊、计划卡和输入栏保持一致宽度。
- 首页牵挂小笺改为轻量排版，减少突兀的白色卡片。
- 今日拾光底层叠纸阴影会跟随当前主题色变化。
- 首次启动欢迎页只有底部继续按钮可以推进，减少整页误触跳过引导的情况。
- 移除聊天壁纸下快捷按钮和消息“更多”按钮的反差衬底，让按钮直接融入壁纸。
- 新增发送前模型提示开关，默认显示提示。模型缺失和授权失效等必要错误不受该开关影响。

## 问题反馈更可靠

- 「提交问题」和「体验反馈」支持附带截图与脱敏日志。
- 修复带截图或日志时，部分标准 HTTP 客户端被服务端错误拒绝的问题。
- 反馈服务不可用时会显示为服务不可达，避免误报成内容被拒绝。
- 网络失败时会保留反馈草稿，之后可以继续重试。
- 反馈接收成功后会生成回执，通知邮件也会异步发送。
- 本版没有新增 Android 权限。

---

# Mulin v2.9.1 (English)

This update makes it easier to continue working from an existing message. It also refreshes Daily Highlights, assistant tasks, model selection and group chats, while fixing message delivery, background execution, attachments and feedback reporting.

## Continue from a message

- Long-press part of a reply to open a separate conversation without interrupting the original chat.
- Bring a conclusion from the new conversation back to the original composer while keeping any existing draft.
- Hand a message to a selected assistant. Review the message version, attachments, assistant and delivery destination before sending.
- The assistant prepares a plan and waits for confirmation before starting.
- Ask another assistant to review an answer. The reviewer reads only the selected material and cannot call tools directly.
- Review results appear below the original message with agreements, disagreements and open questions.

## Discover content in Daily Highlights

- Switch Daily Highlights between Recap and Discover.
- Choose public content sources or add RSS and Atom subscriptions over HTTPS.
- Set interests, sources and exploration levels separately for each assistant and space.
- Save an article, open the original or take its title and link into a conversation.
- See fewer similar items, block topics or block sources.
- Allow daily updates and restrict automatic updates to Wi-Fi when needed.
- AI reading notes are optional. The original article remains available if notes fail.
- Recap items keep their dates, sources and associated assistants, so older content can become a new conversation or task.

## Clearer assistant tasks and group chats

- Short consecutive messages in an assistant chat can be understood together, giving you time to finish a thought.
- Hide an assistant from the home screen while keeping its history, tasks and proactive messages.
- Task history is grouped by needs attention, needs review, running and delivered.
- Add instructions to a running task or save them for the next round.
- After stopping a task, check whether the execution side confirmed and whether partial results already exist.
- Review the items an assistant plans to change before it edits your to-do list.
- Retry a team task with another available member and limit repeated assistant-to-assistant follow-ups.
- The group composer shows which members will be woken and which model will be used.
- Group chats have independent switches for mood cards and thinking process display.
- Removed duplicate prompts from the group composer to keep the sending area clean.

## More reliable model and provider information

- Model lists distinguish provider-declared, tested and unchecked capabilities.
- Override capability markers while keeping the local settings and model catalog consistent.
- Connection tests report model-list, text-reply and streaming-reply results separately.
- After switching models, see which model is prepared for the next message and which model answered the previous one.
- Restore hidden models individually or all at once.
- Balance checks no longer disturb the rotation order of multiple keys.
- Filter usage by time and source, and view model rankings and first-token wait times.
- Usage from background tasks, failed requests and retries is easier to distinguish.

## Better reading, selection and search

- Selected text uses a blue-gray highlight.
- A magnifier follows the selection handle while the menu temporarily hides and returns after the drag ends.
- Copy includes only the selected text.
- Hide routine tool calls, thinking, model details and usage information with the process display switch.
- Approval requests, errors and citations remain visible.
- Expand very long replies by section and load more rows in long tables.
- Expanded text, tables and code blocks stay open after streaming finishes.
- Preview body text, quotes and code while adjusting font size, paper texture and contrast.
- High contrast and reduced motion use more stable solid backgrounds.
- Improved search within Chinese, Japanese and Korean text.
- Offline or partial results now show their current scope clearly.
- Find settings with Chinese or English keywords.
- Open Quick Ask from the home-screen widget and recover earlier drafts more easily.

## Photos and attachments

- The system photo picker is tried first when opening the gallery from the plus menu.
- Attachment selection is refined for regular chats, group chats, assistant chats and creative references.
- Before sending, see whether an attachment will be provided to the model as an original file, a link or an image description.
- Separate notices explain when the original is unavailable, only a preview remains, a computer is offline or access has been revoked.
- Choose vision assistance separately for each image in a message.
- Fixed an issue that prevented selected files from being imported into the workspace on some Android devices.

## Dictation and voice calls

- Edit dictated text before sending it.
- Restore the original wording after punctuation cleanup for comparison.
- Before a call, check whether the model supports streaming replies and whether the speech service is available.
- See how far the assistant had been played when an interruption occurs.
- Tasks already handed to the assistant continue after a call ends.
- Retry saving a call record when writing fails.
- Remove only the transcript while keeping the duration, summary and confirmed tasks.

## Memory, knowledge and file workspaces

- Browse pinned, today, this week, long-term and experience memories separately.
- Inspect memory sources and jump back to the original message when available.
- Keep the last usable pinned-memory copy when it is temporarily unavailable.
- Review which messages are covered before and after long-conversation condensation.
- World-book imports explain unsupported conditions, skipped entries and recursion limits.
- Preview character-card exports. Keys and private memories stay out of exported cards.
- Check the source conversation and reply version behind a saved item.
- Continue using a card, save a copy or restore a deleted card from the recycle bin.
- Reopened knowledge documents verify the paragraph behind an annotation to reduce drift after updates.
- View, compare, restore and save text-file versions.
- Workspace authorization distinguishes individual files from entire directories and is checked again before sending.
- Large-directory browsing keeps its page position and reports incomplete search coverage.

## Message delivery and stability fixes

- Review interrupted messages in place before confirming a retry.
- A retry no longer overwrites text already written in the composer.
- If a handoff created a conversation but its first message did not arrive, retry that message separately.
- Reopening a page does not resend a message that already arrived.
- Fixed HTTP 400 responses from some OpenAI-compatible services.
- Empty historical tool-call records are removed before sending, including with custom request templates.
- When a model explicitly blocks a reply, Mulin asks you to revise the request instead of retrying automatically.
- Fixed some Gemini tool arguments that were not recognized.
- Fixed cases where persona cards, prompts or conversation templates were not applied to some requests.
- Fixed background keep-alive timeouts after the app was swiped away from Recents on some devices.
- Relaxed unnecessary internal resource restrictions to reduce avoidable degradation during long chats and dense memory loading.
- Rebuilt button press feedback around subtle scaling and soft pressure, removing harsh black and white edge glows.
- Regular chat headers now use progressive blur as messages slide behind them.
- Assistant follow-up pills, plan cards and the composer keep the same width.
- The home care note now uses a lighter layout with less visual weight from white cards.
- Daily Highlights corner layers follow the current theme accent color.
- The first-run welcome screen now advances only from its bottom Continue button, reducing accidental skips.
- Quick actions and the message More button no longer use a contrasting backing over chat wallpapers.
- Added a setting to show the model disclosure before sending. It is enabled by default. Required errors such as a missing model or expired authorization remain visible.

## More reliable feedback reporting

- Experience feedback and issue reports support screenshots and sanitized debug logs.
- Fixed requests with screenshots or logs being rejected by the server because of standard HTTP client headers.
- An unavailable feedback service is reported as unavailable instead of being shown as rejected content.
- Failed network requests keep the feedback draft available for another attempt.
- Accepted feedback receives a receipt, and notification email is sent asynchronously.
- This release adds no Android permissions.
