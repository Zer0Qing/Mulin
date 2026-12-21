# Mulin v2.9.12

助手说完「我先去查一下」之后，任务还会继续。你可以随时问进度、补充要求，或回到原对话接着处理。需要登录、授权或确认结果时，助手会告诉你下一步需要做什么。

现在可以直接在聊天里整理记忆，从抽屉进入助手专聊，也可以在应用里下载和安装更新。新版 Ubuntu 运行环境 R3 提供 Python 3.12、pip 和 Node.js。

## 更新前先看这里

- 从上一个公开版 v2.9.1 升级，下面列出了这段时间所有面向用户的变化。
- 正在使用 v2.9.11 测试版的用户，可以在设置里点「检查更新」获取 v2.9.12。保留原应用，直接覆盖安装即可。
- 本次修正了连续交办任务后立即询问进度时，助手可能漏掉刚提交任务的问题。
- 修复了部分登录失败和密钥为空的诊断说明被误遮盖的问题。实际密钥、登录凭据和验证码仍受保护。
- 安装应用更新和更新 Ubuntu 运行环境需要分别确认。已有自定义运行环境会保留。

## 助手可以一边回复，一边继续办事

- 助手执行较长任务时，可以先告诉你准备做什么，再继续调用工具和处理任务。
- 修复助手发出第一段进度说明后，就提前结束整个任务的问题。
- 工具实际运行超过 8 秒时，可以显示临时进度提示，减少长时间没有正文的情况。
- 可以直接询问助手「现在进度怎么样了」「做到哪一步了」，查看当前任务的执行情况。
- 查询进度不会停止正在生成的回复，也不会清除任务进度或重新派发任务。
- 同时存在多个任务时，会先让你确认想查看哪一个。
- 可以在任务执行期间继续补充要求，助手会根据当前任务状态处理。
- 进一步区分正在执行、等待用户确认、等待网页操作、执行超时、主动停止和结果未知等状态。
- 任务转入后台后，会在原对话中保留对应提示。
- 改进任务完成后的回执，让你更容易了解实际完成了什么、还有哪些问题需要处理。
- 修复部分任务恢复后重复提醒、重复提交或错误关联到其他对话的问题。
- 系统通知发送失败时，仍然可以在应用内找到需要处理的事项。

## 普通聊天支持更可靠的后台运行和中断恢复

- 普通聊天生成回复时，切换页面或暂时离开应用，可以保留正在进行的回复。
- 返回原对话后，继续显示已经生成的正文和执行过程。
- 切换到其他会话时，不会误停原会话正在等待的工具审批。
- 应用意外退出后，可以恢复已经保存的部分回复和中断状态。
- 发送「继续」或「请继续」，可以从对应的中断位置接着处理。
- 恢复时会核对原来的会话、助手、空间、消息分支和回复轮次，避免接错任务。
- 简化中断恢复提示，移除面向普通用户的技术性恢复面板。
- 修复已经完成的回复被旧任务状态重新标记为生成中的问题。
- 修复插话、停止和重新发送时，部分正文丢失或重复出现的问题。
- 如果上一条回复尚未保存完成，会先完成必要的保存，再处理新消息。
- 已经执行但无法确认结果的外部操作，不会直接重新执行。

## 可以直接通过聊天管理记忆

现在可以像正常聊天一样，让助手帮你查看、修改和整理已经授权的记忆。

下面是一些可以直接发送给助手的消息。

- 「你现在记得我哪些事情？」
- 「把你记错的那条偏好改一下。」
- 「帮我看看有没有重复的记忆，先不要修改。」
- 「这条记忆以前是什么内容？」
- 「恢复到上一个版本。」
- 「帮我整理一下目前的长期记忆。」

本次新增和完善了以下能力。

- 支持分页查看记忆、查看指定记忆和查询记忆统计。
- 支持修改记忆、查看历史版本和恢复旧版本。
- 支持查找重复记忆、合并候选内容、整理和编译记忆。
- 支持管理记忆置顶状态和相关偏好。
- 涉及重要修改时，助手会先展示准备执行的操作，等待确认。
- 明确要求只查看、只统计或不要修改时，会限制记忆写入。
- 修改完成后，会根据实际保存结果返回回执。
- 记忆发生变化、权限被撤回或助手已经切换时，过期的修改请求不会继续执行。
- 改进不同助手、空间和记忆权限之间的数据隔离。
- 修复部分记忆修改失败后状态不同步，以及重新打开应用后历史版本不一致的问题。
- 默认助手会自动获得本次新增的系统记忆管理工具。已经手动调整的工具和权限设置会继续保留。

## MCP 登录、网页接管和第三方服务授权

