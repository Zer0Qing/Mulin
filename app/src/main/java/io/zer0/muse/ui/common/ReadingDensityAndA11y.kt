package io.zer0.muse.ui.common

import androidx.annotation.StringRes
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseBreakpoints

/**
 * 统一阅读密度预设，由单一「显示过程」开关驱动。
 *
 * - [QUIET]：隐藏常规思考过程、常规工具步骤与辅助元信息，仅保留正文与关键信息。
 * - [CLASSIC]：展开过程视图，并继续沿用用户已有的细粒度显示偏好。
 */
enum class ReadingDensityPreset(val showProcess: Boolean) {
    QUIET(showProcess = false),
    CLASSIC(showProcess = true),
    ;

    companion object {
        fun fromShowProcess(showProcess: Boolean): ReadingDensityPreset =
            if (showProcess) CLASSIC else QUIET
    }
}

/** 已有的单项显示偏好，切换安静/经典预设时不覆盖原值。 */
data class GranularMessageDisplayPreferences(
    val showModelName: Boolean = true,
    val showThinkingProcess: Boolean = true,
    val showToolProgress: Boolean = true,
    val showTokenUsage: Boolean = false,
)

/**
 * 最终生效的消息可见性配置。
 *
 * 错误、审批请求、来源引用与最终正文在两种预设下始终保持可达，防止安静模式遮蔽关键故障或风险确认。
 */
data class ResolvedMessageVisibility(
    val preset: ReadingDensityPreset,
    val showProcessDetails: Boolean,
    val showThinkingSteps: Boolean,
    val showRoutineToolSteps: Boolean,
    val showModelName: Boolean,
    val showTokenUsage: Boolean,
    val showFinalBody: Boolean = true,
    val showErrors: Boolean = true,
    val showApprovals: Boolean = true,
    val showCitations: Boolean = true,
)

/** 根据阅读密度预设与已有单项偏好计算最终可见性。 */
fun resolveReadingDensity(
    preset: ReadingDensityPreset,
    granular: GranularMessageDisplayPreferences,
): ResolvedMessageVisibility = when (preset) {
    ReadingDensityPreset.QUIET -> ResolvedMessageVisibility(
        preset = ReadingDensityPreset.QUIET,
        showProcessDetails = false,
        showThinkingSteps = false,
        showRoutineToolSteps = false,
        showModelName = false,
        showTokenUsage = false,
        showFinalBody = true,
        showErrors = true,
        showApprovals = true,
        showCitations = true,
    )
    ReadingDensityPreset.CLASSIC -> ResolvedMessageVisibility(
        preset = ReadingDensityPreset.CLASSIC,
        showProcessDetails = true,
        showThinkingSteps = granular.showThinkingProcess,
        showRoutineToolSteps = granular.showToolProgress,
        showModelName = granular.showModelName,
        showTokenUsage = granular.showTokenUsage,
        showFinalBody = true,
        showErrors = true,
        showApprovals = true,
        showCitations = true,
    )
}

/** 切换单一「显示过程」开关，同时完整保留既有细粒度偏好。 */
fun toggleShowProcessPreference(
    currentShowProcess: Boolean,
    granular: GranularMessageDisplayPreferences,
): Pair<ReadingDensityPreset, GranularMessageDisplayPreferences> =
    ReadingDensityPreset.fromShowProcess(!currentShowProcess) to granular

/** 无障碍实时区域播报紧急度。 */
enum class LiveRegionUrgency {
    POLITE,
    ASSERTIVE,
}

/** 减少动态效果策略。 */
data class ReducedMotionPolicy(
    val reducedMotionEnabled: Boolean,
    val allowLoopingAnimations: Boolean,
    val useSolidSurfaceFallback: Boolean,
    val transitionDurationMs: Int,
    val keepLiveStatusAnnouncements: Boolean = true,
)

/**
 * 根据系统动画缩放与用户偏好解析减少动态效果策略。
 *
 * 启用减少动态效果时停止循环动画并回退为实色表面，但状态播报始终保持开启，确保 TalkBack 与视觉状态不丢失。
 */
