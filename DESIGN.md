# Mulin Android 界面设计系统（墨白原感 · Monochrome Fluid）

## 选择控件

| 用途 | 形态与语义 |
| --- | --- |
| 同层页面导航 | 双页使用 Muse 等宽 Tab，每半栏可点，以短下划线标记当前页。页面应保留各自的滚动位置和筛选。 |
| 单项属性与筛选 | 等宽矩形分段适合少量短选项。窄屏或大字时使用带下箭头的矩形入口，通过统一组件 `MuseDropdown` 在按钮旁展开可滚动的圆角菜单，菜单与按钮留有间隙，选中行使用内收的浅色圆角底。选项整行可点，左侧为文字，右侧为当前项勾选。 |
| 多项属性 | 用整行复选控件，方形勾选状态随每个选项独立变化。面板有草稿时提供重置和应用。 |
| 内容预览 | 颜色、头像、主题示意可以保留自身形状。它们参与选择时由完整的预览外框和可读名称承载选中状态。 |
| 系统选择器 | 文件、目录、媒体、账号与权限授权继续使用 Android 提供的系统选择器。应用内业务表单使用 Muse 组件。 |

矩形选择项用 8–12dp 圆角令牌和至少 48dp 的触控区。文字可以换行，焦点描边清晰可见，按下使用有边界的反馈，禁用项降低对比并移除点击，已选项同时有点缀色、状态标记及无障碍选中语义。缩减动态时立即切换。开关滑块、圆形图标按钮、聊天更多动作和图标本身沿用各自的交互规则。

## Overview

Mulin 是 Android 原生、本地优先 AI 应用。普通对话、常驻 Agent、群聊、工作区与设置共享同一套「墨白原感」设计系统：以 **95% 黑白灰双平面明度层级** 承载主体，将主题点睛色严格收敛至 **≤ 5% 面积**；全站禁用 Emoji，统一采用自绘线性矢量图标库 `MuseIcons`；默认界面不直接展示彩色二次元立绘，默认助手以单色侧影克制标识。开发入口与组件守则见 [贡献指南](CONTRIBUTING.md) 与 [UI 组件库维护规范](UI组件库维护规范.md)。

## Colors

- **双平面黑白灰主骨架**：页面根底色 `background`（浅 `#F6F6F5` / 深 `#0A0A0C`）承托纯净卡片与浮岛 `surface`（浅 `#FFFFFF` / 深 `#161619`）；次级胶囊、抽屉置顶卡与 3-Tab 选中滑块使用 `surfaceContainer`（浅 `#ECECEB` / 深 `#222226`）；主操作按钮与用户气泡使用高反差 `primary`（浅 `#18181B` / 深 `#F4F4F6`）。
- **≤ 5% 点睛色解耦**：通过 `MaterialTheme.accentColors`（[MuseAccentColors.kt](app/src/main/java/io/zer0/muse/ui/theme/MuseAccentColors.kt)）独立提供六套同源点睛色（纯墨 / 森木 / 岩蓝 / 暖珀 / 烟梅 / 陶红），用于开关开启态、细进度条、在线圆点及选择项的细描边和勾选，严禁大面积彩色铺底。
- **单一色板入口**：所有颜色由 [Theme.kt](app/src/main/java/io/zer0/muse/ui/theme/Theme.kt)、[Color.kt](app/src/main/java/io/zer0/muse/ui/theme/Color.kt) 与 [PresetTheme.kt](app/src/main/java/io/zer0/muse/ui/theme/PresetTheme.kt) 统一注入；严禁页面局部覆写主题色板，高对比度模式由 `toHighContrast()` 独立保证 ≥ 7:1 可读性。
- 改动设计令牌必须同步[测试镜像](app/src/test/resources/design/tokens.json)，通过 `DesignTokenParityTest`。不得为消除失败调整镜像或检查基线。

## Typography & Quote Rules