- 助手遇到需要登录的 MCP 服务时，可以引导你完成授权。
- 支持识别 OAuth 登录、权限不足、第三方账号关联和本地命令配置等不同情况。
- 授权前可以核对服务地址、登录域名和申请的权限。
- 需要网页登录时，可以交由用户在系统浏览器中完成操作。
- 用户接管网页期间，助手会暂停对应的浏览器自动操作。
- 授权完成后，可以重新检查服务连接，并在条件允许时接续原任务。
- 支持取消授权流程、处理过期请求、撤销授权和重新连接。
- 修复部分 MCP 服务登录后仍无法正常调用工具的问题。
- 修复部分 Android 设备无法正确识别 MCP 登录请求的问题。
- 登录授权与具体助手和服务绑定，切换助手后不会直接沿用其他助手的审批。
- 默认开启 MCP 登录引导工具，第三方服务仍需要用户自行授权。

## 工具执行更安全、更可靠

- 改进助手查找工具时的可用性判断，减少找到工具却无法实际调用的情况。
- 工具列表会结合当前助手、权限、设备和服务连接状态进行筛选。
- 修复部分不支持工具调用的模型仍然尝试执行工具的问题。
- MCP 工具发生变化后，会重新核对需要审批的操作及其参数。
- 改进工具审批卡片，过期请求不再保留可执行的批准按钮。
- 重新打开页面不会重置已经开始的审批倒计时。
- 当你明确要求「零预算」「不付费」「不充值」时，会限制可能产生费用或无法核实费用的外部操作。
- 对外部提交、发送和写入操作增加重复执行保护。
- 区分操作尚未发送、执行失败、执行超时和结果未知。
- 修复部分空结果被错误识别为成功，以及显示结果和实际执行记录不一致的问题。
- 网络断开、应用重启或更换助手后，结果未知的操作仍会保留保护状态。
- 改进工作区文件、工具输出和技能资源的访问范围检查。
- 修复部分网页读取失败后，错误地将原始请求内容交给其他搜索服务的问题。
- 改进时区信息和本地时间的处理。
- 读取通知和发送通知分别检查对应权限。

## 聊天界面与思考过程重新调整

- 「思考中」「写作中」「协作中」等状态使用独立的顶部状态区域。
- 状态变化时，尽量保持对话正文和消息气泡的位置稳定。
- 改进长状态文字、大字号和窄屏下的显示，减少文字裁切和按钮重叠。
- 重新整理思考过程和工具调用记录，支持折叠、展开和查看每一步的详细内容。
- 连续执行的同类搜索和网页操作可以合并展示。
- 查找工具的过程也会归入对应的执行记录。
- 已完成的历史思考过程默认收起，正在进行的思考可以自动展开。
- 新增「思考过程中展示结果」选项，默认关闭。关闭后仍可查看工具步骤、参数和失败原因。
- 折叠执行过程时，需要处理的审批、错误和交付内容仍然保留。
- 消息头像紧邻第一段实际可见的内容，减少空白和重复头像。
- 修复执行过程遮挡回到底部按钮的问题。
- 改进流式 Markdown 渲染，减少回复生成期间的闪烁、重复播放和布局跳动。
- 按句拆分消息时，更好地保留链接、代码、表格、列表和公式的完整性。
- 改进长文本选取，消息滚出当前屏幕后仍可保留正在操作的选区。
- 思考和心情区域默认关闭原有的半透明背景，可在设置中重新开启。

## 首页、抽屉和助手专聊

- 恢复抽屉中的助手专属对话入口，显示在主导航和普通历史会话之间。
- 助手入口显示头像、名字、选中状态和未读提示。
- 点击助手入口可以直接进入对应的专属对话。
- 即使普通聊天尚未加载助手列表，仍然可以从抽屉进入助手专聊。
- 隐藏助手的首页展示后，会保留通用的「主助手」入口，不在抽屉中显示其个人信息。
- 抽屉模式默认记住上次停留的助手专聊。上次停留在普通对话时，重新进入会打开新对话。
- 通知、搜索、小组件等明确指定的跳转仍然优先。
- 抽屉普通对话标题按整个屏幕居中。
- 默认只显示对话标题，可以在「设置 → 外观 → 页面显示」中开启标题下方的模型名称。
- 搜索和更多按钮合并为统一的胶囊样式。
- 缩小抽屉普通对话顶部的遮罩范围，改为渐隐效果。
- 助手头像和名字跟随输入法的展开与收起同步变化，两侧操作按钮保持固定。
- 点击助手头像或名字进入详情页时，增加头像共享转场，返回时自然回到原位置。
- 修复部分情况下切换助手后，头像过渡动画错误关联的问题。
- 调整底部三 Tab 导航的选中背景宽度和滑动动画。
- 改进置顶会话拖动排序、取消拖动和保存失败时的位置恢复。