fun resolveReducedMotionPolicy(
    systemAnimatorScale: Float,
    userPrefersReducedMotion: Boolean = false,
    baseTransitionDurationMs: Int = 220,
): ReducedMotionPolicy {
    val reduced = userPrefersReducedMotion || !systemAnimatorScale.isFinite() || systemAnimatorScale <= 0f
    if (reduced) {
        return ReducedMotionPolicy(
            reducedMotionEnabled = true,
            allowLoopingAnimations = false,
            useSolidSurfaceFallback = true,
            transitionDurationMs = 0,
            keepLiveStatusAnnouncements = true,
        )
    }
    val clampedScale = systemAnimatorScale.coerceIn(0.1f, 5.0f)
    return ReducedMotionPolicy(
        reducedMotionEnabled = false,
        allowLoopingAnimations = true,
        useSolidSurfaceFallback = false,
        transitionDurationMs = (baseTransitionDurationMs.coerceAtLeast(0) * clampedScale).toInt(),
        keepLiveStatusAnnouncements = true,
    )
}

/**
 * 按「对象＋状态」格式拼装无障碍状态播报文本。
 *
 * 避免只读出“已完成/失败”等孤立状态词，让读屏用户在附件、任务回执和确认框里明确知道变化发生在哪个对象上。
 */
fun formatAccessibleStatus(subject: String, status: String): String {
    val cleanSubject = subject.trim()
    val cleanStatus = status.trim()
    return when {
        cleanSubject.isEmpty() && cleanStatus.isEmpty() -> ""
        cleanSubject.isEmpty() -> cleanStatus
        cleanStatus.isEmpty() -> cleanSubject
        else -> "$cleanSubject：$cleanStatus"
    }
}

/** 带紧急度的无障碍播报对象。 */
data class AccessibleStatusAnnouncement(
    val message: String,
    val urgency: LiveRegionUrgency,
)

/** 构造实时区域播报；错误与审批提示采用高优先级，常规状态采用礼貌播报。 */
fun buildAccessibleStatusAnnouncement(
    subject: String,
    status: String,
    isErrorOrApproval: Boolean = false,
): AccessibleStatusAnnouncement = AccessibleStatusAnnouncement(
    message = formatAccessibleStatus(subject, status),
    urgency = if (isErrorOrApproval) LiveRegionUrgency.ASSERTIVE else LiveRegionUrgency.POLITE,
)

/** 模态打开前的焦点锚点标识，用于关闭弹层或设置页后精确恢复焦点。 */
data class FocusAnchorKey(
    val scopeId: String,
    val elementId: String,
) {
    init {
        require(scopeId.isNotBlank()) { "scopeId must not be blank" }
        require(elementId.isNotBlank()) { "elementId must not be blank" }
    }
}

private data class ModalFocusEntry(
    val modalId: String,
    val anchor: FocusAnchorKey,
)

/**
 * 模态焦点锚点栈：记录打开弹层或设置前的焦点元素，弹层存在时屏蔽背景可聚焦态，关闭时恢复原焦点。
 */
class ModalFocusAnchorStack {
    private val stack = ArrayDeque<ModalFocusEntry>()

    fun pushAnchor(modalId: String, anchor: FocusAnchorKey) {
        require(modalId.isNotBlank()) { "modalId must not be blank" }
        val existingIndex = stack.indexOfLast { it.modalId == modalId }
        if (existingIndex >= 0) {
            stack.removeAt(existingIndex)
        }
        stack.addLast(ModalFocusEntry(modalId = modalId, anchor = anchor))
    }

    fun dismissAndRestore(modalId: String): FocusAnchorKey? {
        val index = stack.indexOfLast { it.modalId == modalId }
        if (index < 0) return null
        return stack.removeAt(index).anchor
    }

    fun activeModalId(): String? = stack.lastOrNull()?.modalId

    /** 存在活跃模态层时背景不可获取 Tab/焦点，防止焦点穿透到背景内容。 */
    fun isBackgroundFocusable(): Boolean = stack.isEmpty()
}