- **覆盖全部 15 个 Material 3 槽位**：[Type.kt](app/src/main/java/io/zer0/muse/ui/theme/Type.kt) 显式定义全部 15 档字型（`displayLarge` 至 `labelSmall`）与 `museDisplayGreeting`，杜绝任何组件回退原生默认样式；全部字号不低于 `12sp`，并随 `fontSizeScale` 与用户字体同步缩放。
- **字距纪律**：展示与页头标题使用微负字距（`-0.4sp ~ -0.1sp`）收紧视觉重心；正文与按钮保持 `0sp` 自然排布；`12sp` 标签保持 `+0.1sp`；用户聊天字距范围限制在 `-0.02em .. 0.06em`（[ChatBodyTypography.kt](app/src/main/java/io/zer0/muse/ui/theme/ChatBodyTypography.kt)）。
- **语义角色与引用规范**：强调字重与业务角色集中在 [MuseTypeStrong.kt](app/src/main/java/io/zer0/muse/ui/theme/MuseTypeStrong.kt)（含 `briefingGreeting`、`briefingSummary`、`drawerWordmark`、`drawerNavLabel`、`botDetailName`、`botNamePill`、`quoteBody`、`codeInline`）；每日总结正文禁止 `maxLines` 截断；引用块统一遵循 [MuseQuoteTokens](app/src/main/java/io/zer0/muse/ui/theme/MarkdownRhythm.kt)（`2dp` 单色左引线、`12dp` 间距、`80%` 正文透明度）。

- **字号与字体**：连续倍率为 80%–160%，100% 为默认。拖动即时更新样张，确认后保存，倍率与系统字体缩放共同生效。旧的四个档位继续按原倍率读取。
- **助手无气泡模式**：普通聊天、BOT 和群聊使用消息区域的可用宽度，保留页面边距、群聊身份信息、用户气泡和富文本交互。列表的编号独立测量，续行始终对齐正文，同一份 Markdown 渲染处理历史和流式内容。

## Layout, Shapes & Component Geometry

- **圆角体系**（[Shapes.kt](app/src/main/java/io/zer0/muse/ui/theme/Shapes.kt)）：`small = 10dp`、`button = 14dp`、`semiLarge = 16dp`、`bubble = 18dp`（气泡尾巴 `6dp`）、`card / anchoredMenu = 20dp`、`largeCard = 24dp`、`sheet / composer = 28dp`、`pill = 50%`。
- **组件专属几何**（[ComponentSizes.kt](app/src/main/java/io/zer0/muse/ui/theme/ComponentSizes.kt)）：
  - 悬浮顶栏圆岛：`42dp` 圆钮 / `42dp` 胶囊（`MuseFloatingIslandSizes`）；
  - 助手聊天头部使用 `52dp` 头像和下叠 `8dp` 的名字胶囊，名字胶囊最低 `28dp`，名字最多两行。详情采用 `76dp` 头像，环境舞台最小高 `160dp`、圆角 `22dp`，环境入口最小高 `48dp`，三列能力卡最小高 `92dp`、圆角 `18dp`。尺寸取自 `MuseBotHeaderSizes`。
  - 抽屉模式：`84%` 屏宽、`40dp` 功能导航行、`18dp` 置顶 Agent 卡与 Logo 下方条件式每日总结卡、`44dp` 「新对话」胶囊（`MuseDrawerSizes`）；
  - 3-Tab 经典底栏使用高度 `56dp` 的导航胶囊和默认 `72dp × 48dp` 的新建胶囊。导航胶囊内边距为 `0dp`，单一选中底跟随翻页，首尾贴合胶囊内缘。按住标签仅改变图标与文字明暗，跨页取消未完成的新建按压。窄屏缩短新建胶囊并保留至少 `48dp × 48dp` 的触控区。两块岛面独立绘制，对话和群聊列表滑过周围的留空区域，列表末尾预留滚出胶囊的空间。尺寸取自 `MuseBottomDockSizes`。
  - 普通对话：用户和助手气泡的默认宽度上限分别为 `80%` 和 `88%`。输入胶囊最小高度 `52dp`。加号面板用 `96dp` 媒体块、`60dp` 双宽功能胶囊和 `44dp` 横向工具胶囊；
  - 更多菜单双轨规范。列表和局部动作使用宽 `196dp–248dp` 的轻量锚定浮卡。普通对话、BOT 和经典三栏首页的右上角更多统一用 `ChatMoreActionSheet`。共用快选格、分组操作行、开关，以及点击遮罩、返回与拖动关闭行为。窄屏或大字号时快选格改为两列，各页面按实际场景提供动作。