## 小应用有了更直接的入口

- 在助手对话的加号菜单和右上角更多菜单中，都可以直接打开「小应用」。
- 可以快速使用今日概览、专注计时等已有小应用。
- 可以把对话中常用的交互卡片固定到小应用，之后再次打开使用。
- 改进小应用和助手跟进页面的时间及刷新状态显示。
- 在项目 README 中补充小应用的介绍和使用方法。

## 输入栏、语音输入和语音通话

- 重新调整普通聊天和助手专聊的输入栏样式，使用更轻的背景、边框和主题配色。
- 输入栏上方的「下次发送将使用」提示与输入栏保持同宽，展开和收起时同步变化。
- 新增发送前模型提示开关。关闭提示后，模型缺失和工作区授权失效等必要错误仍会显示。
- 输入栏收起时，长按麦克风说话，松手发送。
- 输入栏展开后，可以点按一次开始录音，再点按一次结束并发送。
- 录音期间收起键盘，不会改变当前录音的结束方式。
- 改进 Android 系统语音识别的兼容性，支持系统内联识别和系统识别界面。
- 修复录音取消、切换会话或权限变化后，旧识别结果错误发送的问题。
- 语音通话可以选择支持实时双向语音的兼容模型。
- 使用登录方式接入的聊天模型，也可以通过语音转文字、模型回复和语音朗读进行对话。
- 普通聊天模型的语音对话模式不提供实时屏幕共享。实时通话仍取决于对应服务的接口与授权。
- 通话界面使用当前助手的头像，没有自定义头像时使用默认助手形象。

## 设置页面重新整理

- 重新划分设置目录，整理外观、对话与助手、模型与媒体、工具与自动化、数据与隐私、网络与连接等入口。
- 重新设计「聊天与输入」页面，按输入交互、回复与上下文、消息显示、工具与卡片、聊天资源、性能与缓存等用途进行分组。
- 设置搜索可以直接定位到具体开关、输入框或操作按钮。
- 全局搜索和设置搜索统一使用新的设置目录和跳转方式。
- 支持通过旧版设置名称、常用说法和多语言关键词查找设置。
- 返回搜索结果时保留原来的浏览位置。
- 改进大字号和窗口变化时的搜索定位，减少跳到错误位置的问题。
- 需要先开启其他功能的选项，会说明依赖关系。点击搜索结果不会擅自修改设置。
- 更清楚地区分全局、当前助手、当前会话和群聊设置的影响范围。
- 可以分别调整界面字号、消息字号、消息间距和阅读效果。
- 设置预览支持模拟工具审批，不会实际执行工具或改变权限。
- 改进表情包导入预览、使用频率和清空确认。
- 重新整理联网搜索、浏览器、代理、设备连接、MCP、工具审批和插件管理入口。
- 修复语音配置刷新时覆盖尚未保存的编辑内容的问题。
- 设置加载失败后可以重新读取，部分保存操作会进一步核对实际写入结果。
- 修复快速切换页面或重复点击时，保存结果显示在错误位置的问题。
- 改进首次启动、欢迎页和从本地或云端恢复备份后的返回流程。

## 助手管理、渠道中心和主动提醒

- 渠道中心进入后直接显示当前助手的渠道，可以通过顶部切换助手。
- 渠道中心记住上一次选择的助手，重新进入时优先显示对应渠道。
- 从助手详情进入渠道中心时，会直接定位到该助手。
- 没有绑定渠道的助手也可以直接选择平台并开始配置。
- 修复快速切换助手、绑定或解绑渠道时，旧操作覆盖新选择的问题。
- 改进渠道接管聊天的阅读位置、未读判断和新消息跳转。
- 改进收件箱、助手私信和任务之间的跳转，可以分别查看原始消息和执行任务。
- 重新整理助手约定、默认助手术语、助手记忆和主动提醒的设置。
- 选择提醒发送者时，会明确显示由哪位助手发送。
- 已删除或停用的提醒助手不会被自动替换成其他助手继续发送。
- 手动测试提醒前，会说明可能调用模型、消耗额度和发送通知。
- 修复升级、切换语言或恢复备份后，用户手动修改的助手名字被覆盖的问题。
- 移除对话里程碑系统，包括自动生成的聊天次数、陪伴天数提醒及相关展示。已有聊天记录、用户创建的目标和手动提醒继续保留。

## 备份、恢复与收藏保护

