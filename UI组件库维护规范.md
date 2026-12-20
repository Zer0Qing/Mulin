# Mulin UI 组件库维护规范

这份规范用于统一 Compose 页面、弹窗、表单和状态反馈。新增页面从 `app/src/main/java/io/zer0/muse/ui/common` 选择组件。配色、字型和角色分工见 [Mulin Android 设计系统](DESIGN.md)。

## 交互选择

| 场景 | 组件 |
| --- | --- |
| 删除、清除、简单确认 | `MuseDialog` |
| 1-4 个字段的短表单 | `MuseFormDialog` |
| 长表单、选择列表、工具参数 | `MuseBottomSheet` |
| 时间选择、锚定动作 | `MuseTimePickerDialog`、`MuseAnchoredMenu` 与 `MuseActionSheetRow` |
| 对话心情与思考 | `MuseMoodCard`、`MuseThinkingPanel`，核单聊、助手与群聊变体 |
| 表单下拉框、紧凑筛选 | `MuseDropdown`。自定义触发器与小手机共用 `MuseDropdownMenu` 和 `MuseDropdownOption`，菜单与按钮间留白，浅底圆角选中行，右侧预留勾选位。当前项按稳定值匹配，空列表禁用。 |
| 供应商、模型、语言等浏览型选择 | `MuseSelectionSheet` |
| 多步骤编辑、复杂预览、浏览器/媒体 | 独立页面或专用全屏 `Dialog` |
| 页面顶部返回与标题 | `MuseTopBar` |
| 页面与设置分组 | `MusePageScaffold`、`SettingsSubPageScaffold`、`SettingsFormScaffold`、`CardGroup`、`MuseDivider` |
| 普通行、开关行与勾选 | `CardGroup` 的 `item`、`switchItem`，普通列表用 `MuseListItem`，多选/单选用 `MuseCheckbox`、`MuseRadioIndicator` |
| 文本、搜索和凭据输入 | `MuseTextField`、`MuseSearchField`、`MuseSecretTextField` |
| 短暂成功/失败反馈 | `MuseToast` 或 `MuseSnackbar` |
| 空态、错误、加载 | `MuseEmptyState`、`MuseErrorStateBox`、`MuseLoadingState` |
| 图标和胶囊按钮 | `MuseIcons`、`MuseTactileButton`、`MuseCapsuleButton`，图标操作提供可读 `contentDescription` |

## 约束

- 不新增 Material3 原生 `AlertDialog`、`Checkbox`、`HorizontalDivider`；确认与短表单走 `MuseDialog` / `MuseFormDialog`，勾选与分隔走 `MuseCheckbox` / `MuseDivider`。
- 不在普通业务页面直接使用 `ModalBottomSheet`；底部面板走 `MuseBottomSheet`。其受控 Dialog 外壳统一测量 Insets，单独绘制避开导航栏的遮罩，业务页面不要再次计算窗口位置。
- 业务页面使用统一下拉组件，原生菜单调用集中在 `:material3`。`MuseAnchoredMenu` / `MuseFloatingActionMenu` 仅用于紧凑、锚定在触发控件旁边的少量选项；超过 6 项或混合高频操作与开关的溢出菜单（如对话页更多动作）应改为结构化 `MuseBottomSheet` 动作面板（顶部快选格 + 分组卡片 + 真实开关）；跨供应商/模型/语言的浏览列表必须使用 `MuseSelectionSheet`。
- 多字段表单不得用一串独立弹窗层层套娃；优先改成一个有标题、说明、字段分组和固定底部操作的表单面板。
- 保存按钮必须有明确的禁用态、进行中态和失败反馈；不要点击后直接关闭再静默写入。
- 需要打开页面后自动聚焦的输入框，使用 `MuseTextField(focusRequester = ...)`，不要把 `FocusRequester` 只挂在外层布局。
- 页面级状态用 `rememberSaveable`，临时输入值用 `remember`；列表项内状态必须依赖稳定 key。
- 页面区块使用 `CardGroup` 或现有页面容器，沿用统一的圆角、阴影和间距。
- 新增颜色、圆角、间距和触摸尺寸优先使用主题令牌；交互目标不得小于项目触摸目标令牌。
- 所有弹窗、面板和全屏覆盖层都必须能通过返回键、点击外部或明确关闭按钮结束，不留下不可见遮罩。
- 确认弹窗最大宽 320dp，窄屏两侧至少 24dp；按钮视觉紧凑但点击区域至少 48dp。短操作取消在左、确认在右，大字体回退纵排。
- 模态遮罩必须先排除 `navigationBars` 再绘制；独立 Dialog 禁止平台 dim 和导航栏保护色二次叠加，系统栏图标对比度沿用宿主。
- `CardGroup` 分组标题对齐卡片内侧 16dp，不用假定图标宽度的 56dp 缩进；`SectionLabel` 与 `CardGroup` 标题保留前一模块后的 20dp 留白。
- 可进入详情的管理行整行可点，右侧有「更多」时不再并列放右箭头；状态/检测结果放标题下方，可换行的辅助区不得挤压标题。
- 多图网格使用统一正方形缩略图并固定 6dp 间距，点开预览看完整原图；单图继续完整比例显示。
- 竞争宽度的文字列用 `weight` 或有限宽度。标题和摘要按需换行或省略，正文、错误详情和编辑内容保留完整阅读途径。超过两个图标操作收进菜单。
- 纵向滚动必须有有限高度，`MuseDialog` 内避免再嵌同向滚动。弹层统一处理状态栏、导航栏与 IME，长内容和固定操作始终可达。图片保留加载与失败状态，不按最大原图高度占位。