## 首页、搜索与对话

- 助手页和经典三栏首页在右侧胶囊内并排放置独立的「搜索」「更多」按钮。更多按当前页提供会话管理和资源入口。对话页提供列表编辑、新建对话文件夹、归档与最近删除。资源与工具保留独立目录，「知识库」直接打开知识库。助手管理可从资源目录和设置进入。助手页更多包含模型供应商设置和「重启上下文」，重启后保留聊天记录，后续回复从新消息开始。
- 「搜索」打开独立页面，返回后恢复原来的 Tab 和滚动位置。默认结果同时收录对话和实际设置项，含设置子页。以 `/` 开头的明确输入用于匹配和执行已注册命令，并沿用执行权限和确认。空搜索只提示可以查找什么。原有「快捷命令」入口独立保留。
- BOT 空对话画布只显示「你好，我是{当前助手名}。」。助手改名或切换后，画布更新名称。模型供应商配置从更多进入。
- 普通聊天从输入栏「+」菜单单击「深度思考」选档，支持恢复默认及查看本轮生效档位、来源和模型降档原因。BOT 的发送请求由配置和实际模型决定。保留真实推理摘要、计时、动效与请求回执。
- 标题下显示当前会话最优先的提示，顺序为待处理、思考、协作、浏览器。多项状态附数量。点按可进入「对话状态」，按类别控制显示或隐藏当次提示。停止回复和关闭浏览器使用明确的操作名称。
- 长按消息正文进入文字选择，拖动手柄调整范围，在系统选区菜单中点「复制」。双击正文及消息快捷行的更多复用会话更多面板的分组、行、关闭手势和危险区。菜单按所选消息和当前回复版本提供动作。心情与思考使用共用的单行折叠头，正文展开后允许选择和复制。新装默认关闭模型名、思考请求详情和 token 用量。升级时思考请求详情关闭一次，可手动重新开启。
- 输入栏收起时居中并保持单行。编辑时随键盘扩大，上方为多行输入，底排显示加号及实际可用的工具、录音和发送。窄屏次要工具由加号进入。录音只在明确操作后开始，正常松手才识别并在原对话发送，滑动取消和离开对话时丢弃当前录音。

### 抽屉工作入口

- 抽屉顶栏保留独立搜索，工作菜单和普通对话更多共用动作面板。菜单项由当前上下文决定，归档和最近删除打开各自页面，危险操作沿用对象确认。
- 主导航依次为「工作区」「定时任务」「收件箱」「资源与工具」「创作工坊」。工作区打开全页文件浏览，资源目录保留独立知识库入口。助手列表与历史共用抽屉滚动，每位助手有独立头像、姓名和触摸区，当前项显示选中标记，停用项打开助手设置。
- 工作区标题和当前路径分层。创建是主操作，导入、搜索和挂载从更多进入。长按进入多选，单条操作从文件行打开。产物入口直达产物中心。
- 创作工坊分「创作」「作品」。图像和视频草稿分别保留，参数在选定模型后按需展开，作品使用真实任务记录和本地预览。
- 定时任务按启用、暂停分组。条目显示执行助手和下次时间或运行状态，展开查看触发规则、执行记录和控制。未知结果沿用执行记录的状态。
- 收件箱按投递时间排列当前用户的消息，可看未读或按发件助手过滤。从详情可打开原会话以及能验证归属的任务或运行记录。历史发件人名称随投递保存，团队私信保留在协作回执和 Agent 私信入口。

