package io.zer0.muse.ui.taskcard

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.tools.DelegationChainTracker
import io.zer0.muse.ui.chat.ToolCallVisuals
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.formatToolDuration
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.museDividerStartIndent
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.uuid.Uuid

data class TaskCardData(
    val id: String,
    val title: String,
    val steps: List<TaskStep>,
    val phase: TaskCardPhase = TaskCardPhase.PLANNING,
    val isExpanded: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val retryOrigin: io.zer0.muse.tools.ToolRetryOrigin? = null,
) {
    /** 整体进度(0..1),只算 SUCCESS。 */
    val progress: Float
        get() = if (steps.isEmpty()) {
            0f
        } else {
            steps.count { it.status == TaskStepStatus.SUCCESS }.toFloat() / steps.size
        }

    /** 是否全部到达终态。 */
    val isAllDone: Boolean
        get() = steps.isNotEmpty() && steps.all { it.status.isTerminal }

    val allSucceeded: Boolean
        get() = steps.isNotEmpty() && steps.all { it.status == TaskStepStatus.SUCCESS }

    /** 是否有可重试的终态步骤(FAILED / TIMED_OUT)。 */
    val hasFailedSteps: Boolean
        get() = steps.any { it.status.isRetryable }

    /** 是否存在仍可被用户暂停的待执行步骤。 */
    val hasPausableSteps: Boolean
        get() = steps.any { it.status == TaskStepStatus.PENDING }

    /** 待执行步骤是否已全部设置暂停意图。 */
    val allPausableStepsPaused: Boolean
        get() = steps.filter { it.status == TaskStepStatus.PENDING }.let { pending ->
            pending.isNotEmpty() && pending.all { it.pauseRequested }
        }

    /** 超时步骤数(折叠态摘要用)。 */
    val timedOutSteps: Int
        get() = steps.count { it.status == TaskStepStatus.TIMED_OUT }

    /** 已取消步骤数(折叠态摘要用)。 */
    val cancelledSteps: Int
        get() = steps.count { it.status == TaskStepStatus.CANCELLED }

    /** 从首个实际开始到最后一个实际结束，重叠执行只计一次。 */
    val totalDurationMs: Long
        get() {
            if (!isAllDone) return 0L
            val timedSteps = steps.filter {
                it.status != TaskStepStatus.BUDGET_BLOCKED &&
                    (it.status != TaskStepStatus.CANCELLED || it.startedAt != null)
            }
            val firstStart = timedSteps.minOfOrNull { it.startedAt ?: return 0L } ?: return 0L
            val lastEnd = timedSteps.maxOf { step ->
                val finish = step.finishedAt ?: return 0L
                if (finish < (step.startedAt ?: return 0L)) return 0L
                finish
            }
            return lastEnd - firstStart
        }

    internal fun currentStepIndex(): Int {
        val running = steps.indexOfFirst { it.status == TaskStepStatus.RUNNING }
        if (running >= 0) return running
        val next = steps.indexOfFirst { it.status == TaskStepStatus.PENDING && !it.pauseRequested }
        return if (next >= 0) next else steps.indexOfFirst { it.status == TaskStepStatus.PENDING }
    }

    companion object {
        /**
         * 从工具调用列表构建任务卡(PLANNING 阶段,所有步骤 PENDING)。
         *
         * @param context 用于取字符串资源(标题)
         */
        fun fromToolCalls(
            context: Context,
            assistantId: Uuid,
            toolCalls: List<Pair<String, String>>,
            toolCallIds: List<String> = emptyList(),
        ): TaskCardData {
            val steps = toolCalls.mapIndexed { idx, (name, args) ->
                val delegateArgs = if (name == "delegate_agent") {
                    parseDelegateAgentArgs(args)
                } else {
                    DelegateAgentArgs("", "")
                }
                TaskStep(
                    id = "${assistantId}_$idx",
                    title = name,
                    detail = stepDetailFor(name, args, delegateArgs),
                    status = TaskStepStatus.PENDING,
                    toolCallIndex = idx,
                    toolName = name,
                    source = delegateArgs.assistantId,
                    // 审计修复 (2.6): 存完整参数供重试,detail 可能被截断
                    rawArgs = args,
                    toolCallId = toolCallIds.getOrNull(idx).orEmpty(),
                )
            }
            return TaskCardData(
                id = assistantId.toString(),
                title = context.getString(R.string.ux91_planui_operation_record),
                steps = steps,
                phase = TaskCardPhase.PLANNING,
            )
        }

        /**
         * v1.25: 解析 delegate_agent 工具的参数,提取 assistantId 与 task。
         */
        fun parseDelegateAgentArgs(argumentsJson: String): DelegateAgentArgs {
            return runCatching {
                val obj = io.zer0.common.AppJson.decodeFromString(JsonObject.serializer(), argumentsJson)
                val assistantId = (obj["assistantId"] as? JsonPrimitive)?.content?.trim().orEmpty()
                val task = (obj["task"] as? JsonPrimitive)?.content?.trim().orEmpty()
                DelegateAgentArgs(assistantId, task)
            }.getOrDefault(DelegateAgentArgs("", ""))
        }

        /**
         * 步骤摘要文本。
         *
         * 此前一律取 `args.take(200)`,于是 show_card 这类「参数就是整份 HTML」的工具
         * 会把一段被截断的 JSON 摆在卡片上方——用户看到的是 `{"title":...,"code":"<style>...`,
         * 既读不懂也挤占纵向空间,而真正的卡片就在它下面。这类工具的参数不是给人看的摘要,
         * 摘要应当说清「展示的是哪张卡」。
         */
        internal fun stepDetailFor(name: String, args: String, delegateArgs: DelegateAgentArgs): String = when {
            name == "delegate_agent" -> delegateArgs.task.take(60)
            name in CARD_TOOL_NAMES -> cardTitleOf(args).take(60)
            else -> args.take(200)
        }

        /** 从 show_card / render_data 的参数里取 title;取不到就返回空串(不显示摘要行)。 */
        private fun cardTitleOf(args: String): String = runCatching {
            val obj = io.zer0.common.AppJson.decodeFromString(JsonObject.serializer(), args)
            (obj["title"] as? JsonPrimitive)?.content?.trim().orEmpty()
        }.getOrDefault("")

        /** 参数是「整份卡片内容」而非可读摘要的工具。 */
        private val CARD_TOOL_NAMES = setOf("show_card", "render_data")
    }

    /** v1.25: delegate_agent 参数解析结果。 */
    data class DelegateAgentArgs(
        val assistantId: String,
        val task: String,
    )
}