## 迁移顺序

1. 先替换原生 `AlertDialog` 和裸 `ModalBottomSheet`。
2. 再合并同一页面中重复的新增/编辑/重命名弹窗。
3. 最后处理视觉细节：标题层级、按钮顺序、键盘避让、动画和空态。

## 组件入口和校验

- 新增变体先从设置搜索「组件画廊」，核对现有组件和同源调用，按语义命名。
- 快速记录设置：使用 `MuseBottomSheet`。
- 长按菜单：单聊与群聊使用 `MusePopover`，优先按压点定位，空间不足时自动翻转。
- 保留独立 `Dialog`：命令面板、全屏媒体、浏览器查看器、桌面右键菜单、委派修改确认等明确窗口场景。
- 组件调用与布局门禁由 `ci/run_ci_checks.ps1` 和 `ci/script/` 中对应脚本核对。检查新增调用时比对脚本和基线文件。

## 水平内边距（内容不得贴边）

左侧文字顶到屏幕边缘，几乎只有两个原因：容器的水平内边距被显式压成 0，或者同级元素漏了内边距。这两类都算缺陷。

### 规则

| 层级 | 左边距 | 取值方式 |
| --- | --- | --- |
| 页面正文 / 卡片 / 列表 item | 16dp | `MusePaddings.screen` |
| 底部面板（`MuseBottomSheet`）内容 | 16dp | 默认值，调用方不要再传 `horizontalPadding` |
| 设置分组与行（`CardGroup` / `MuseListItem`） | 由分组与行定义 | 核对页面容器的边距归属，避免重复缩进 |
| 顶栏标题 / 返回 | 16dp | 由 `MuseTopBar` 内置 |
| 浮动菜单（`MuseFloatingActionMenu`） | 面板内 8dp | 组件内部已含 |
| 行内图标与文字 | 10-12dp | `MusePaddings.auxGap` |

底线：同一屏里所有正文类文字的左边线必须对齐到同一条线，允许的偏差只有「面板内额外 8dp」这一种。

### 检查清单

- [ ] 同一区块的标题与副标题用同一个左边距。最常见的漏项：标题在外层 `Row` 上带了 `padding(horizontal = screen)`，而副标题是它的**兄弟节点**，漏了自己的边距。
- [ ] 底部面板不要传 `horizontalPadding = 0.dp`。
- [ ] 面板内容不要再叠一层 `padding(horizontal = ...)`，否则会出现双倍缩进（16 + 20 = 36dp）。
- [ ] 长按菜单、加号菜单这类「一行一张圆角卡片」的列表，卡片两侧必须留边距，不允许卡片贴着屏幕边。
- [ ] 横向滚动画廊、全屏媒体这类确实需要贴边的场景，在代码里写明原因。

### 自动护栏