## Settings System

- **唯一双平面分组卡体系**：设置首页、外观页与全部设置子页统一为 `background` 底色 + `CardGroup`（`24dp` 圆角 `surface` 卡片 + `0.5dp outlineVariant` 发丝边框 + 零阴影 + 禁用液态玻璃），淘汰独立平铺纸页风格。
- **两套页面骨架**：浏览/分组页统一用 `SettingsSubPageScaffold`（紧凑顶栏 + `16dp` 水平边距 + `16dp` 组间距）；表单编辑页统一用 `SettingsFormScaffold`（顶栏右侧紧凑「保存」胶囊按钮 + 未保存返回确认弹窗，禁止底部通栏保存条）。
- **五种标准行原子**（几何由 `MuseSettingsSizes` 锁定）：
  1. **导航行**（`54dp` 最小高，左 `20dp` 单色 `MuseIcons` 禁止套 36dp 彩色方砖，主标题 `titleSmall` 单行省略 + 可选副标题 `bodySmall` 最多 2 行 + 右侧摘要最多占 `38%` 宽 + `ChevronRight`）；
  2. **开关行**（`SettingsSwitchRow`，右侧 `MuseSwitch` 开启态用 `MaterialTheme.accentColors.accent`）；
  3. **滑块行**（`SettingsSliderRow`，右端数值支持点击弹窗手输精确值，轨道激活态用点睛色）；
  4. **分段单选行**（`SettingsSegmentedRow`，通过 `MusePropertyOptions` 展示 `2–4` 个互斥选项。按实际字号和选中文本宽度判断能否横排，空间不足时使用底部单选列表）；
  5. **动作 / 危险行**（危险操作独立成组置底，`error` 前景色，点击必须二次确认）。
- **分组头、分隔线与页脚**：分组标题放卡片外上方（`labelMediumStrong` + `onSurfaceVariant`，上 `16dp` / 下 `8dp`）；组内 `0.5dp` 发丝分隔线在含图标组缩进 `46dp`、无图标组缩进 `14dp`，末行不画线；补充后果说明放卡片外下方 `8dp`（`bodySmall` + `onSurfaceVariant`）。

- **设置入口**以 [SettingsScreen](app/src/main/java/io/zer0/muse/ui/settings/SettingsScreen.kt) 渲染的 [SettingsDirectory.home](app/src/main/java/io/zer0/muse/ui/settings/SettingsDirectory.kt) 为准。当前为 7 组 25 行，页首账户和搜索另计。界面语言直接打开单选。全局设置与单助手详情分开。[SettingsCatalog](app/src/main/java/io/zer0/muse/ui/settings/SettingsCatalog.kt) 的 13 个分类标识服务于兼容路由与检索，首页验收按可见目录逐行核对。
- **设置搜索**：设置页右上角打开独立搜索页，与首页搜索共用搜索栏、返回和结果行。设置搜索仅查设置项，返回结果列表时保留查询和滚动位置。
- **消息圆角**：保留四种形状，并提供「无气泡」作为第五个单选项。根据可用宽度和实际字号换行，选择无气泡时继续保存用户气泡形状。
- **气泡颜色**：聊天外观可分别设置自己的气泡和助手气泡颜色。恢复默认后沿用当前主题或皮肤。自选颜色适用于普通对话、助手和群聊的消息气泡，正文和链接随底色调整，高对比度启用时使用主题的高对比配色。

## Elevation, Liquid Glass & Motion

