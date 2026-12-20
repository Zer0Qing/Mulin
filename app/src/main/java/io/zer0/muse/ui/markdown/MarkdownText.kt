package io.zer0.muse.ui.markdown

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.common.markdown.FrontmatterParser
import io.zer0.muse.perf.MarkdownParseCache
import io.zer0.muse.quicktask.NativeTaskCard
import io.zer0.muse.quicktask.NativeTaskCardContent
import io.zer0.muse.tools.NativeChatDestination
import io.zer0.muse.ui.chat.ChatScreen
import io.zer0.muse.ui.chat.MessageBubble
import io.zer0.muse.ui.common.chat.ChatMessageBodyColors
import io.zer0.muse.ui.common.chat.LocalSelectableMessageBody
import io.zer0.muse.ui.common.chat.chatMessageSurface
import io.zer0.muse.ui.common.chat.withChatTextBackdrop
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.navigation.LocalNativeChatLinkOpener
import io.zer0.muse.ui.navigation.LocalNativeChatLinkSource
import io.zer0.muse.ui.screen.HtmlPreviewScreen
import io.zer0.muse.ui.theme.LocalBubbleSurfaceColor
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseMarkdownRhythm
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseQuoteTokens
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bubbleCodeBackground
import io.zer0.muse.ui.theme.readableBubbleLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// L-MD15 修复: 行号 gutter 宽度计算常量(原先 10dp/16dp 硬编码在 CodeBlockView 内)
// 每位数字宽度 10dp,最小宽度 16dp(1 位数也保留对齐空间)
private const val GUTTER_CHAR_WIDTH_DP = 10
private const val GUTTER_MIN_WIDTH_DP = 16

// L2 修复: 行内格式正则提升为文件级 private val,避免每次 parseInline 调用重新编译
// 主正则: 链接 [text](url) 优先,其后才是 `code` / **bold** / *italic*
private val INLINE_REGEX = Regex(
    """\[(.+?)]\((.+?)\)|`(.+?)`|\*\*(.+?)\*\*|\*(.+?)\*""",
)

// L2 修复: [N] 引用编号正则 — 仅当 N 为正整数且非 [text](url) 形式
private val CITATION_REGEX = Regex("""\[(\d+)]""")

// v1.97: 纯文本 URL 自动识别(linkify 式自动链接)
// 匹配 http/https 开头的 URL,到空白/引号/括号/中文标点结束
// 尾部中文标点(。、,;!?」』)由二次清理排除
// v1.97 阶段二: internal 供单元测试覆盖边界用例(URL_AUTOLINK_REGEX 边界测试)
// v1.97 阶段二修正: 字符类移除 `:` 和 `?` — 这两个字符在 URL 主体中合法(端口 :8080 / query ?q=1),
// 排除会导致 URL 被截断。ASCII 句点 `.` 同理不排除(URL 内合法,如 example.com),句末标点
// 由调用处二次清理(此处保持简单字符类)。
// 注: `!` 保留排除(中文全角感叹号 ! 后接中文文本时不应纳入 URL)。
internal val URL_AUTOLINK_REGEX = Regex("""https?://[^\s<>"'`)\]】」』。、,;!]+""")

internal fun hasInlineMarkdownSyntax(text: String, hasCitations: Boolean = false): Boolean {
    if (URL_AUTOLINK_REGEX.containsMatchIn(text)) return true
    if (hasCitations && CITATION_REGEX.containsMatchIn(text)) return true
    if ('`' in text || '[' in text || ']' in text || '*' in text) return true
    return false
}

internal fun hasUrlAnnotations(annotatedText: AnnotatedString): Boolean =
    annotatedText.getStringAnnotations("URL", 0, annotatedText.length).isNotEmpty()

/**
 * 轻量 Markdown 渲染组件(自实现,不引入第三方库)。
 *
 * 支持:
 *  - 围栏代码块 ```(等宽字体 + 暖纸深色背景 + 横向滚动 + 行号 + 复制按钮 + 长代码折叠)
 *  - 标题 #/##/###(层级字号)
 *  - 行内代码 `...`(等宽 + 浅背景)
 *  - 粗体 **...** / 斜体 *...*
 *  - 链接 [...](...)(secondary 色 + 下划线)
 *  - 有序/无序列表(缩进 + 符号)
 *  - 引用 >(左侧色条)
 *  - 水平线 ---
 *
 * 不支持: 脚注/图片(表格已支持 — 见 TableView)。
 * v1.0.74 fix (前端审计 7): 原注释称"不支持表格"但文件内已有 TableView 渲染,注释修正。
 *
 * Phase 8.3 增强:
 *  - 代码块行号(左侧 gutter,等宽对齐)
 *  - 代码块复制按钮(右上角,Toast 反馈)
 *  - 代码块自动折叠(>30 行默认折叠,显示前 10 行 + "展开 N 行")
 */