`ci/script/check_horizontal_inset.py` 拦截显式清零：`horizontalPadding = 0.dp`、`padding(horizontal = 0.dp)`、`PaddingValues(horizontal = 0.dp)`、`contentPadding = 0.dp`。确需贴边的行尾加 `// inset-guard: allow` 并说明原因，否则 CI 直接失败。

## 文案与图标语义

- 主应用文案用资源键。Compose 使用 `stringResource`、`pluralStringResource`，回调捕获 `LocalResources.current` 快照，配置读取 `LocalConfiguration.current`。小手机独立核资源。
- 可选语言由 [AppLocales.Language](app/src/main/java/io/zer0/muse/util/AppLocales.kt) 与 [locales_config.xml](app/src/main/res/xml/locales_config.xml) 定义。新增设置覆盖七语（中、英、日、韩、俄、西、巴西葡语）。新增键至少同步默认资源和严格英语 `values-en`，巴西葡语目录为 `values-pt-rBR`。
- 改键、改名或语义变化时检索 `values*/strings*.xml` 的已有覆盖，包括 `values-zh`、`values-b+zh+Hant`、`values-de`、`values-fr`。局部译文不增加可选语言。核对调用、字面断言、格式参数类型与顺序、复数、本地化和翻译残留。验切换语言后的显示、拼接、长句、错误提示和读屏名称。修复对比度时保留状态点、描边和装饰图标的语义。

| 规则 | 理由 | 护栏 |
| --- | --- | --- |
| 数量文案一律用 `<plurals>`，不许 `%1$d` 拼单条 `<string>` | 西/葡/俄有单复数变化，1 配复数名词直接读错（实机出现过 "Se eliminarán 1 conversaciones"） | `CountPluralsTest` |
| 专有名词与缩写不得机翻：`translatable="false"` 或保留原名 | mono 被翻成"传染性单核细胞增多症"、PII 被翻成 IIP；安全开关的名字翻错会让人不敢开 | `MistranslationGuardTest`、`check_translation_residue` |
| 语言名一律用自称（简体中文 / English / 日本語 / 한국어 / Русский / Español / Português） | 同一列表里既有译名又有自称，看着像漏翻译；自称最利于用户找到自己的语言 | 资源标 `translatable="false"` |
| 历史数据里的"默认标题"字面量算无意义占位 | 按当时语言写进库的默认标题切语言后原样挂着，同一条会话在不同页面出现两个名字 | `SessionTitleDisplayTest`、`SessionTitleDefaultLiteralTest` |
| 导航箭头必须是图标（`MuseIcons.chevronRight`），禁止 ASCII `>` `›` | 不成字形、读屏念成符号、与全站视觉基准漂移 | `check_component_convergence` |
| 图标按"同义同图、异义异图"分配；新增语义先补图标集再改引用 | 一枚 `atom` 同时表示心情/思考/反思/风格/记忆，等于没有信息 | `muse-icons` 源仓 + 生成器 |
| 破坏性操作与"未保存离开"必须有确认，且点名对象 | 无确认即毁数据（删供应商、删云端备份、解绑、批量删除、草稿丢弃） | `ConfirmDeleteDialog` 唯一件 |
| 运行时权限按需请求，不在冷启动第一帧 | 第一帧就要通知权限，只会换来条件反射的拒绝 | `NotificationPermissionBus` |
| 依赖外部配置的功能（模型服务等）不可用时，必须在动作前告知并给出口 | 静默空回合等于"App 坏了" | `usableProviderPresent` + 错误条「去设置」 |
| 改过 `strings*.xml` 必须跑一次 `:app:assembleDebug`，不能只看编译与静态门禁 | 未转义的英文撇号只在 `mergeDebugResources` 报错，而且报法是误导人的 "Invalid unicode escape sequence in string"；`compileDebugKotlin`、ktlint、detekt 全都能绿着放过（实机打包连续撞到两次） | `:app:assembleDebug` |
| 颜色角色分工：`outline` 用于描边及禁用态，次要文字和图标使用 `onSurfaceVariant` | 深色页面中的描边色通常比辅助文本弱，应用在正文会丢失对比度 | 核对消息旁助手名、设置副标题、群聊空态等位置 |
| 状态词必须自解释，且各语言同一含义 | 首页会话行的 "Pending/待确认" 既没说在等什么，也跨语言漂移，还兜住了"根本没消息"和"只发过一句"两种情况 | 走查项 三-2；`inferTaskStatus` 只在"一条消息都没有"时给未开始 |