/** 单个步骤。 */
data class TaskStep(
    val id: String,
    val title: String,
    val detail: String = "",
    val status: TaskStepStatus,
    val result: String = "",
    /** 开始执行时间戳(进入 RUNNING 时设置)。 */
    val startedAt: Long? = null,
    /** 结束时间戳(进入 SUCCESS / FAILED 时设置)。 */
    val finishedAt: Long? = null,
    /** 对应的 toolCall 索引(用于重试时定位)。 */
    val toolCallIndex: Int = -1,
    /** v0.49: 工具执行进度文本(如"正在搜索..."),null 或空时不显示。RUNNING 状态下由 SkillExecutor.onProgress 回调更新。 */
    val progressText: String? = null,
    /** v1.200: 步骤来源(Agent/团队名),用于泳道分组。 */
    val source: String = "",
    /** v1.200: 子步骤列表,用于团队/工作流结果下钻。 */
    val subSteps: List<TaskStep> = emptyList(),
    /** 审计修复 (2.6): 完整原始 tool 参数(JSON),用于重试。detail 是截断展示用。 */
    val rawArgs: String = "",
    /**
     * v2.6.7: 工具名。
     *
     * 步骤里原本只有 title/detail/result，无法判断这份 result 是哪类产物
     * （show_card 的卡片、generate_image 的图片…），于是计划卡里的产物只能
     * 被当文本截断展示。有工具名后才能复用 resolveDirectOutput 直接渲染。
     */
    val toolName: String = "",
    /** 当前回合内稳定的 tool_call id,用于单工具暂停与执行状态关联。 */
    val toolCallId: String = "",
    /**
     * 用户已请求暂停该步骤,但尚未执行真实工具。
     *
     * 仅 PENDING 步骤可被切换;正在执行的工具不做强杀,避免未知副作用。
     */
    val pauseRequested: Boolean = false,
    val traceCallId: String = "",
    val traceAttempts: Int = 1,
    val traceDispatchedAt: Long? = null,
    val traceFinishedAt: Long? = null,
    val traceGenerationId: String = "",
) {
    /** 单步耗时(毫秒),null 表示未完成。 */
    val durationMs: Long? get() = if (startedAt != null && finishedAt != null) finishedAt - startedAt else null
}

/** 步骤状态。 */
enum class TaskStepStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,

    /** 执行被取消(用户主动停止 / 流式中断),步骤未跑完。 */
    CANCELLED,

    /** 工具执行超时,被强制终止。 */
    TIMED_OUT,

    /** 工具达到预算上限，未执行。 */
    BUDGET_BLOCKED,

    ;

    /** 终态:状态不会再变化。 */
    val isTerminal: Boolean
        get() = this == SUCCESS || this == FAILED || this == CANCELLED || this == TIMED_OUT || this == BUDGET_BLOCKED

    /** 可重试:失败或超时(取消是用户主动停止,不主动提示重试)。 */
    val isRetryable: Boolean
        get() = this == FAILED || this == TIMED_OUT
}

/** 任务卡阶段。 */
enum class TaskCardPhase(val labelRes: Int) {
    PLANNING(R.string.task_card_phase_planning),
    EXECUTING(R.string.task_card_phase_executing),
    DONE(R.string.common_done),
}