/** 响应式阅读视口分级。 */
enum class ReadingViewportTier {
    COMPACT,
    MEDIUM,
    EXPANDED,
}

/**
 * 响应式阅读布局参数（纯数值 dp 约束，不绑定具体像素实现）。
 */
data class ResponsiveReadingLayout(
    val viewportTier: ReadingViewportTier,
    val horizontalMarginDp: Int,
    val maxReadingWidthDp: Int,
    val effectiveContentWidthDp: Int,
    val allowDualPane: Boolean,
    val enableHorizontalTableScroll: Boolean,
)

private const val NARROW_COMPACT_WIDTH_DP = 360
private const val NARROW_COMPACT_MARGIN_DP = 12
private const val STANDARD_COMPACT_MARGIN_DP = 16
private const val MEDIUM_MARGIN_DP = 24
private const val EXPANDED_MARGIN_DP = 32
private const val MIN_READING_WIDTH_DP = 240
private const val MEDIUM_MAX_READING_WIDTH_DP = 680
private const val EXPANDED_MAX_READING_WIDTH_DP = 760
private const val LARGE_FONT_TABLE_SCROLL_THRESHOLD = 1.5f

/**
 * 根据窗口宽度与系统字体缩放计算阅读边距与平板最大阅读宽度。
 *
 * - 320dp 类极窄屏采用紧凑边距以保证正文可读区域；
 * - 平板端限制单行阅读最大宽度，避免超宽行扫读疲劳；
 * - 极窄屏或大字号（含 240% 字体缩放）下为表格启用横向滚动，防止截断。
 */
fun computeResponsiveReadingLayout(
    viewportWidthDp: Int,
    systemFontScale: Float = 1.0f,
): ResponsiveReadingLayout {
    val safeWidth = viewportWidthDp.coerceAtLeast(0)
    val safeScale = if (systemFontScale.isFinite() && systemFontScale > 0f) systemFontScale else 1.0f

    val tier = when {
        safeWidth >= MuseBreakpoints.EXPANDED_DP -> ReadingViewportTier.EXPANDED
        safeWidth >= MuseBreakpoints.MEDIUM_DP -> ReadingViewportTier.MEDIUM
        else -> ReadingViewportTier.COMPACT
    }

    val marginDp = when (tier) {
        ReadingViewportTier.COMPACT -> if (safeWidth <= NARROW_COMPACT_WIDTH_DP) {
            NARROW_COMPACT_MARGIN_DP
        } else {
            STANDARD_COMPACT_MARGIN_DP
        }
        ReadingViewportTier.MEDIUM -> MEDIUM_MARGIN_DP
        ReadingViewportTier.EXPANDED -> EXPANDED_MARGIN_DP
    }

    val availableWidth = (safeWidth - marginDp * 2).coerceAtLeast(0)
    val maxWidthDp = when (tier) {
        ReadingViewportTier.COMPACT -> availableWidth.coerceAtLeast(MIN_READING_WIDTH_DP)
        ReadingViewportTier.MEDIUM -> MEDIUM_MAX_READING_WIDTH_DP
        ReadingViewportTier.EXPANDED -> EXPANDED_MAX_READING_WIDTH_DP
    }

    return ResponsiveReadingLayout(
        viewportTier = tier,
        horizontalMarginDp = marginDp,
        maxReadingWidthDp = maxWidthDp,
        effectiveContentWidthDp = availableWidth.coerceAtMost(maxWidthDp),
        allowDualPane = tier == ReadingViewportTier.EXPANDED,
        enableHorizontalTableScroll = tier == ReadingViewportTier.COMPACT || safeScale >= LARGE_FONT_TABLE_SCROLL_THRESHOLD,
    )
}

/**
 * 独立字号状态：文档阅读器字号与聊天会话字号彼此隔离，同时叠加系统字体缩放倍率。
 */