## 动效、按压反馈与液态玻璃

### 弹簧档位（唯一动效词汇表）

- 三档物理参数定义在 `ui/theme/DesignTokens.kt` 的 `MuseSpringTier` 及对应常量。`DesignTokenParityTest` 核对 Android 与 `app/src/test/resources/design/tokens.json` 的镜像值。
- 选用规则：跟手（按压缩放、小状态翻转、内容块位移）用 `RESPONSIVE`；明显过冲的弹出回弹用 `BOUNCY`；导航页位移、尺寸展开这类"终点必须停稳"用 `STEADY`。
- 透明度分量一律继续走 tween（`ENTER_MS/EXIT_MS` 等时长令牌不变）——弹簧会让 alpha 越过 [0,1]，时长令牌仍有消费方。
- 降级契约集中在 `MuseMotion.spring()/springSpec()`：系统动画缩放 ≤0 时统一 snap。业务组件不得再自带 `if (reducedMotion) snap() else spring(...)` 的局部特判。

### 按压反馈

- 按[全局指示器](app/src/main/java/io/zer0/muse/ui/theme/MuseEdgeGlow.kt)在轮廓内绘制整面压感，避免边缘光晕和触点热点。不得叠加圆形扩散遮罩。
- 全局入口是 `Theme.kt` 的 `LocalIndication provides edgeGlowIndication()`；组件需要自己的轮廓时包 `MuseGlowShapeProvider(shape)`，不要自绘按压层。
- 强度参数在 `MuseGlowTokens`（浅/深两套 peakAlpha 已入 `tokens.json` `colors.alpha.edgeGlow*` 并锁 parity）。
- 保持 `indication = null` 的白名单只有：消息气泡（性能边界）与自绘反馈的 `MuseCardPress`（缩放+色彩已构成完整反馈，不叠加）。

### 共享元素

- 全应用只允许 `MainActivity` 一处 `MuseFluidSharedHost`（内含唯一 `SharedTransitionLayout`）；多 scope 并存会让 key 互不相认。
- 业务侧只写 `Modifier.museSharedElement(key = ...)`，key 用稳定业务 id（如 `assistant-avatar-<id>`、`session-title-<id>`），两端必须一致。
- 跨窗口弹层（Dialog 类）不能参与共享元素；需要连贯形变的查看器必须先改成树内浮层，不要试图跨窗口接线。

### 越界与玻璃高光

- 越界回弹交回平台默认效果（API 31+ 橡皮筋、更低版本硬停自然降级），不再全局禁用；如某滚动容器确需关闭，写行内注释说明原因。
- 液态玻璃用 `GlassMaterial.kt` 按 `GlassRole` 四档（`NAVIGATION`、`COMPOSER`、`CONTROL`、`SURFACE`）生成导航、输入栏/弹层、轻量控件与内容承载面材质。`LiquidGlass.kt` 决定实色、色调表面及实时背景。维持 `LocalInsideBackdropRecorder` 的保护，无固定顶栏或自行管理内部 `LayerBackdrop` 的页面应在 `MusePageScaffold` 中传 `enableAutoBackdrop = false`，确保关闭、高对比度、满不透明、减少动效与背景不可用时均可阅读和操作。

## 验收矩阵

- 局部改动从实际入口检查控件、返回、错误与无意写入。页面验收同场景对照浅深主题、窄屏和大字号，覆盖有数据、空态、进行中、失败重试、键盘开关与 TalkBack 可读语义。动效看运行画面并核快速反向、中断和减少动态。
- 公共组件查全部同源调用和变体。最低矩阵含窄屏、普通屏、横屏、大字号、浅深主题、键盘开关、手势与三键导航、长标题、状态显隐、图片加载、失败和奇数张。按影响补大屏、焦点、异步、超长图与滚动。新增公共组件在画廊补典型及极端案例，保留同场景前后图。
- 玻璃变更另验通透与柔雾、低内存、低系统版本、无硬件加速的降级，以及背景录制不自采样。保留 `BackdropRecursionGuardTest` 与 `LiquidGlassDeviceTest`。
- 实编、布局测试、模拟器、真机分开记录。真机核手势条、遮挡、滚动、点击反馈、TalkBack 和实际观感，未验项保留。