internal val STEP_ICON_COLUMN_WIDTH = MuseIconSizes.iconMedium + MuseSpacing.sm

internal fun TaskStep.displayState(): ProgressStepState = when (status) {
    TaskStepStatus.PENDING -> if (pauseRequested) ProgressStepState.PAUSED else ProgressStepState.PENDING
    TaskStepStatus.RUNNING -> ProgressStepState.RUNNING
    TaskStepStatus.SUCCESS -> ProgressStepState.DONE
    TaskStepStatus.FAILED -> ProgressStepState.FAILED
    TaskStepStatus.CANCELLED -> ProgressStepState.CANCELLED
    TaskStepStatus.TIMED_OUT -> ProgressStepState.TIMED_OUT
    TaskStepStatus.BUDGET_BLOCKED -> ProgressStepState.BUDGET_BLOCKED
}

@Composable
internal fun TaskStep.displayTitle(): String =
    if (title == toolName && toolName.isNotBlank()) ToolCallVisuals.labelFor(toolName, LocalResources.current) else title

@Composable
fun TaskCard(
    data: TaskCardData,
    onToggleExpand: () -> Unit = {},
    onRetryStep: (String) -> Unit = {},
    onCancel: (() -> Unit)? = null,
    onTogglePause: () -> Unit = {},
    onToggleStepPause: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    delegationChain: List<DelegationChainTracker.ChainNode>? = null,
    onCardAction: ((String, io.zer0.muse.ui.markdown.CardAction) -> Unit)? = null,
) {
    val currentIndex = data.currentStepIndex()
    val current = data.steps.getOrNull(currentIndex)
    val summary = ProgressCardSummary(
        states = data.steps.map { it.displayState() },
        settled = data.isAllDone,
        currentIndex = currentIndex,
        currentTitle = current?.displayTitle(),
    )
    Surface(
        modifier = modifier.fillMaxWidth().padding(vertical = MuseSpacing.xs),
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            ProgressCardHeader(
                title = data.title,
                summary = summary,
                actionLabel = stringResource(if (data.isExpanded) R.string.action_collapse else R.string.common_expand),
                indicator = if (data.isExpanded) ProgressHeaderIndicator.EXPANDED else ProgressHeaderIndicator.COLLAPSED,
                onClick = onToggleExpand,
            )
            if (data.hasPausableSteps) {
                MuseTactileButton(
                    icon = if (data.allPausableStepsPaused) MuseIcons.play else MuseIcons.pause,
                    onClick = onTogglePause,
                    contentDescription = stringResource(
                        if (data.allPausableStepsPaused) R.string.task_card_resume else R.string.task_card_pause,
                    ),
                    iconSize = MuseIconSizes.iconSmallTiny,
                    modifier = Modifier.padding(horizontal = MuseSpacing.xs),
                )
            }
            AnimatedVisibility(
                visible = data.isExpanded,
                enter = MuseMotion.expandFadeEnter(),
                exit = androidx.compose.animation.ExitTransition.None,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = MuseSpacing.md).padding(bottom = MuseSpacing.mdTight),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
                ) {
                    MuseDivider(startIndent = museDividerStartIndent(hasLeading = false))
                    if (data.phase == TaskCardPhase.EXECUTING && onCancel != null) {
                        MuseTactileButton(
                            icon = MuseIcons.x,
                            onClick = onCancel,
                            contentDescription = stringResource(R.string.chat_stop_generation_cd),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                    val titleCounts = remember(data.steps) { data.steps.groupingBy { it.title }.eachCount() }
                    data.steps.forEachIndexed { index, step ->
                        key(step.id) {
                            val retryTitle = step.displayTitle()
                            TaskStepRow(
                                step = step,
                                retryTitle = if (retryTitle.isBlank() || titleCounts.getValue(step.title) > 1) {
                                    "${index + 1}. $retryTitle".trimEnd()
                                } else {
                                    retryTitle
                                },
                                onRetry = onRetryStep,
                                onTogglePause = onToggleStepPause,
                                cardId = data.id,
                                onCardAction = onCardAction,
                            )
                        }
                    }
                    if (!delegationChain.isNullOrEmpty()) {
                        DelegationChainCard(roots = delegationChain)
                    }
                    val duration = data.totalDurationMs
                    if (data.phase == TaskCardPhase.DONE && duration > 0) {
                        MuseDivider(startIndent = museDividerStartIndent(hasLeading = false))
                        Text(
                            text = stringResource(R.string.ux91_planui_operation_span, formatToolDuration(duration)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (data.hasFailedSteps && data.phase == TaskCardPhase.DONE) {
                        MuseTactileButton(
                            icon = MuseIcons.refresh,
                            onClick = { onRetryStep("ALL_FAILED") },
                            contentDescription = stringResource(R.string.access_retry_all),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}