- 修复部分 Muse 时期的旧版备份导入失败并自动回滚的问题。
- 兼容部分旧备份中已经失去所属会话的历史关联记录，恢复时会提示跳过的数量。
- 修复本地恢复备份时进度条长时间不更新的问题。
- 手动备份会记住「包含供应商密钥」的选择，默认关闭。
- 导出包含密钥或检测到敏感凭据的备份时，需要设置备份密码。
- 自动云备份的安全策略保持不变。
- 本地恢复前可以核对恢复范围，以及合并导入和覆盖恢复的区别。
- 改进选择性恢复，减少未选择的设置被一并覆盖的情况。
- 恢复预览后数据发生变化时，会重新检查冲突，避免按照过期预览写入。
- 改进普通收藏、纯图片收藏、共享图片、附件和草稿的备份与恢复。
- 修复部分旧版草稿中的损坏图片导致整份备份无法导入的问题。
- 避免旧备份错误关联到本机已有的同名图片。
- 备份或附件未能完整写入时，保留原有备份和本机数据。
- 改进恢复中断后的回滚和重新启动检查。
- 修复助手回复重试、取消和保存过程中可能产生重复消息或影响原收藏的问题。
- 改进收藏阅读、返回和归档对话的操作反馈。

## 应用内更新与新版运行环境

- 新增应用内更新下载和安装流程，可以直接查看版本更新内容。
- 自动匹配当前设备适用的安装包架构。
- 支持后台下载、进度通知、失败重试和稍后安装。
- 加速下载线路不可用时，可以自动切换到 GitHub 直连。
- 下载完成后检查应用签名，并在提供校验摘要时核对 SHA-256。
- 可以忽略指定版本，也可以前往官网下载。
- 检查应用更新时，同时检查已安装的官方 Ubuntu 运行环境是否有新版本。
- 运行环境更新需要用户确认，支持稍后处理和后台下载。
- 自定义运行环境不会被自动替换。

### Ubuntu 运行环境 R3

- 新增 Python 3.12.3 和 pip 24.0。
- 包含 Node.js 24.22.1 和 npm 11.19.1。
- 提供 ARM64 和 x86_64 两种运行环境。
- 修复旧版运行环境安装后提示「未找到 Python 3」的问题。
- 本机缺少运行环境时，助手会提示安装。已经确认未启动的脚本不会再被标记为「结果未知」。
- 提供多条外部下载线路，根据实际连接速度选择下载来源。
- 改进线路超时、下载来源检查和安装包完整性校验。
- 移除主应用中重复打包的旧版 Python 资源，运行环境继续按需下载安装。

## 今日拾光、知识库和阅读体验

- 从今日拾光继续聊天时，可以编辑准备发送的内容并选择接手助手。
- 修复原助手已不可用时，继续聊天错误关联到其他助手的问题。
- 改进今日拾光刷新结果、记忆关闭和定时更新暂停时的状态提示。
- 修复日报滑动或切换期间误触其他页面操作的问题。
- 改进知识库文档加载、刷新失败和重新读取。
- 从搜索结果打开文档时，优先定位到匹配内容。
- 用户已经手动翻页后，迟到的搜索结果不会再强制跳转。
- 删除知识库文档前重新核对目标，避免误删已经替换的文档。
- 图片预览支持以双击位置为中心放大和还原。
- 改进图片缩放后的拖动范围，以及图片浏览和页面滑动之间的手势衔接。
- 修复部分 HTML 预览、文件打开和页面返回时的状态问题。

## 隐私与数据安全

- 加强验证码、登录凭据、授权参数和敏感通知的识别与保护。
- 改进聊天导出、通知历史、工具记录、记忆、调试日志中的敏感信息处理。
- 修复部分验证码经过转义、分段或嵌套后未被正确识别的问题。
- 减少普通数字、年份、订单号和时间戳被错误识别为验证码的情况。
- 读取通知会重新检查当前授权状态，避免撤销权限后继续保存旧通知。
- 通知刷新失败或部分记录未保存时，会显示实际处理结果。
- 加强 OAuth 登录凭据的加密存储、保存核对和旧数据兼容。
- 修复部分删除服务、撤销授权和清理配置时，操作结果显示不准确的问题。
- 应用内更新增加下载、校验结果和安装按钮点击统计，使用按月轮换的随机标识。
- 本版没有新增 Android 权限。

## 界面细节与其他修复