- 页面进退使用配对转场，搜索返回时恢复原 Tab、焦点和列表位置。更多和消息操作复用面板自身的进退过渡与返回、遮罩、拖动关闭。由底部打开的面板向底部收起。
- 标题状态和回复正文的原地显隐结合高度变化与淡入淡出。Tab 指示跟随选择移动。输入栏随键盘扩大或收起，编辑区保持同一焦点和草稿。手势反向、快速切换和关闭时从当前视觉位置继续，操作即时生效，动效呈现已发生的变化。
- 图形、动画时长和轨迹沿用 `MuseMotion` 与 `MuseAnimation`。减少动态效果时使用静态图形或极轻淡变。进度、计时及流式文本在现有位置更新。
- Compose 时钟统一处理正的系统倍率。手动帧时间和普通延时才使用 `MuseMotion.duration`。加载指示和遮罩在绘制阶段读取帧值，后台、静止和减少动态时停止装饰性循环。
- 照片交接只使用当前发送中已解码且完整可见的前三张缩略图。目标缺失、切换会话或键盘改变几何位置时直接显示真实消息，既有历史不重播。翻报只绘制当前份与手势方向的相邻份，按已落定的可见内容计时。
- 选择与审批状态跟随真实操作，退场内容及时交还触摸与读屏焦点。关闭计划保留任务，撤销只恢复计划显示。

- 普通卡片零阴影，靠画布与卡片明度差 + `0.5dp` 发丝线分层；仅悬浮顶底栏、输入胶囊、锚定菜单与弹层使用柔和漫反射阴影。
- 液态玻璃（[GlassMaterial.kt](app/src/main/java/io/zer0/muse/ui/theme/GlassMaterial.kt)、[LiquidGlass.kt](app/src/main/java/io/zer0/muse/ui/theme/LiquidGlass.kt)）默认关闭，开启后**仅作用于浮动导航、浮动输入胶囊与弹层控件**；普通内容卡片（`GlassRole.SURFACE`）始终保持纯净实色。模式只在「液态玻璃」专页调整，「显示与配色」提供入口。
- 按压反馈按[组件规范](UI组件库维护规范.md#按压反馈)使用轮廓内压感。已有弹性微缩（`scale = 0.97f`）的控件避免叠加反馈，系统开启“减少动态效果”时自动降级。

- **设置展开**：定时切换在时间行下原位展开编辑，保留触发项和滚动锚点。桌宠的快捷项从靠边位置朝屏幕内布局；快捷项可按需配置，点击桌宠时仍有动作反馈。

## Icons & Do's / Don'ts

- **全站零 Emoji**：所有图标统一使用 `MuseIcons`（`1.7` 统一线宽），禁止在控件、标题、占位符或默认头像中使用 Emoji。
- **安静自解释文案**：控件、开关与列表项的标题和自身状态已经清晰时，不叠加静态 `subtitle` / `supportingContent` 解释语；仅保留真实动态状态（计数、时间戳、当前值）与不可逆风险提示，由 `check_ui_copy_budget.py` 门禁守护（只降不升）。
- **9 域字符串归口**：`app/src/main/res/values*/strings*.xml` 严格收敛为 `strings.xml`、`strings_common.xml`、`strings_home.xml`、`strings_chat.xml`、`strings_agent.xml`、`strings_knowledge.xml`、`strings_media.xml`、`strings_tools.xml`、`strings_settings.xml` 九个业务域，禁止新建按工单或临时功能命名的分片，由 `check_strings_domain_hygiene.py` 门禁守护。
- **保留锚点**：完整保留 3-Tab 经典首页导航结构与聊天加号菜单三层设计（实时取景 + 相册多选条 / 双宽核心胶囊 / 横向工具条）。
- **零裸值门禁**：严禁在业务 UI 中硬编码色值、字号或绕过令牌的样式；修改前先查阅 `ui/theme/` 令牌并在变更后运行 `check_design_tokens.py`、`check_hardcoded_font_size.py` 与 `DesignTokenParityTest`。