@Composable
internal fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    color: Color = MaterialTheme.colorScheme.onBackground,
    citationUrls: List<String> = emptyList(),
    /**
     * v1.42: 流式消息标记。
     * 为 true 时跳过链接点击检测(pointerInput)与复杂布局优化,降低重组开销。
     *
     * 长回复保留首段与最新内容，中间部分分页展开。流式结束时保留已展开页数。
     */
    isStreaming: Boolean = false,
    /**
     * v1.0.63: 消息多选模式时禁用链接点击检测,让点击整条消息都能进入选择。
     */
    disableLinks: Boolean = false,
    /**
     * HTML/SVG 代码块全屏预览回调。
     * 当用户点击 HTML/SVG 代码块右上角的"预览"图标时触发,
     * 参数为完整 HTML 源码(SVG 已包装为完整 HTML)。
     * 由 [MessageBubble] / [ChatScreen] 注入导航逻辑,跳转到 [HtmlPreviewScreen]。
     */
    onHtmlPreview: (String) -> Unit = {},
    /**
     * v1.0.92: 卡片回传动作回调(聊天场景注入;null 时卡片为纯渲染无脚本)。
     */
    onCardAction: ((CardAction) -> Unit)? = null,
    /**
     * v2.6.13: 卡片身份（聊天场景传消息 id）。
     *
     * 漏传的直接后果：正文里的 ```html / ```svg 卡片读不到 `window.muse.cardId`，
     * 于是 `getData()` 拿不到自己绑定的数据，`send()` 回传时也不带来源 ——
     * 表现为「卡片能渲染但交互是死的」，而且不报错。
     */
    cardId: String? = null,
    /**
     * v1.0.53: 是否渲染 frontmatter 封面(默认 false;文档详情页传 true)。
     * 聊天消息场景不渲染封面,保持现状。
     */
    renderCover: Boolean = false,
    hideHeadingRule: Boolean = false,
    /**
     * v1.0.53: 封面图片解析器(默认按 filesDir 相对路径解析;测试可注入)。
     * 返回 null 表示解析失败,降级为纯正文渲染。
     */
    coverResolver: ((String) -> File?)? = null,
    cardSegment: Int = 0,
    messageColors: ChatMessageBodyColors? = null,
) {
    // v1.0.53: frontmatter 封面 — renderCover=true 且有 cover 字段时,
    // 正文用 strip 后的文本解析,封面区渲染在正文上方。
    // 入口先清洗孤立代理项,保证解析、缓存键与展示都基于安全文本。
    val safeText = remember(text) { sanitizeMarkdownText(text) }
    val coverFrontmatter = if (renderCover) FrontmatterParser.parse(safeText) else null
    val bodyText = if (coverFrontmatter != null) FrontmatterParser.strip(safeText) else safeText
    val coverFile: File? = if (coverFrontmatter?.cover != null) {
        resolveCoverFile(coverFrontmatter.cover, coverResolver)
    } else {
        null
    }

    // 只让当前渲染实例持有流式解析，历史缓存留给静态正文。
    val allBlocks = if (isStreaming) {
        val source = LocalNativeChatLinkSource.current
        key(cardId, cardSegment, source, renderCover, disableLinks) {
            val parser = remember { IncrementalMarkdownParser() }
            // One parser per identity. A newer chunk must not cancel the first parse in flight.
            val latestBody by rememberUpdatedState(bodyText)
            val streamed by produceState<StreamingMarkdownBlocks?>(null, parser) {
                collectStreamingMarkdown(
                    chunks = snapshotFlow { latestBody },
                    latest = { latestBody },
                    parse = { chunk -> withContext(Dispatchers.Default) { parser.parse(chunk) } },
                    publish = { value = it },
                )
            }
            streamed?.takeIf { bodyText.startsWith(it.text) }?.blocks.orEmpty()
        }
    } else {
        // 同一组合可能切换回复版本。用此刻的静态正文判等，避免将未完成的快照转入历史缓存。
        remember(cardId, cardSegment, bodyText) { MarkdownParseCache.getOrParse(cardId, bodyText) }
    }
    // 流式结束帧沿用流式期已揭示的块预算，不一次性补出中间块，避免高度突变；之后由用户按页展开。
    var streamedBudget by remember(cardId, cardSegment) { mutableStateOf<Int?>(null) }
    var extraBlocks by remember(cardId, cardSegment, isStreaming) { mutableStateOf(0) }
    val revealCap = markdownTransitionBudget(isStreaming, streamedBudget)
    val pageBlocks = if (isStreaming) STREAMING_BLOCK_CAP else STATIC_BLOCK_CAP
    // 行内格式需要的主题色(@Composable 上下文读取,传给非 Composable 的 parseInline)
    // v1.97: URL 高亮色从 secondary 改为 primary(主题色),让链接更醒目
    val bubbleSurface = LocalBubbleSurfaceColor.current
    val scheme = MaterialTheme.colorScheme
    val paint = messageColors?.paint(color)
    val bodyStyle = style.withChatTextBackdrop(paint)
    val foreground = paint?.foreground ?: color
    val linkColor = if (messageColors != null && paint != null) {
        messageColors.readableForeground(scheme.primary, paint)
    } else {
        bubbleSurface?.let { readableBubbleLink(scheme.primary, it, color) } ?: scheme.primary
    }
    val codeBgColor = bubbleSurface?.let { bubbleCodeBackground(it, color) } ?: scheme.surfaceVariant
    val inlineCodeBackground = if (paint == null) codeBgColor else scheme.surfaceVariant
    val inlineCodeColor = if (paint == null) Color.Unspecified else scheme.onSurfaceVariant
    val focusForeground = scheme.onSecondaryContainer.takeIf { paint != null }
    val quoteTextColor = paint?.foreground ?: if (bubbleSurface == null) scheme.onSurfaceVariant else color
    // Phase 8.4: 引用编号 [N] 颜色(用 secondary 突出,与超链接一致)
    val citationColor = if (messageColors != null && paint != null) {
        messageColors.readableForeground(scheme.secondary, paint)
    } else {
        bubbleSurface?.let { readableBubbleLink(scheme.secondary, it, color) } ?: scheme.secondary
    }

    MarkdownColumn(modifier = modifier.fillMaxWidth(), identity = cardId ?: bodyText) {
        // v1.0.53: 封面区 — 16:5 横幅 + 底部渐变遮罩叠标题(仅文档场景)
        if (coverFile != null && coverFile.exists()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 5f)
                    .clip(MuseShapes.large),
            ) {
                AsyncImage(
                    model = coverFile,
                    contentDescription = coverFrontmatter?.title ?: stringResource(R.string.code_gap_markdown_cover),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                // 底部渐变遮罩 + 标题
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f)),
                            ),
                        ),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    if (!coverFrontmatter?.title.isNullOrBlank()) {
                        Text(
                            // v1.0.74 fix (前端审计 7): 上层已判空,消除双重非空断言
                            text = coverFrontmatter?.title.orEmpty(),
                            style = MaterialTheme.typography.titleLarge,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        // 先合并空行，再按原始可见块序号分页，避免展开时复用相邻代码块的折叠状态。
        // L-MD16 说明: 此处用 forEachIndexed 而非 LazyColumn 渲染所有块。
        // 原因: MarkdownText 用于单条消息气泡内,单条消息的块数通常很少(几段文字 + 少量代码块),
        // 用普通 Column 的开销可接受。若改用 LazyColumn,会破坏气泡内嵌布局(高度自适应),
        // 且 LazyColumn 不能嵌套在非固定高度的父容器中(消息流本身已是 LazyColumn)。
        // v2.x 长文排版校准: 空行块不再各自渲染 Spacer,而是收敛成"它前面是否有段落空行"
        // 的一个布尔,由 [markdownBlockGap] 统一决定相邻块之间的垂直节奏(段落/区块/标题各档)。
        val renderedBlocks = remember(allBlocks, hideHeadingRule) {
            val visible = ArrayList<Pair<MarkdownBlock, Boolean>>(allBlocks.size)
            var blankSeen = false
            allBlocks.forEach { block ->
                if (block is MarkdownBlock.Blank) {
                    blankSeen = true
                } else if (!hideHeadingRule || block != MarkdownBlock.Divider || blankSeen || visible.lastOrNull()?.first !is MarkdownBlock.Heading) {
                    visible.add(block to blankSeen)
                    blankSeen = false
                }
            }
            visible
        }
        val markerChars = remember(renderedBlocks) {
            renderedBlocks.asSequence().mapNotNull { (block, _) -> (block as? MarkdownBlock.ListItem)?.index }
                .maxOfOrNull { it.toString().length } ?: 1
        }
        val markerStyle = style.copy(textDirection = TextDirection.Ltr, fontFeatureSettings = "tnum")
        val textMeasurer = rememberTextMeasurer()
        val markerWidth = with(LocalDensity.current) {
            textMeasurer.measure("8".repeat(markerChars) + ".", markerStyle, maxLines = 1).size.width.toDp() + MuseSpacing.sm
        }
        // 首张保留历史消息绑定，后续卡片独立存取。按完整消息计数，避免滚动截断时串卡。
        val blockIds = remember(allBlocks, cardId, cardSegment) {
            val ids = java.util.IdentityHashMap<MarkdownBlock.CodeBlock, String>()
            if (cardId != null) {
                allBlocks.filterIsInstance<MarkdownBlock.CodeBlock>().filter { block ->
                    block.language?.trim()?.lowercase() in setOf("html", "svg", "chart") ||
                        isMermaidCodeBlock(block.language, block.code)
                }.forEachIndexed { ordinal, block -> ids[block] = richBlockId(cardId, ordinal, cardSegment) }
            }
            ids
        }
        val indices = markdownVisibleIndices(renderedBlocks.size, revealCap + extraBlocks)
        if (isStreaming) {
            SideEffect { streamedBudget = revealCap + extraBlocks }
        }
        val hiddenBlockCount = renderedBlocks.size - indices.size
        indices.forEachIndexed { position, idx ->
            if (position > 0 && indices[position - 1] + 1 < idx) {
                io.zer0.muse.ui.common.form.MuseTextAction(
                    text = stringResource(R.string.markdown_expand_blocks, hiddenBlockCount),
                    labelMaxLines = 2,
                    onClick = { extraBlocks += pageBlocks },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
            val (block, blankBetween) = renderedBlocks[idx]
            key(idx) {
                val blockStateKey = "${cardId.orEmpty()}#$cardSegment#$idx"
                val gap = markdownBlockGap(renderedBlocks.getOrNull(idx - 1)?.first, block, blankBetween)
                if (gap > 0.dp) Spacer(Modifier.height(gap))
                when (block) {
                    is MarkdownBlock.Paragraph -> {
                        // Phase 8.5 修复: parseInline 用 remember 缓存,避免每次重组重新解析行内格式。
                        // 键包含 text + 所有颜色 + citationUrls,任一变化才重新解析。
                        val annotated =
                            remember(
                                block.text,
                                foreground,
                                linkColor,
                                inlineCodeBackground,
                                citationUrls,
                                citationColor,
                                inlineCodeColor,
                            ) {
                                parseInline(
                                    block.text,
                                    foreground,
                                    linkColor,
                                    inlineCodeBackground,
                                    citationUrls,
                                    citationColor,
                                    inlineCodeColor,
                                )
                            }
                        if (isStreaming || disableLinks) {
                            // v1.42: 流式中直接用 Text 渲染,避免 LinkableText 的 pointerInput 随内容变化反复重建。
                            // v1.0.63: 多选模式下同样用 Text,保证点击消息本体可选中。
                            Text(
                                text = annotated,
                                style = bodyStyle,
                                color = foreground,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinkableText(
                                annotatedText = annotated,
                                style = bodyStyle,
                                color = paint?.foreground ?: Color.Unspecified,
                                focusForeground = focusForeground,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    is MarkdownBlock.Heading -> {
                        // v2.x: 层级拉出清晰的 24 / 20 / 17 阶梯(此前 h1 与 h2 同为 20sp,层级塌陷);
                        // 上下留白交给 [markdownBlockGap](上大下小,标题贴近所引导的正文)。
                        val headingStyle = when (block.level) {
                            1 -> MaterialTheme.typography.headlineLarge
                            2 -> MaterialTheme.typography.titleLarge
                            3 -> MaterialTheme.typography.titleMedium
                            4 -> MaterialTheme.typography.titleSmall
                            else -> MaterialTheme.typography.labelLarge
                        }
                        val annotated =
                            remember(
                                block.text,
                                foreground,
                                linkColor,
                                inlineCodeBackground,
                                citationUrls,
                                citationColor,
                                inlineCodeColor,
                            ) {
                                parseInline(
                                    block.text,
                                    foreground,
                                    linkColor,
                                    inlineCodeBackground,
                                    citationUrls,
                                    citationColor,
                                    inlineCodeColor,
                                )
                            }
                        // v2.x: 显式取主题正文墨色(此前未传 color,依赖 LocalContentColor 兜底)
                        val headingColor = foreground
                        // 标题带 heading 语义,读屏可按标题导航。
                        val headingModifier = Modifier.fillMaxWidth().semantics { heading() }
                        if (isStreaming || disableLinks) {
                            Text(
                                text = annotated,
                                style = headingStyle.withChatTextBackdrop(paint),
                                color = headingColor,
                                modifier = headingModifier,
                            )
                        } else {
                            LinkableText(
                                annotatedText = annotated,
                                style = headingStyle.withChatTextBackdrop(paint),
                                color = headingColor,
                                focusForeground = focusForeground,
                                modifier = headingModifier,
                            )
                        }
                    }

                    is MarkdownBlock.CodeBlock -> {
                        val richLang = block.language?.lowercase()?.trim().orEmpty()
                        // v2.6.6: 生成式卡片渐进渲染 —— 流式期间也让 svg/html/chart 卡片出现，
                        // 而不是降级为纯文本（对齐 Intelligent UI 的“边生成边渲染”）。
                        // 内容太短时不渲染（避免半句 HTML 闪一下）；卡片内部按长度节流重绘。
                        val canProgressiveCard =
                            richLang in setOf("svg", "html", "chart") &&
                                block.code.length >= ProgressiveCard.MIN_CHARS
                        if (canProgressiveCard) {
                            RichContentCard(
                                language = richLang,
                                content = block.code,
                                onHtmlPreview = onHtmlPreview,
                                onCardAction = onCardAction,
                                cardId = blockIds[block] ?: cardId,
                                sourceMessageId = cardId,
                                progressive = isStreaming,
                            )
                        } else if (isStreaming) {
                            // 流式期与结束态共用 [CodeBlockView](同样式、同行号、同高亮预算),
                            // 结束瞬间不换组件、不跳高度。任务卡片语言保持流式轻量预览。
                            if (richLang == NativeTaskCard.LANGUAGE) {
                                StreamingCodePreview(block, style, scheme.surfaceVariant)
                            } else {
                                CodeBlockView(block, blockStateKey)
                            }
                        } else {
                            // v0.48: 富媒体代码块(svg/html/chart)用 RichContentCard 渲染,其余走 CodeBlockView
                            when {
                                richLang == NativeTaskCard.LANGUAGE -> {
                                    val source = LocalNativeChatLinkSource.current
                                    if (source != null && block.closed && source.messageId == cardId) {
                                        NativeTaskCardContent(block.code, source, readOnly = disableLinks)
                                    } else {
                                        CodeBlockView(block, blockStateKey)
                                    }
                                }
                                richLang == "card" -> {
                                    val dataCard = remember(block.code) { DataCardParser.parseJson(block.code) }
                                    if (dataCard != null) {
                                        DataCardRenderer(card = dataCard)
                                    } else {
                                        CodeBlockView(block, blockStateKey)
                                    }
                                }
                                isMermaidCodeBlock(block.language, block.code) -> RichContentCard(
                                    language = "mermaid",
                                    content = block.code,
                                    onHtmlPreview = onHtmlPreview,
                                    onCardAction = onCardAction,
                                    cardId = blockIds[block] ?: cardId,
                                    sourceMessageId = cardId,
                                )
                                isPlantUmlCodeBlock(block.language, block.code) -> PlantUmlBlock(code = block.code)
                                richLang in setOf("svg", "html", "chart") ->
                                    RichContentCard(
                                        language = richLang,
                                        content = block.code,
                                        onHtmlPreview = onHtmlPreview,
                                        onCardAction = onCardAction,
                                        cardId = blockIds[block] ?: cardId,
                                        sourceMessageId = cardId,
                                    )
                                else -> CodeBlockView(block, blockStateKey)
                            }
                        }
                    }

                    is MarkdownBlock.ListItem -> ListItemView(
                        block, bodyStyle, foreground, linkColor, inlineCodeBackground, citationUrls, citationColor,
                        markerStyle.withChatTextBackdrop(paint), markerWidth, isStreaming || disableLinks,
                        inlineCodeColor = inlineCodeColor, focusForeground = focusForeground,
                    )

                    is MarkdownBlock.Quote -> QuoteView(
                        block,
                        bodyStyle,
                        foreground,
                        linkColor,
                        inlineCodeBackground,
                        quoteTextColor,
                        citationUrls,
                        citationColor,
                        disableLinks = isStreaming || disableLinks,
                        inlineCodeColor = inlineCodeColor,
                        focusForeground = focusForeground,
                    )

                    // Phase 8.6: LaTeX 公式块(JLatexMath 渲染)
                    // v1.97 (P2): 流式期间降级为纯文本,跳过 JLatexMath 渲染(重布局)
                    is MarkdownBlock.Formula -> {
                        if (isStreaming) {
                            Text(
                                text = block.latex,
                                style = bodyStyle.copy(fontFamily = MuseMonoFontFamily),
                                color = quoteTextColor,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            FormulaView(
                                block.latex,
                                foreground = paint?.foreground ?: color.takeIf { bubbleSurface != null },
                                backdrop = paint?.backdrop,
                            )
                        }
                    }

                    // v1.97: Markdown 表格
                    // 流式期也走同一 [TableView](仅首屏行数更少),
                    // 结束态只是揭示更多行,不会从纯文本突变为表格导致高度跳变。
                    is MarkdownBlock.Table -> {
                        TableView(
                            table = block,
                            baseColor = if (bubbleSurface == null) color else scheme.onSurfaceVariant,
                            linkColor = if (bubbleSurface == null) linkColor else scheme.primary,
                            codeBgColor = scheme.surfaceVariant,
                            citationUrls = citationUrls,
                            citationColor = if (bubbleSurface == null) citationColor else scheme.secondary,
                            messageColors = messageColors,
                            streaming = isStreaming,
                        )
                    }

                    MarkdownBlock.Divider -> {
                        // v2.x: 线色与线宽对齐 MuseDivider(设置页同款发丝线),上下节奏由块间距函数给。
                        MuseDivider(
                            startIndent = 0.dp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.13f),
                            thickness = MusePaddings.dividerThickness,
                        )
                    }

                    // 空行块已在 renderedBlocks 阶段合并(只贡献"前一块与当前块之间是否有空行"),
                    // 这里保留分支仅为满足 sealed when 的穷尽性,不会真正渲染。
                    MarkdownBlock.Blank -> Unit
                }
            }
        }

    }
}

/**
 * v2.x 长文排版: 是否为"结构块" —— 与正文拉开对比的独立区块
 * (代码 / 表格 / 引用 / 公式 / 分隔线)。
 */
private fun isStructuralBlock(block: MarkdownBlock): Boolean = when (block) {
    is MarkdownBlock.CodeBlock,
    is MarkdownBlock.Table,
    is MarkdownBlock.Quote,
    is MarkdownBlock.Formula,
    MarkdownBlock.Divider,
    -> true
    else -> false
}

/**
 * v2.x 长文排版: 相邻可见块之间的垂直节奏(Dp)。
 *
 * 纯函数,便于单测覆盖。规则优先级(上→下):
 *  1. 首块不留白;
 *  2. 当前块是标题 → [MuseMarkdownRhythm.headingSpaceAbove];
 *  3. 前一块是标题 → [MuseMarkdownRhythm.headingSpaceBelow](上大下小,标题贴近正文);
 *  4. 相邻列表项 → [MuseMarkdownRhythm.listItemGap](即便原文条间夹空行也保持紧凑);
 *  5. 任一侧是结构块 → [MuseMarkdownRhythm.blockGap];
 *  6. 原文有空行 → [MuseMarkdownRhythm.paragraphGap];
 *  7. 同段落的软换行 → 0。
 */
internal fun markdownBlockGap(prev: MarkdownBlock?, current: MarkdownBlock, blankBetween: Boolean): Dp = when {
    prev == null -> 0.dp
    current is MarkdownBlock.Heading -> MuseMarkdownRhythm.headingSpaceAbove
    prev is MarkdownBlock.Heading -> MuseMarkdownRhythm.headingSpaceBelow
    prev is MarkdownBlock.ListItem && current is MarkdownBlock.ListItem -> MuseMarkdownRhythm.listItemGap
    isStructuralBlock(prev) || isStructuralBlock(current) -> MuseMarkdownRhythm.blockGap
    blankBetween -> MuseMarkdownRhythm.paragraphGap
    else -> 0.dp
}

/**
 * v1.97 (P2): 流式期间代码块的轻量预览 — 保留给非代码语言(如卡片未达阈值)的早期帧。
 */
@Composable
private fun StreamingCodePreview(block: MarkdownBlock.CodeBlock, style: TextStyle, codeBgColor: Color) {
    Surface(
        color = codeBgColor,
        // v2.x: 代码块圆角对齐设计稿"代码块=12dp"档(原 8dp 与行内代码同级,块感不足)
        shape = MuseShapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = block.code,
            style = style.copy(fontFamily = MuseMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(MuseMarkdownRhythm.blockInner)
                .fillMaxWidth(),
        )
    }
}

/** 尾部窗口固定，增加预算只向后扩展前文，结束流式时已显示的块仍然可见。 */
internal fun markdownVisibleIndices(total: Int, budget: Int): List<Int> {
    if (total <= budget) return (0 until total).toList()
    val tail = minOf(STREAMING_BLOCK_CAP / 2, budget / 2)
    return (0 until (budget - tail)) + ((total - tail) until total)
}

/**
 * 块揭示预算：流式期用 [STREAMING_BLOCK_CAP]；结束后沿用流式最后一帧的预算（[streamedBudget]），
 * 使完成帧可见块集合与流式帧一致；没有流式经历的历史消息仍用 [STATIC_BLOCK_CAP]。
 */
internal fun markdownTransitionBudget(isStreaming: Boolean, streamedBudget: Int?): Int =
    if (isStreaming) STREAMING_BLOCK_CAP else streamedBudget?.coerceAtLeast(STREAMING_BLOCK_CAP) ?: STATIC_BLOCK_CAP

/** 代码块自动折叠阈值（行）。 */
internal const val CODE_AUTO_COLLAPSE_LINES = 30

/**
 * 代码块展开状态：0=自动（按阈值折叠），1=用户展开，2=用户折叠。
 * 用户选择按块位保存，流式续写导致行数变化时不被重置。
 */
internal fun codeBlockExpanded(userChoice: Int, lineCount: Int, threshold: Int = CODE_AUTO_COLLAPSE_LINES): Boolean =
    when (userChoice) {
        1 -> true
        2 -> false
        else -> lineCount <= threshold
    }

private const val STREAMING_BLOCK_CAP = 30

/** 非流式长文首屏渲染的块数上限;超出后由用户逐页展开。 */
internal const val STATIC_BLOCK_CAP = 120

/** 超长代码分块布局阈值与每块行数。 */
internal const val LARGE_CODE_CHUNK_THRESHOLD = 1000
internal const val LARGE_CODE_CHUNK_LINES = 200

/** 表格列宽测量时去掉的行内标记（仅用于估宽，不参与展示）。 */
private val INLINE_MARKUP_FOR_MEASURE = Regex("\\*\\*|`|\\[|\\]|\\([^)]*\\)")

// 流式渐进卡片的最小代码长度与档位口径统一由 [ProgressiveCard] 提供：
// 低于它不渲染卡片（避免半句 HTML 闪一下又重绘），达到后按几何档位逐步呈现。

/**
 * Phase 8.3: 支持链接点击的行内格式化 Text。
 *
 * - 渲染 [parseInline] 产出的 AnnotatedString(含 URL tag 注解)
 * - 点击链接区域 → 弹出二次确认对话框 → 用户确认后 Intent.ACTION_VIEW 打开外链
 * - 普通区域点击无响应(不干扰列表/卡片选中)
 *
 * v1.97: URL 点击增加二级确认(MuseDialog),避免误触打开外部链接。
 *        对话框提供"打开"和"复制链接"两个操作。
 */
@Composable
private fun LinkableText(
    annotatedText: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    focusForeground: Color? = null,
) {
    if (!hasUrlAnnotations(annotatedText)) {
        Text(
            text = annotatedText,
            style = style,
            color = color,
            modifier = modifier,
        )
        return
    }
    val context = LocalContext.current
    val nativeSource by rememberUpdatedState(LocalNativeChatLinkSource.current)
    val nativeOpener by rememberUpdatedState(LocalNativeChatLinkOpener.current)

    fun openNativeUrl(url: String): Boolean {
        if (!NativeChatDestination.isNativeUrl(url)) return false
        val destination = NativeChatDestination.parse(url)
        val source = nativeSource
        val opener = nativeOpener
        if (destination != null && source != null && opener != null) {
            opener(source, destination)
        } else {
            MuseToast.show(context.getString(R.string.chat_native_link_unavailable))
        }
        return true
    }

    val requestWebLink = LocalWebLinkAction.current
    val activate by rememberUpdatedState<(String) -> Unit> { url ->
        if (!openNativeUrl(url)) requestWebLink(url, false)
    }
    val links = remember(annotatedText) {
        annotatedText.getStringAnnotations("URL", 0, annotatedText.length).filter { it.start < it.end }
    }
    val focusColor = MaterialTheme.colorScheme.secondaryContainer
    val linkedText = remember(annotatedText, focusColor, focusForeground) {
        buildAnnotatedString {
            append(annotatedText)
            links.forEach { link ->
                addLink(
                    LinkAnnotation.Clickable(
                        tag = link.item,
                        styles = TextLinkStyles(
                            focusedStyle = SpanStyle(color = focusForeground ?: Color.Unspecified, background = focusColor),
                        ),
                        linkInteractionListener = { activate(link.item) },
                    ),
                    link.start,
                    link.end,
                )
            }
        }
    }
    val selectableBody = LocalSelectableMessageBody.current
    val resources = LocalResources.current
    val actions = buildList {
        val distinct = links.distinctBy { it.item }
        distinct.forEach { link ->
            val label = annotatedText.subSequence(link.start, link.end).text
            if (link.item.isWebLink()) {
                val target = if (label == link.item) label else "$label (${link.item})"
                add(
                    CustomAccessibilityAction(target) {
                        requestWebLink(link.item, false)
                        true
                    },
                )
            } else if (NativeChatDestination.parse(link.item) != null && nativeSource != null && nativeOpener != null) {
                add(CustomAccessibilityAction(label) { openNativeUrl(link.item) })
            }
        }
        if (!selectableBody) {
            distinct.filter { it.item.isWebLink() }.forEach { link ->
                val label = annotatedText.subSequence(link.start, link.end).text
                add(
                    CustomAccessibilityAction(resources.getString(R.string.access_open_direct, label, link.item)) {
                        requestWebLink(link.item, true)
                        true
                    },
                )
            }
        }
    }
    var layoutResult by remember(annotatedText) { mutableStateOf<TextLayoutResult?>(null) }
    val latestRequest by rememberUpdatedState(requestWebLink)
    Text(
        text = linkedText,
        style = style,
        color = color,
        onTextLayout = { layoutResult = it },
        modifier = modifier.semantics {
            // 每条链接自带焦点和点击动作，附加快捷动作受平台数量限制。
            if (actions.isNotEmpty()) customActions = actions.take(30)
        }.pointerInput(annotatedText, selectableBody) {
            if (selectableBody) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val layout = layoutResult ?: return@awaitEachGesture
                val position = layout.getOffsetForPosition(down.position)
                if (position !in annotatedText.indices || !layout.getBoundingBox(position).contains(down.position)) {
                    return@awaitEachGesture
                }
                val link = links.firstOrNull { position in it.start until it.end && it.item.isWebLink() }
                    ?: return@awaitEachGesture
                val finished = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.singleOrNull() ?: break
                        if (!change.pressed || change.isConsumed ||
                            (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                        ) {
                            break
                        }
                    }
                    true
                }
                if (finished == null) {
                    latestRequest(link.item, true)
                    // 长按已执行，抬手时不能再触发一次普通点击。
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            }
        },
    )
}

private fun String.isWebLink(): Boolean = startsWith("http://") || startsWith("https://")

private val LocalWebLinkAction = staticCompositionLocalOf<(String, Boolean) -> Unit> {
    error("Markdown link scope missing")
}

@Composable
private fun MarkdownColumn(modifier: Modifier, identity: String, content: @Composable ColumnScope.() -> Unit) {
    val request = rememberWebLinkAction(identity)
    CompositionLocalProvider(LocalWebLinkAction provides request) {
        Column(modifier = modifier, content = content)
    }
}

internal class LinkConfirmation {
    var skip by mutableStateOf(false)
        private set

    fun confirmed(rememberChoice: Boolean, launched: Boolean) {
        if (rememberChoice && launched) skip = true
    }
}

internal val LocalChatLinkConsent = staticCompositionLocalOf<MutableState<Boolean>?> { null }

@Composable
internal fun rememberChatLinkConsent(sessionId: String?): MutableState<Boolean>? =
    remember(sessionId) { if (sessionId.isNullOrBlank()) null else mutableStateOf(false) }

@Composable
internal fun rememberWebLinkAction(identity: String): (String, Boolean) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val sessionConsent = LocalChatLinkConsent.current
    var pendingUrl by remember(identity, sessionConsent) { mutableStateOf<String?>(null) }
    val consent: MutableState<Boolean> = sessionConsent ?: remember(identity) { mutableStateOf(false) }

    fun openUrl(url: String): Boolean = resultOf {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }.onError { msg, _ ->
        MuseToast.show(resources.getString(R.string.markdown_open_link_failed, msg))
    }.getOrNull() != null

    pendingUrl?.let { url ->
        var skipDraft by remember(identity, sessionConsent, url) { mutableStateOf(false) }
        io.zer0.muse.ui.common.feedback.MuseDialog(
            onDismissRequest = { pendingUrl = null },
            title = stringResource(R.string.markdown_open_link_confirm_title),
            content = {
                Column {
                    Text(stringResource(R.string.markdown_open_link_confirm_message))
                    Spacer(Modifier.height(MuseSpacing.sm))
                    Text(text = url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(MuseSpacing.md))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                            .toggleable(value = skipDraft, role = Role.Checkbox) { skipDraft = it }
                            .heightIn(min = MusePaddings.touchTarget),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        io.zer0.muse.ui.common.form.MuseCheckbox(checked = skipDraft, onCheckedChange = null)
                        Text(
                            text = stringResource(
                                if (sessionConsent == null) R.string.access_skip_links else R.string.access_skip_chat_links,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmText = stringResource(R.string.markdown_open_link_confirm_open),
            onConfirm = {
                pendingUrl = null
                val confirmation = LinkConfirmation()
                confirmation.confirmed(skipDraft, openUrl(url))
                if (confirmation.skip) consent.value = true
            },
            dismissText = stringResource(R.string.markdown_open_link_confirm_copy),
            onDismiss = {
                pendingUrl = null
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                resultOf { checkNotNull(clipboard).setPrimaryClip(ClipData.newPlainText("url", url)) }
                    .onSuccess { MuseToast.show(resources.getString(R.string.markdown_link_copied)) }
                    .onError { _, _ -> MuseToast.show(resources.getString(R.string.common_save_failed)) }
            },
        )
    }
    return { url, direct ->
        when {
            !url.isWebLink() -> MuseToast.show(resources.getString(R.string.markdown_only_http))
            direct || consent.value -> openUrl(url)
            else -> pendingUrl = url
        }
    }
}

/**
 * 代码块视图: 等宽字体 + 暖纸深色背景 + 横向滚动 + 行号 + 复制 + 折叠。
 *
 * Phase 8.3 增强:
 *  - 行号: 左侧 gutter 等宽对齐(右对齐数字)
 *  - 复制按钮: 右上角 ContentCopy 图标,Toast "已复制 N 行代码"
 *  - 自动折叠: 超过 30 行的代码块默认折叠(显示前 10 行),底部"展开 N 行"按钮
 */
@Composable
private fun CodeBlockView(block: MarkdownBlock.CodeBlock, stateKey: String) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    // 用统一的换行分割：\r\n 的每行末尾若残留 \r，行数与折叠判断都会偏。
    val codeLines = remember(block.code) { block.code.split(MARKDOWN_LINE_SPLIT) }
    val lineCount = codeLines.size
    val autoCollapseThreshold = CODE_AUTO_COLLAPSE_LINES
    val previewLineCount = 10
    // 折叠状态按消息内块位保存: 流式续写更换 code 时不重置,完成帧与流式末帧保持同一展开态。
    var userChoice by rememberSaveable(stateKey) { mutableStateOf(0) }
    val expanded = codeBlockExpanded(userChoice, lineCount, autoCollapseThreshold)
    // 超长代码展开后按 [LARGE_CODE_CHUNK_LINES] 行分块布局,避免一次排版上万行。
    var revealedLines by remember(stateKey) { mutableStateOf(LARGE_CODE_CHUNK_LINES) }
    val chunked = expanded && lineCount > LARGE_CODE_CHUNK_THRESHOLD
    val displayedLines = when {
        !expanded -> codeLines.take(previewLineCount)
        chunked -> codeLines.take(revealedLines.coerceAtLeast(LARGE_CODE_CHUNK_LINES))
        else -> codeLines
    }
    val hiddenCount = lineCount - previewLineCount

    // v2.x: 代码块上下留白交给 markdownBlockGap,块内不再自带 Spacer;
    // 圆角升到 MuseShapes.medium(12dp,设计稿"代码块"档),内边距走阅读节奏令牌。
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MuseShapes.medium,
        tonalElevation = MuseElevation.low,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(MuseMarkdownRhythm.blockInner)) {
            // 顶部行: language 标签 + 复制按钮 + 行数
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    block.language?.takeIf { it.isNotBlank() }?.let { lang ->
                        Text(
                            text = lang,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(R.string.markdown_line_count, lineCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MuseTactileButton(
                    icon = MuseIcons.copy,
                    onClick = {
                        // L6 已知限制: 复制代码未标注敏感(如含密钥的代码块),统一以纯文本写入剪贴板;
                        // 后续可结合内容检测判断是否敏感,暂不实现(工作量较大)。
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("code", block.code))
                        MuseToast.show(localizedResources.getString(R.string.markdown_copied_lines, lineCount))
                    },
                    contentDescription = stringResource(R.string.markdown_copy_code_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    iconSize = 16.dp,
                )
            }
            Spacer(Modifier.height(MusePaddings.labelVerticalGap))
            // 代码内容: 行号 + 代码
            // Phase 10.5: 行号右对齐 + 固定宽度(按总行数位数计算),1/10/100 对齐美观
            // L-MD15 修复: gutter 宽度用文件级常量计算(原先 10/16 硬编码)
            val gutterWidth = (lineCount.toString().length * GUTTER_CHAR_WIDTH_DP).coerceAtLeast(GUTTER_MIN_WIDTH_DP).dp
            val codeTextColor = MaterialTheme.colorScheme.onSurfaceVariant
            val gutterText = remember(displayedLines.size) {
                (1..displayedLines.size).joinToString("\n")
            }
            val joinedCode = remember(displayedLines, expanded, hiddenCount) {
                buildString {
                    displayedLines.forEachIndexed { idx, line ->
                        if (idx > 0) append('\n')
                        if (!expanded && idx == previewLineCount - 1 && hiddenCount > 0) {
                            append(line)
                            append("  // …")
                        } else {
                            append(line)
                        }
                    }
                }
            }
            val chunkRemaining = if (chunked) lineCount - displayedLines.size else 0
            val highlightedCode = CodeHighlighter.highlight(joinedCode, block.language)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                Text(
                    text = gutterText,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = MuseMonoFontFamily,
                        textAlign = TextAlign.End,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = false,
                    modifier = Modifier.width(gutterWidth).padding(end = 8.dp),
                )
                Box {
                    Text(
                        text = highlightedCode,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = MuseMonoFontFamily,
                        ),
                        color = codeTextColor,
                        softWrap = false,
                    )
                    // 折叠时在底部叠加从透明到背景色的渐变,营造"未完待续"的视觉提示
                    if (!expanded && hiddenCount > 0) {
                        val bgColor = MaterialTheme.colorScheme.surfaceVariant
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        0.5f to Color.Transparent,
                                        1.0f to bgColor,
                                    ),
                                ),
                        )
                    }
                }
            }
            // 折叠/展开按钮(仅当超过阈值时显示)
            if (lineCount > autoCollapseThreshold) {
                Spacer(Modifier.height(4.dp))
                Surface(
                    color = Color.Transparent,
                    shape = MuseShapes.extraSmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        // H-MD6 修复: clickable 加 role=Role.Button 无障碍语义;
                        // heightIn(min=48.dp) 保证触摸目标≥48dp(原先 vertical=6.dp 仅约 28dp)
                        .heightIn(min = 48.dp)
                        .clickable(
                            role = Role.Button,
                            onClick = { userChoice = if (expanded) 2 else 1 },
                        )
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            stateDescription = localizedResources.getString(
                                if (expanded) R.string.ux91_traceui_expanded else R.string.ux91_traceui_collapsed,
                            )
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                            // 图标仅为视觉提示,语义由外层按钮的 stateDescription 表达
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.size(4.dp))
                        Text(
                            text = if (expanded) {
                                stringResource(
                                    R.string.common_collapse,
                                )
                            } else {
                                stringResource(R.string.markdown_collapse_remaining, hiddenCount)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            // 超长代码展开后按块递增显示,避免一次排版全部行。
            if (chunkRemaining > 0) {
                Spacer(Modifier.height(4.dp))
                MuseTactileButton(
                    icon = MuseIcons.chevronDown,
                    onClick = { revealedLines += LARGE_CODE_CHUNK_LINES },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    contentDescription = localizedResources.getString(R.string.markdown_collapse_remaining, chunkRemaining),
                    tint = MaterialTheme.colorScheme.primary,
                    iconSize = 16.dp,
                )
            }
        }
    }
}

/** 列表项视图: 缩进 + 符号(• 或 1.)。 */
@Composable
private fun ListItemView(
    block: MarkdownBlock.ListItem,
    baseStyle: TextStyle,
    baseColor: Color,
    linkColor: Color,
    codeBgColor: Color,
    citationUrls: List<String>,
    citationColor: Color,
    markerStyle: TextStyle,
    markerWidth: Dp,
    disableLinks: Boolean,
    inlineCodeColor: Color,
    focusForeground: Color?,
) {
    val marker = if (block.ordered) "${block.index}." else "•"
    // Phase 8.5 修复: parseInline 用 remember 缓存,与 Paragraph/Heading 路径保持一致
    val annotated = remember(block.text, baseColor, linkColor, codeBgColor, citationUrls, citationColor, inlineCodeColor) {
        parseInline(block.text, baseColor, linkColor, codeBgColor, citationUrls, citationColor, inlineCodeColor)
    }
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = marker,
            style = markerStyle,
            color = baseColor,
            maxLines = 1,
            modifier = Modifier.width(markerWidth),
        )
        if (disableLinks) {
            Text(text = annotated, style = baseStyle, color = baseColor, modifier = Modifier.weight(1f))
        } else {
            LinkableText(
                annotatedText = annotated,
                style = baseStyle,
                color = baseColor.takeIf { focusForeground != null } ?: Color.Unspecified,
                focusForeground = focusForeground,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 引用块视图: 左侧色条 + 浅背景。 */
@Composable
private fun QuoteView(
    block: MarkdownBlock.Quote,
    baseStyle: TextStyle,
    baseColor: Color,
    linkColor: Color,
    codeBgColor: Color,
    quoteTextColor: Color,
    citationUrls: List<String> = emptyList(),
    citationColor: Color = linkColor,
    disableLinks: Boolean = false,
    inlineCodeColor: Color = Color.Unspecified,
    focusForeground: Color? = null,
) {
    // Phase 8.5 修复: parseInline 用 remember 缓存,与 Paragraph/Heading 路径保持一致
    val annotated = remember(block.text, baseColor, linkColor, codeBgColor, citationUrls, citationColor, inlineCodeColor) {
        parseInline(block.text, baseColor, linkColor, codeBgColor, citationUrls, citationColor, inlineCodeColor)
    }
    // 引用排版统一走 MuseQuoteTokens（2dp 竖条 + 12dp 间距 + 正体高可读性，避免中文字体伪斜体发虚）
    val accentColor = MaterialTheme.colorScheme.outline
    val barWidthDp = MuseQuoteTokens.barWidth
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val barWidthPx = barWidthDp.toPx()
                val radiusPx = barWidthPx / 2f
                drawRoundRect(
                    color = accentColor,
                    topLeft = Offset.Zero,
                    size = Size(barWidthPx, size.height),
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                )
            }
            .padding(
                start = barWidthDp + MuseQuoteTokens.barGap,
                top = MuseQuoteTokens.paddingVertical,
                bottom = MuseQuoteTokens.paddingVertical,
                end = MuseQuoteTokens.paddingEnd,
            ),
    ) {
        if (disableLinks) {
            Text(text = annotated, style = baseStyle, color = quoteTextColor, modifier = Modifier.fillMaxWidth())
        } else {
            LinkableText(
                annotatedText = annotated,
                style = baseStyle,
                color = quoteTextColor,
                focusForeground = focusForeground,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * 行内格式解析: 粗体 **...** / 斜体 *...* / 行内代码 `...` / 链接 [...](...) /
 * 引用编号 [N](Phase 8.4 UrlCitation)。
 *
 * 颜色由调用方传入(buildAnnotatedString 内部非 @Composable,无法读 MaterialTheme)。
 * 解析顺序: 链接 [text](url) > 引用编号 [N] > 行内代码 > 粗体 > 斜体(正则 alternation 一次扫描)。
 * 嵌套语法(如 **`code`**)未完全支持,常见用法覆盖即可。
 *
 * Phase 8.4 UrlCitation: 当 [citationUrls] 非空时,文本中的 [N](N 为正整数)会被
 * 渲染为 secondary 色可点击注解,点击跳转到 citationUrls[N-1]。注意 [text](url)
 * 形式的标准 markdown 链接优先匹配,避免误把链接文本里的数字当引用。
 */
fun parseInline(
    text: String,
    baseColor: Color = Color.Unspecified,
    linkColor: Color = Color.Unspecified,
    codeBgColor: Color = Color.Unspecified,
    citationUrls: List<String> = emptyList(),
    citationColor: Color = linkColor,
    inlineCodeColor: Color = Color.Unspecified,
): AnnotatedString {
    if (!hasInlineMarkdownSyntax(text, citationUrls.isNotEmpty())) {
        return AnnotatedString(CjkLatinSpacing.format(text))
    }
    return buildAnnotatedString {
        var lastEnd = 0
        var lastRealChar: Char? = null

        fun appendPlainSegment(raw: String) {
            if (raw.isEmpty()) return
            val spaced = CjkLatinSpacing.format(raw)
            if (CjkLatinSpacing.needsEdgeGap(lastRealChar, spaced.firstOrNull())) {
                append(CjkLatinSpacing.THIN_SPACE)
            }
            appendSegmentWithCitations(
                spaced,
                citationUrls,
                citationColor,
                CITATION_REGEX,
                baseColor,
                linkColor,
            )
            lastRealChar = spaced.lastOrNull() ?: lastRealChar
        }

        INLINE_REGEX.findAll(text).forEach { match ->
            if (match.range.first > lastEnd) {
                appendPlainSegment(text.substring(lastEnd, match.range.first))
            }
            when {
                // 链接 [text](url) — group 1=text, 2=url
                match.groupValues[1].isNotEmpty() -> {
                    val linkText = CjkLatinSpacing.format(match.groupValues[1])
                    val url = match.groupValues[2]
                    if (CjkLatinSpacing.needsEdgeGap(lastRealChar, linkText.firstOrNull())) {
                        append(CjkLatinSpacing.THIN_SPACE)
                    }
                    pushStringAnnotation(tag = "URL", annotation = url)
                    withStyle(
                        SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline,
                        ),
                    ) {
                        append(linkText)
                    }
                    pop()
                    lastRealChar = linkText.lastOrNull() ?: lastRealChar
                }
                // 行内代码 `...` — group 3
                match.groupValues[3].isNotEmpty() -> {
                    val codeText = match.groupValues[3]
                    if (lastRealChar != null && !lastRealChar!!.isWhitespace() && CjkLatinSpacing.isCjk(lastRealChar!!)) {
                        append(CjkLatinSpacing.THIN_SPACE)
                    }
                    withStyle(
                        SpanStyle(
                            fontFamily = MuseMonoFontFamily,
                            color = inlineCodeColor,
                            background = codeBgColor,
                        ),
                    ) {
                        append('\u200A')
                        append(codeText)
                        append('\u200A')
                    }
                    val nextChar = text.getOrNull(match.range.last + 1)
                    if (nextChar != null && !nextChar.isWhitespace() && CjkLatinSpacing.isCjk(nextChar)) {
                        append(CjkLatinSpacing.THIN_SPACE)
                        lastRealChar = CjkLatinSpacing.THIN_SPACE
                    } else {
                        lastRealChar = codeText.lastOrNull() ?: lastRealChar
                    }
                }
                // 粗体 **...** — group 4
                match.groupValues[4].isNotEmpty() -> {
                    val boldText = CjkLatinSpacing.format(match.groupValues[4])
                    if (CjkLatinSpacing.needsEdgeGap(lastRealChar, boldText.firstOrNull())) {
                        append(CjkLatinSpacing.THIN_SPACE)
                    }
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(boldText)
                    }
                    lastRealChar = boldText.lastOrNull() ?: lastRealChar
                }
                // 斜体 *...* — group 5
                match.groupValues[5].isNotEmpty() -> {
                    val italicText = CjkLatinSpacing.format(match.groupValues[5])
                    if (CjkLatinSpacing.needsEdgeGap(lastRealChar, italicText.firstOrNull())) {
                        append(CjkLatinSpacing.THIN_SPACE)
                    }
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(italicText)
                    }
                    lastRealChar = italicText.lastOrNull() ?: lastRealChar
                }
            }
            lastEnd = match.range.last + 1
        }
        if (lastEnd < text.length) {
            appendPlainSegment(text.substring(lastEnd))
        }
    }
}

/**
 * Phase 8.4: 把一段普通文本中的 [N] 引用编号渲染为可点击 URL 注解。
 * 仅当 N 在 citationUrls 范围内时才注解,其他 [N] 当普通文本输出。
 *
 * v1.97: 增加纯文本 URL 自动识别(linkify 式自动链接)。
 * 普通文本中的 http/https URL 会被自动渲染为 primary 色可点击链接。
 * URL 优先于 [N] 引用扫描,避免 URL 内的 [数字] 被误匹配。
 *
 * Phase 8.5 清理: 移除未使用的 mainRanges / segmentOffset 参数(原设计用于防止
 * [N] 引用扫描误入 [text](url) 内部,但 citationRegex 只匹配纯数字 [N],
 * 与 [text](url) 的 [非空文本](...) 结构天然不重叠,无需此保护)。
 */
private fun AnnotatedString.Builder.appendSegmentWithCitations(
    segment: String,
    citationUrls: List<String>,
    citationColor: Color,
    citationRegex: Regex,
    baseColor: Color,
    linkColor: Color = citationColor,
) {
    if (segment.isEmpty()) {
        append(segment)
        return
    }
    // v1.97: 先扫描纯文本 URL,把文本切成 URL 段和普通段
    var urlLast = 0
    URL_AUTOLINK_REGEX.findAll(segment).forEach { urlMatch ->
        // URL 之前的普通文本走 [N] 引用扫描
        if (urlMatch.range.first > urlLast) {
            appendCitationOnly(
                segment.substring(urlLast, urlMatch.range.first),
                citationUrls,
                citationColor,
                citationRegex,
            )
        }
        // URL 本身渲染为 primary 色可点击链接
        val url = urlMatch.value
        pushStringAnnotation(tag = "URL", annotation = url)
        withStyle(
            SpanStyle(
                color = linkColor,
                textDecoration = TextDecoration.Underline,
            ),
        ) {
            append(url)
        }
        pop()
        urlLast = urlMatch.range.last + 1
    }
    // URL 之后的剩余文本走 [N] 引用扫描
    if (urlLast < segment.length) {
        appendCitationOnly(
            segment.substring(urlLast),
            citationUrls,
            citationColor,
            citationRegex,
        )
    }
}

/**
 * v1.97: 把一段纯文本中的 [N] 引用编号渲染为可点击 URL 注解(不含 URL 自动识别)。
 * 从 appendSegmentWithCitations 抽出,供 URL 分段后的普通文本复用。
 */
private fun AnnotatedString.Builder.appendCitationOnly(
    text: String,
    citationUrls: List<String>,
    citationColor: Color,
    citationRegex: Regex,
) {
    if (citationUrls.isEmpty() || text.isEmpty()) {
        append(text)
        return
    }
    var segLast = 0
    citationRegex.findAll(text).forEach { cm ->
        if (cm.range.first > segLast) {
            append(text.substring(segLast, cm.range.first))
        }
        val n = cm.groupValues[1].toIntOrNull() ?: 0
        val url = citationUrls.getOrNull(n - 1)
        if (url != null) {
            pushStringAnnotation(tag = "URL", annotation = url)
            withStyle(
                SpanStyle(
                    color = citationColor,
                    fontWeight = FontWeight.Bold,
                ),
            ) {
                append(cm.value)
            }
            pop()
        } else {
            append(cm.value)
        }
        segLast = cm.range.last + 1
    }
    if (segLast < text.length) {
        append(text.substring(segLast))
    }
}

/**
 * Markdown 表格渲染。
 *
 * 列宽按内容测量后夹在 [MarkdownTableLayout.MIN_COLUMN_DP]..[MAX_COLUMN_DP],
 * 总宽超出可用宽度时横向滚动;逐列应用分隔线声明的对齐;大表按页揭示行
 * (流式首屏 30 行 / 静态 40 行,每次「显示更多行」追加 100 行)。
 */
internal val LocalMarkdownTableExport = staticCompositionLocalOf<((MarkdownTableCsv) -> Unit)?> { null }

@Composable
private fun TableView(
    table: MarkdownBlock.Table,
    baseColor: Color,
    linkColor: Color,
    codeBgColor: Color,
    citationUrls: List<String>,
    citationColor: Color,
    messageColors: ChatMessageBodyColors? = null,
    streaming: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val rowLineColor = scheme.onSurface.copy(alpha = 0.13f)
    val headerBg = scheme.primary.copy(alpha = 0.08f)
    val rowSurface = chatMessageSurface(scheme.surfaceVariant, messageColors?.surface)
    val headerSurface = chatMessageSurface(headerBg, rowSurface)
    val headerPaint = messageColors?.paint(scheme.onSurface, headerSurface)
    val rowPaint = messageColors?.paint(scheme.onSurfaceVariant, rowSurface)
    val headerColor = headerPaint?.foreground ?: scheme.onSurface
    val rowColor = rowPaint?.foreground ?: baseColor
    val headerLink = if (messageColors != null && headerPaint != null) {
        messageColors.readableForeground(scheme.primary, headerPaint, headerSurface)
    } else {
        linkColor
    }
    val headerCitation = if (messageColors != null && headerPaint != null) {
        messageColors.readableForeground(scheme.secondary, headerPaint, headerSurface)
    } else {
        citationColor
    }
    val rowLink = if (messageColors != null && rowPaint != null) {
        messageColors.readableForeground(scheme.primary, rowPaint, rowSurface)
    } else {
        linkColor
    }
    val rowCitation = if (messageColors != null && rowPaint != null) {
        messageColors.readableForeground(scheme.secondary, rowPaint, rowSurface)
    } else {
        citationColor
    }
    val inlineCodeColor = scheme.onSurfaceVariant.takeIf { messageColors != null } ?: Color.Unspecified
    val columnCount = maxOf(table.headers.size, table.rows.maxOfOrNull { it.size } ?: 0, 1)

    // 大表按页揭示;流式首屏 30 行、静态首屏 40 行,每次追加 100 行。
    var revealedRows by remember(table.headers.size, table.rows.firstOrNull()) {
        mutableStateOf(0)
    }
    val visibleRowCount = MarkdownTableLayout.visibleRows(table.rows.size, revealedRows, streaming)
    val hiddenRows = MarkdownTableLayout.hiddenRows(table.rows.size, revealedRows, streaming)
    val shownRows = table.rows.subList(0, visibleRowCount)

    val density = LocalDensity.current
    val headerStyle = MaterialTheme.typography.labelMedium
    val bodyStyle = MaterialTheme.typography.bodySmall
    val cellTextMeasurer = rememberTextMeasurer()
    val preferredWidths = remember(table, visibleRowCount, density, headerStyle, bodyStyle) {
        val padPx = with(density) {
            (MuseMarkdownRhythm.tableCellHeader.calculateLeftPadding(LayoutDirection.Ltr).toPx() +
                MuseMarkdownRhythm.tableCellHeader.calculateRightPadding(LayoutDirection.Ltr).toPx())
        }
        List(columnCount) { col ->
            var maxWidthPx = 0
            fun measure(cell: String, style: TextStyle) {
                val plain = INLINE_MARKUP_FOR_MEASURE.replace(cell.take(256), "")
                val width = cellTextMeasurer.measure(plain.ifEmpty { " " }, style, maxLines = 1, softWrap = false).size.width
                if (width > maxWidthPx) maxWidthPx = width
            }
            measure(table.headers.getOrElse(col) { "" }, headerStyle)
            shownRows.take(MarkdownTableLayout.STREAMING_ROWS).forEach { row ->
                measure(row.getOrElse(col) { "" }, bodyStyle)
            }
            MarkdownTableLayout.clampColumnWidth(with(density) { (maxWidthPx + padPx).toDp().value })
        }
    }
    val alignmentFor: (Int) -> TableAlignment = { col ->
        table.alignments.getOrElse(col) { TableAlignment.NONE }
    }

    val export = LocalMarkdownTableExport.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MuseShapes.medium)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        val availableDp = maxWidth.value
        val widthsDp = MarkdownTableLayout.columnWidths(preferredWidths, availableDp)
        val scrollable = widthsDp.sum() > availableDp + 0.5f
        val tableModifier = if (scrollable) {
            Modifier.horizontalScroll(rememberScrollState())
        } else {
            Modifier.fillMaxWidth()
        }
        Column {
            if (export != null) {
                io.zer0.muse.ui.common.form.MuseTactileButton(
                    icon = MuseIcons.download,
                    contentDescription = stringResource(R.string.chat_table_save_csv),
                    modifier = Modifier.align(Alignment.End),
                    onClick = {
                        val rows = (listOf(table.headers) + table.rows).map { row ->
                            row.map { cell ->
                                parseInline(cell, baseColor, linkColor, codeBgColor, citationUrls, citationColor).text
                            }
                        }
                        export(MarkdownTableCsv(columnCount, rows))
                    },
                )
            }
            Column(modifier = tableModifier) {
                Row(modifier = if (scrollable) Modifier else Modifier.fillMaxWidth()) {
                    for (colIndex in 0 until columnCount) {
                        val header = table.headers.getOrElse(colIndex) { "" }
                        val annotated = remember(header, headerColor, headerLink, codeBgColor, citationUrls, headerCitation, inlineCodeColor) {
                            parseInline(header, headerColor, headerLink, codeBgColor, citationUrls, headerCitation, inlineCodeColor)
                        }
                        Text(
                            text = annotated,
                            style = headerStyle.withChatTextBackdrop(headerPaint),
                            color = headerColor,
                            modifier = Modifier
                                .width(widthsDp[colIndex].dp)
                                .background(headerBg)
                                .padding(MuseMarkdownRhythm.tableCellHeader),
                            textAlign = alignmentFor(colIndex).toTextAlign(),
                        )
                    }
                }
                MuseDivider(startIndent = 0.dp, color = rowLineColor, thickness = MusePaddings.dividerThickness)
                shownRows.forEachIndexed { rowIndex, row ->
                    Row(modifier = if (scrollable) Modifier else Modifier.fillMaxWidth()) {
                        for (colIndex in 0 until columnCount) {
                            val cell = row.getOrElse(colIndex) { "" }
                            val annotated = remember(cell, rowColor, rowLink, codeBgColor, citationUrls, rowCitation, inlineCodeColor) {
                                parseInline(cell, rowColor, rowLink, codeBgColor, citationUrls, rowCitation, inlineCodeColor)
                            }
                            Text(
                                text = annotated,
                                style = bodyStyle.withChatTextBackdrop(rowPaint),
                                color = rowColor,
                                modifier = Modifier
                                    .width(widthsDp[colIndex].dp)
                                    .padding(MuseMarkdownRhythm.tableCellBody),
                                textAlign = alignmentFor(colIndex).toTextAlign(),
                            )
                        }
                    }
                    if (rowIndex < shownRows.lastIndex || hiddenRows > 0) {
                        MuseDivider(startIndent = 0.dp, color = rowLineColor.copy(alpha = 0.5f), thickness = MusePaddings.dividerThickness)
                    }
                }
            }
            if (hiddenRows > 0) {
                io.zer0.muse.ui.common.form.MuseTextAction(
                    text = stringResource(R.string.markdown_table_more_rows, hiddenRows),
                    labelMaxLines = 2,
                    onClick = { revealedRows += MarkdownTableLayout.ROW_PAGE },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }
    }
}

/**
 * v1.0.53: 解析 cover 字段为本地文件。
 *
 * 规则:
 *  - "covers/xxx.jpg" → filesDir/covers/xxx.jpg
 *  - "file:///path/xxx.jpg" → 直接解析路径
 *  - 其他 → filesDir/xxx
 *  - 注入 [resolver] 时优先使用(测试/自定义存储)
 */
@Composable
private fun resolveCoverFile(cover: String, resolver: ((String) -> File?)?): File? {
    if (resolver != null) return resolver(cover)
    val context = LocalContext.current
    return when {
        cover.startsWith("covers/") -> File(File(context.filesDir, "covers"), cover.removePrefix("covers/"))
        cover.startsWith("file://") -> File(cover.removePrefix("file://"))
        else -> File(context.filesDir, cover)
    }
}

internal fun richBlockId(messageId: String, ordinal: Int, segment: Int = 0): String {
    val source = if (segment == 0) messageId else "$messageId:segment:$segment"
    return if (ordinal == 0) source else "$source:card:$ordinal"
}