- 统一常用输入框、搜索框和选择控件的样式，减轻厚重的灰色背景。
- 修复助手提示词编辑页面的输入框、模板按钮和说明文字挤在一起的问题。
- 下拉菜单根据实际点击位置选择左侧或右侧展开，并根据可用空间调整位置。
- 下拉选中项使用更轻的背景和边框，保留右侧勾选。
- 改进弹窗、底部面板、列表、卡片和开关的按压及过渡动画。
- 底部面板的背景遮罩跟随拖动和关闭进度变化。
- 改进系统返回手势与输入法、弹窗和对话页面之间的衔接。
- 默认助手头像跟随明暗主题变化，用户自定义的头像保持原样。
- 改进深色模式、高对比度、减少动态效果和大字号适配。
- 修复部分群聊回复显示、成员模型选择和错误提示问题。
- 修复 GPT-6.2 Sol 使用 Responses 接口时，因不支持 `temperature` 参数而返回 HTTP 400 的问题。
- 完善西班牙语和英语本地化，修复部分设置、工具目录、诊断信息和动态文案未正确翻译的问题。
- 更新应用服务地址、官网链接、使用指南及多语言 README。
- 改进自动化测试、翻译检查、代码质量检查和发布验证流程。

## 感谢贡献

感谢 [José Luis Farías](https://github.com/joselofarias-byte) 对本次更新的贡献。

- [#21](https://github.com/Zer0Qing/Mulin/pull/21) 完善西班牙语及英语本地化和相关回归检查。
- [#22](https://github.com/Zer0Qing/Mulin/pull/22) 修复 GPT-6.2 Sol 的 Responses 请求兼容性问题。

---

# Mulin v2.9.12 (English)

When an assistant tells you “I'll check that,” it can keep working. Ask for progress, add instructions or return to the original chat to pick up where you left off. When a step requires sign-in, authorization or a result check, the assistant explains what you need to do next.

Manage memories in chat, open assistant conversations from the drawer and download updates right inside Mulin. The new R3 Ubuntu runtime includes Python 3.12, pip and Node.js.

## Before you update

- If you're upgrading from v2.9.1, the previous public release, the sections below cover the user-facing changes since then.
- If you're using a v2.9.11 test build, select Check for updates in Settings to get v2.9.12. Install it over your existing app without uninstalling first.
- Fixed a timing issue that could leave newly submitted tasks out of the progress report when you asked immediately after sending several requests.
- Fixed diagnostic messages about failed sign-in or missing API keys being masked unnecessarily. Actual keys, credentials and verification codes remain protected.
- You confirm the app update and the Ubuntu runtime update separately. Custom runtimes are preserved.

## Assistants can reply and keep working

- For longer tasks, an assistant can tell you what it plans to do, then continue using tools and working on the task.
- Fixed a problem that could end a task immediately after the first progress message.
- When a tool has been running for more than eight seconds, a temporary progress message can appear so the conversation does not stay blank.
- Ask “How is it going?” or “Which step are you on?” to check the current task.
- Checking progress keeps the reply running, preserves progress and avoids dispatching the task again.
- If several tasks are active, you will be asked which one you mean.
- You can add instructions while work is in progress. The assistant handles them according to the current task state.
- Status messages distinguish work in progress, pending confirmation, waiting for you to use a website, timeouts, manual stops and unknown outcomes.
- When a task moves to the background, a notice stays in the original conversation.
- Completion reports make it clearer what actually finished and what still needs attention.
- Fixed duplicate reminders, repeated submissions and tasks reconnecting to the wrong conversation after recovery.
- Items that need your attention remain available in the app if a system notification fails.

## More reliable background replies and recovery in regular chats

- A reply can stay active when you switch screens or briefly leave the app.
- Returning to the conversation brings back the text and steps generated so far.
- Switching chats no longer accidentally cancels a pending tool approval in the previous chat.
- If the app exits unexpectedly, it can restore saved reply text and show where work stopped.
- Send “Continue” or “Please continue” to pick up the interrupted reply.
- Recovery checks the original conversation, assistant, space, message branch and reply turn to find the right task.
- Simpler recovery prompts replace the technical recovery panel.
- Fixed stale task updates that could mark a completed reply as still generating.
- Fixed missing or duplicated text when you interrupt, stop or resend a message.
- If the previous reply is still being saved, the app finishes the necessary writes before handling your next message.
- External actions with unconfirmed outcomes are not automatically repeated.

## Manage memories directly in chat

Ask your assistant to show, correct or organize memories you have given it access to.

Here are some messages you can send.

- “What do you remember about me?”
- “Correct the preference you got wrong.”
- “Look for duplicate memories. Don't change anything yet.”
- “What did this memory say before?”
- “Restore the previous version.”
- “Help me organize my long-term memories.”

This release adds and improves the following capabilities.

- Browse memories by page, inspect individual entries and ask for memory statistics.
- Edit memories, review revision history and restore an earlier version.
- Find duplicates, merge selected entries, organize memories and compile them.
- Manage pinned memories and related preferences.
- For significant changes, the assistant shows the proposed action and waits for confirmation.
- Requests to view or count memories only, or to leave them unchanged, restrict writes.
- After an edit, the assistant reports what was actually saved.
- A pending edit is invalidated if the memory changes, access is revoked or you switch assistants.
- Improved isolation across assistants, spaces and memory permissions.
- Fixed inconsistent state after failed edits and mismatched revision histories after reopening the app.
- The default assistant receives the new built-in memory tools automatically. Manual tool selections and permission choices are preserved.

## MCP sign-in, browser handoff and third-party authorization

- The assistant can guide you through authorization when an MCP service requires sign-in.
- It can distinguish OAuth sign-in, missing permissions, third-party account linking and local command configuration.
- Review the service address, sign-in domain and requested permissions before granting access.
- You can complete web sign-in yourself in the system browser.
- The assistant pauses automation on the page while you are in control.
- After authorization, you can recheck the connection and resume the original task when it is safe to do so.
- You can cancel sign-in, handle expired requests, revoke access and reconnect.
- Fixed cases where MCP tools remained unavailable after sign-in.
- Fixed MCP sign-in requests going unrecognized on some Android devices.
- Authorization is tied to the assistant and service. Switching assistants does not carry over another assistant's approval.
- MCP sign-in guidance is enabled by default. You still decide which third-party services to authorize.

## Safer, more reliable tool use

- Improved tool discovery so assistants are less likely to select a tool they cannot use.
- Tool lists take the current assistant, permissions, device and service connections into account.
- Fixed attempts to run tools with models that lack tool support.
- When an MCP tool changes, the app rechecks the operation and parameters that require approval.
- Expired requests no longer offer an active approval button.
- Reopening a screen does not restart an approval countdown.
- Explicit instructions such as “no budget,” “don't pay” or “don't add credit” restrict external actions that could incur charges or have an unverified cost.
- Added safeguards against duplicate submissions, sends and writes to external services.
- The app distinguishes unsent actions, failures, timeouts and unknown outcomes.
- Fixed empty results being treated as success and discrepancies between displayed results and execution records.
- Protections for actions with uncertain outcomes persist across disconnects, app restarts and assistant changes.
- Improved access checks for workspace files, tool output and skill resources.
- Fixed cases where a failed page read could pass the original request to another search service.
- Improved handling of time zones and local time.
- Reading and posting notifications now have separate permission checks.

## Chat layout and reasoning steps

- Thinking, Writing and Collaborating now have their own status area at the top.
- Status changes are less likely to move the conversation or its message bubbles.
- Long status messages, large text and narrow screens have fewer clipped labels and overlapping buttons.
- Expand and collapse reasoning and tool history, or inspect each step in detail.
- Consecutive searches and web actions of the same kind can appear together.
- Tool lookups appear with the operation they belong to.
- Completed reasoning sections start collapsed. Active reasoning can expand automatically.
- The new “Show results in reasoning” option is off by default. Steps, arguments and reasons for failures remain available.
- Approvals, errors and deliverables remain visible when you collapse the execution history.
- Avatars sit next to the first visible content, reducing blank space and duplicate portraits.
- Fixed progress details obscuring the jump-to-bottom button.
- Streaming Markdown renders with less flicker, repeated animation and layout movement.
- Splitting replies into sentence bubbles better preserves links, code, tables, lists and formulas.
- Text selection in long replies can survive the source message scrolling off screen.
- Translucent backgrounds for reasoning and mood are off by default. You can turn them back on in Settings.

## Home screen, drawer and assistant conversations

- Dedicated assistant conversations are back in the drawer, between the main navigation and regular chat history.
- Assistant rows show the avatar, name, selection and unread indicator.
- Tap a row to open that assistant's dedicated conversation.
- You can still reach the assistant conversation while the regular chat is waiting for its assistant list to load.
- If you hide the primary assistant from Home, a generic “Primary assistant” entry keeps the conversation accessible without revealing the assistant's identity in the drawer.
- Drawer mode remembers the assistant conversation you last used. If you left a regular chat open, it starts a new chat next time.
- Explicit destinations from notifications, search and widgets still take priority.
- Regular chat titles in drawer mode are centered across the screen.
- Only the title is shown by default. To show the model underneath, go to Settings → Appearance → Page display.
- Search and More share one pill-shaped control.
- A shorter gradient now fades messages behind the top bar in regular drawer chats.
- The assistant's avatar and name move with the keyboard while the controls on either side stay in place.
- Tap the avatar or name to open the profile. The avatar moves into the profile and returns to its original position when you go back.
- Fixed avatar transitions occasionally following the wrong assistant after a switch.
- Adjusted the selection width and sliding animation in the three-tab bottom bar.
- Improved drag-to-reorder for pinned conversations and position recovery after cancellation or a failed save.

## Easier access to Mini Apps

- Open Mini Apps from the plus menu or the More menu in the upper-right corner of an assistant conversation.
- Quickly return to existing mini apps such as Today's Overview and Focus Timer.
- Pin frequently used interactive cards from a conversation to Mini Apps and reopen them later.
- Improved time and refresh indicators in Mini Apps and assistant follow-ups.
- The project README now explains where to find Mini Apps and how to use them.

## Message composer, voice input and voice calls

- Regular and assistant chats have lighter composer backgrounds, borders and theme colors.
- The next-send notice above the composer matches its width and expands or collapses with it.
- You can hide the model notice before sending. Important warnings about missing models or revoked workspace access still appear.
- With the composer collapsed, hold the microphone to speak and release to send.
- With the composer expanded, tap once to start recording and again to stop and send.
- Closing the keyboard during a recording preserves the gesture you started with.
- Improved Android speech recognition support for both inline recognition and the system speech interface.
- Fixed stale transcripts being sent after cancellation, a conversation switch or a permission change.
- For live calls, you can choose a compatible model with two-way real-time audio.
- Chat models connected through account sign-in can also support spoken conversations using transcription, a chat reply and text-to-speech.
- Voice conversations using regular chat models do not support live screen sharing. Real-time calling depends on the service's API and your access.
- Calls use the current assistant's avatar, with the default portrait as a fallback.

## Reorganized Settings

- Reorganized the directory around appearance, chats and assistants, models and media, tools and automation, data and privacy, and network connections.
- Chat & Input now groups controls by input and interaction, replies and context, message display, tools and cards, chat resources, and performance and cache.
- Settings search can take you straight to a switch, field or action button.
- Global search and Settings search use the same directory and navigation.
- Find settings by their former names, common phrases and keywords in multiple languages.
- Going back to search results restores your previous position.
- Improved navigation to search matches with large text and after window resizing.
- Options that depend on other features explain what needs to be enabled. Opening a search result leaves your preferences unchanged.
- Clearer labels identify which settings apply globally, to one assistant, to one conversation or to group chats.
- Adjust interface text size, message text size, message spacing and reading preferences separately.
- Preview a simulated tool approval without running a tool or changing permissions.
- Improved sticker import previews, frequency controls and confirmation before clearing the library.
- Reorganized web search, browser, proxy, device connections, MCP, tool approvals and plugin management.
- Fixed unsaved voice settings being overwritten during a refresh.
- Retry a failed settings load. Some changes now include a check that the new value was saved.
- Fixed save results appearing in the wrong place after rapid navigation or repeated taps.
- Improved first launch, the welcome screen and back navigation after restoring a local or cloud backup.

## Assistant management, Channel Hub and proactive reminders

- Channel Hub opens directly to the current assistant's channels. Switch assistants at the top.
- Channel Hub remembers your last selection and opens that assistant's channels on your next visit.
- Opening Channel Hub from an assistant profile takes you directly to that assistant.
- You can choose a platform and start setup even if the assistant has no connected channels.
- Fixed earlier operations overriding newer selections when switching assistants or linking and unlinking channels quickly.
- Improved reading position, unread tracking and navigation to new messages when taking over a channel conversation.
- Improved navigation between the inbox, assistant direct messages and tasks. Open the original message or the task separately.
- Reorganized settings for assistant instructions, default-assistant terminology, assistant memory and proactive reminders.
- The sender picker identifies which assistant will deliver reminders.
- If the chosen assistant is deleted or disabled, reminders do not silently switch to another assistant.
- Before a manual reminder test, the app explains that it may call a model, use credits and send a notification.
- Fixed custom assistant names being overwritten after an upgrade, language change or backup restore.
- Removed automatic conversation milestones, including message counts, days together, reminders and related displays. Existing chats, user-created goals and manual reminders are preserved.

## Backups, recovery and favorites

- Fixed imports of some older Muse backups failing and triggering an automatic rollback.
- When an older backup contains certain records whose parent conversation no longer exists, the app reports how many it skipped.
- Fixed the progress bar appearing stuck during a local restore.
- Manual backups remember your “Include provider keys” choice. It starts off.
- A backup password is required when exporting keys or when the app detects sensitive credentials.
- Automatic cloud backups keep their existing security policy.
- Before restoring a local backup, review what will be restored and how merging differs from replacing existing data.
- Improved selective restores to avoid overwriting settings you did not choose.
- If data changes after the restore preview, the app checks for conflicts again before writing.
- Improved backup and recovery of regular favorites, image-only favorites, shared images, attachments and drafts.
- Fixed damaged images in some legacy drafts preventing an entire backup from importing.
- Older backups no longer incorrectly link to local images with the same filename.
- Existing backups and local data are preserved when the app cannot finish writing a backup or its attachments.
- Improved rollback and startup checks after an interrupted restore.
- Fixed cases where retrying, cancelling or saving an assistant reply could duplicate messages or affect the original favorite.
- Improved feedback when reading favorites, navigating back and managing archived conversations.

## In-app updates and the new runtime

- Review release notes, download updates and start installation from inside Mulin.
- The app selects a package for your device's CPU architecture.
- Download in the background, follow progress in notifications, retry a failed download or install later.
- If the accelerated download route is unavailable, the app can switch to a direct GitHub download.
- After download, the app checks the signing certificate and verifies SHA-256 when a digest is available.
- You can skip a specific release or download it from the official website.
- Checking for app updates also checks your installed official Ubuntu runtime.
- Runtime updates require confirmation. You can defer them or download in the background.
- Custom runtimes are never replaced automatically.

### Ubuntu runtime R3

- Added Python 3.12.3 and pip 24.0.
- Includes Node.js 24.22.1 and npm 11.19.1.
- Available for ARM64 and x86_64.
- Fixed the “Python 3 not found” message seen after installing the previous runtime.
- When the local runtime is missing, the assistant offers installation. Scripts confirmed to have never started are no longer reported as having an unknown outcome.
- The app measures connection speeds to choose among several external download sources.
- Improved route timeouts, download source checks and package integrity verification.
- Removed redundant legacy Python assets from the main app. You can still install the runtime on demand.

## Daily Highlights, knowledge bases and reading

- When continuing a conversation from Daily Highlights, edit the message and choose the assistant who will receive it.
- Fixed conversations being routed to another assistant when the original assistant was unavailable.
- Clearer status messages show refresh results, disabled memory and paused scheduled updates.
- Fixed accidental actions on other pages while swiping or switching daily reports.
- Improved document loading and recovery from failed refreshes in the knowledge base.
- Opening a document from search prioritizes the matching passage.
- Late search results no longer move the page after you have started navigating manually.
- Before deleting a document, the app rechecks the target to avoid deleting a replacement.
- Double-tap an image to zoom around that point or restore its original size.
- Improved panning limits and the transition between moving a zoomed image and swiping between pages.
- Fixed state issues affecting HTML previews, file opening and back navigation.

## Privacy and data security

- Improved detection and protection of verification codes, sign-in credentials, authorization parameters and sensitive notifications.
- Improved handling of sensitive data in chat exports, notification history, tool records, memory and debug logs.
- Fixed missed verification codes in escaped, fragmented or nested content.
- Reduced false positives involving ordinary numbers, years, order numbers and timestamps.
- Reading notifications rechecks access to prevent old notifications from being saved after permission is revoked.
- The app reports failed notification refreshes and records it could not save.
- Strengthened encrypted storage, write verification and migration of older OAuth credentials.
- Fixed inaccurate status messages after removing services, revoking access or clearing configuration.
- In-app updates now collect download events, verification outcomes and install-button taps using a random identifier that rotates monthly.
- This release adds no Android permissions.

## Interface details and other fixes

- Unified the appearance of common text fields, search boxes and selectors with lighter backgrounds.
- Fixed the prompt editor crowding text fields, template buttons and explanatory text together.
- Drop-down menus open on the side of the screen you tapped and adjust to the available space.
- Selected options have a lighter background and border, with a checkmark on the right.
- Improved press feedback and transitions for dialogs, bottom sheets, lists, cards and switches.
- The backdrop behind a bottom sheet fades as you drag or dismiss it.
- Improved how the system back gesture interacts with the keyboard, dialogs and conversations.
- The default assistant portrait follows the light or dark theme. Custom avatars stay unchanged.
- Improved dark mode, high contrast, reduced motion and large text support.
- Fixed group chat reply rendering, member model selection and error messages.
- Fixed HTTP 400 errors caused by sending the unsupported `temperature` parameter to GPT-6.2 Sol through the Responses API.
- Improved Spanish and English localization across Settings, the tool catalog, diagnostics and dynamically generated text.
- Updated service addresses, website links, user guides and multilingual README files.
- Improved automated tests, translation checks, code quality checks and release verification.

## Acknowledgments

Thank you to [José Luis Farías](https://github.com/joselofarias-byte) for contributing to this release.

- [#21](https://github.com/Zer0Qing/Mulin/pull/21) Improved Spanish and English localization and related regression checks.
- [#22](https://github.com/Zer0Qing/Mulin/pull/22) Fixed compatibility with GPT-6.2 Sol requests through the Responses API.