data class IndependentFontScaleState(
    val chatFontScale: Float = 1.0f,
    val readerFontScale: Float = 1.0f,
) {
    fun withChatFontScale(scale: Float): IndependentFontScaleState = copy(
        chatFontScale = clampFontScale(scale),
    )

    fun withReaderFontScale(scale: Float): IndependentFontScaleState = copy(
        readerFontScale = clampFontScale(scale),
    )

    /** 计算最终生效倍率，保留系统 240% 等无障碍放大设置。 */
    fun effectiveScale(systemFontScale: Float, inDocumentReader: Boolean): Float {
        val safeSystem = if (systemFontScale.isFinite() && systemFontScale > 0f) systemFontScale else 1.0f
        val surfaceScale = if (inDocumentReader) readerFontScale else chatFontScale
        return safeSystem * clampFontScale(surfaceScale)
    }

    companion object {
        const val MIN_FONT_SCALE: Float = 0.85f
        const val MAX_FONT_SCALE: Float = 2.4f

        fun clampFontScale(scale: Float): Float {
            if (!scale.isFinite()) return 1.0f
            return scale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
        }
    }
}

/** 消息显式菜单动作枚举。 */
enum class MessageExplicitAction(@StringRes val labelRes: Int) {
    COPY(R.string.chat_action_copy),
    CONTINUE(R.string.chat_action_continue),
    CANCEL(R.string.chat_action_cancel),
    REPLY(R.string.chat_action_reply),
    REACT(R.string.chat_action_react),
    DELETE(R.string.chat_action_delete),
}

/** 显式菜单中的单条可执行项。 */
data class ExplicitMenuActionItem(
    val action: MessageExplicitAction,
    @StringRes val labelRes: Int,
    val requiresGesture: Boolean = false,
)

/** 当前消息上下文允许执行的动作集合。 */
data class MessageActionCapabilities(
    val hasCopyableText: Boolean,
    val canContinue: Boolean,
    val canCancel: Boolean,
    val canReply: Boolean = true,
    val canReact: Boolean = true,
    val canDelete: Boolean = true,
)

/**
 * 构建显式点按菜单项，确保复制、继续和取消等关键操作均不依赖长按或拖动手势即可完成。
 */
fun buildExplicitMessageMenuActions(
    capabilities: MessageActionCapabilities,
): List<ExplicitMenuActionItem> = buildList {
    if (capabilities.hasCopyableText) {
        add(ExplicitMenuActionItem(MessageExplicitAction.COPY, MessageExplicitAction.COPY.labelRes, requiresGesture = false))
    }
    if (capabilities.canContinue) {
        add(ExplicitMenuActionItem(MessageExplicitAction.CONTINUE, MessageExplicitAction.CONTINUE.labelRes, requiresGesture = false))
    }
    if (capabilities.canCancel) {
        add(ExplicitMenuActionItem(MessageExplicitAction.CANCEL, MessageExplicitAction.CANCEL.labelRes, requiresGesture = false))
    }
    if (capabilities.canReply) {
        add(ExplicitMenuActionItem(MessageExplicitAction.REPLY, MessageExplicitAction.REPLY.labelRes, requiresGesture = false))
    }
    if (capabilities.canReact) {
        add(ExplicitMenuActionItem(MessageExplicitAction.REACT, MessageExplicitAction.REACT.labelRes, requiresGesture = false))
    }
    if (capabilities.canDelete) {
        add(ExplicitMenuActionItem(MessageExplicitAction.DELETE, MessageExplicitAction.DELETE.labelRes, requiresGesture = false))
    }
}

/**
 * 校验关键动作（复制、继续、取消）在显式菜单中是否全部具备非手势等价入口。
 */
fun verifyExplicitActionParity(
    capabilities: MessageActionCapabilities,
    menuItems: List<ExplicitMenuActionItem>,
): Boolean {
    fun hasDirectMenuEntry(action: MessageExplicitAction): Boolean =
        menuItems.any { it.action == action && !it.requiresGesture }

    if (capabilities.hasCopyableText && !hasDirectMenuEntry(MessageExplicitAction.COPY)) return false
    if (capabilities.canContinue && !hasDirectMenuEntry(MessageExplicitAction.CONTINUE)) return false
    if (capabilities.canCancel && !hasDirectMenuEntry(MessageExplicitAction.CANCEL)) return false
    return true
}
