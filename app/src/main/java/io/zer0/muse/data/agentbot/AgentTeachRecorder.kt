package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.ToolDataPrivacy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * 示范学习（Teach Mode）录制器。
 *
 * 用户开启示范模式后，记录其在手机或对话中演示的关键步骤（点击应用、输入动作或口述步骤），
 * 结束时整理成结构化草稿，供用户核对后保存为技能与惯例。
 */
class AgentTeachRecorder(private val now: () -> Long = System::currentTimeMillis) {

    data class RecordedStep(
        val index: Int,
        val action: String,
        val targetApp: String = "",
        val targetPackage: String = "",
        val targetText: String = "",
        val contentDesc: String = "",
        val resourceIdHint: String = "",
        val actionKind: String = "",
        val timestamp: Long = System.currentTimeMillis(),
        val appVersion: TeachAppVersion? = null,
        val selectorMatchCount: Int? = null,
        val activityName: String = "",
        val viewId: String = "",
    )

    data class State(
        val recording: Boolean = false,
        val titleDraft: String = "",
        val botId: String = "",
        val startedAt: Long = 0L,
        val steps: List<RecordedStep> = emptyList(),
        val paused: Boolean = false,
        val limitReached: Boolean = false,
        val manualOnly: Boolean = true,
    ) {
        val canRecord: Boolean get() = recording && !paused && !limitReached
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun start(botId: String, titleDraft: String = ""): Boolean {
        val startedAt = now()
        return !_state.getAndUpdate { current ->
            if (current.recording) current else State(
                recording = true,
                titleDraft = titleDraft.trim(),
                botId = botId,
                startedAt = startedAt,
                manualOnly = current.manualOnly,
            )
        }.recording
    }

    fun resume(snapshot: State): Boolean {
        if (!snapshot.recording) return false
        return !_state.getAndUpdate { current ->
            if (current.recording) current else snapshot.copy(manualOnly = current.manualOnly)
        }.recording
    }

    fun setEventSource(connected: Boolean) {
        _state.update { it.copy(manualOnly = !connected) }
    }

    fun remainingMillis(state: State): Long = (TeachEventSanitizer.MAX_DURATION_MS - (now() - state.startedAt))
        .coerceIn(0L, TeachEventSanitizer.MAX_DURATION_MS)

    private fun State.checkLimit(): State = if (recording && !limitReached &&
        (steps.size >= TeachEventSanitizer.MAX_STEPS || remainingMillis(this) == 0L)
    ) {
        copy(limitReached = true)
    } else {
        this
    }

    fun refreshLimit() = _state.update { it.checkLimit() }

    fun togglePause() = _state.update {
        val current = it.checkLimit()
        if (current.recording && !current.limitReached) current.copy(paused = !current.paused) else current
    }

    fun recordStep(action: String, targetApp: String = ""): Boolean = recordStructuredStep(action = action, targetApp = targetApp)

    /** 记录带结构化无障碍线索的一步操作；字段全可选，保留无障碍节点包名、文案与控件标识。 */
    @Suppress("LongParameterList")
    fun recordStructuredStep(
        action: String,
        targetApp: String = "",
        targetPackage: String = "",
        targetText: String = "",
        contentDesc: String = "",
        resourceIdHint: String = "",
        actionKind: String = "",
        appVersion: TeachAppVersion? = null,
        selectorMatchCount: Int? = null,
        activityName: String = "",
        viewId: String = "",
    ): Boolean {
        val cleaned = ToolDataPrivacy.redactText(action.trim())
        if (cleaned.isBlank()) return false
        while (true) {
            val current = _state.value
            if (!current.checkLimit().canRecord) {
                refreshLimit()
                return false
            }
            val next = RecordedStep(
                index = current.steps.size + 1,
                action = cleaned.take(180),
                targetApp = targetApp.trim().take(60),
                targetPackage = targetPackage.trim().take(120),
                targetText = ToolDataPrivacy.redactText(targetText.trim()).take(80),
                contentDesc = ToolDataPrivacy.redactText(contentDesc.trim()).take(80),
                resourceIdHint = resourceIdHint.trim().take(120),
                actionKind = actionKind.trim().take(40),
                appVersion = appVersion,
                selectorMatchCount = selectorMatchCount,
                activityName = activityName.take(240),
                viewId = viewId.take(240),
            )
            if (_state.compareAndSet(current, current.copy(steps = current.steps + next).checkLimit())) return true
        }
    }

    fun updateTitle(title: String) {
        _state.update { if (it.recording) it.copy(titleDraft = title.take(60)) else it }
    }

    fun cancel() {
        _state.update { State(manualOnly = it.manualOnly) }
    }

    /** 清空活动状态并取走同一次录制的快照，避免漏掉结束前刚写入的步骤。 */
    internal fun stop(): State? = _state.getAndUpdate {
        if (it.recording) State(manualOnly = it.manualOnly) else it
    }.takeIf { it.recording }

    /** 结束录制并产出可供惯例引擎直接保存的摘要与目标模板。 */
    fun finish(): FinishedDraft? = stop()?.let(::draftFrom)

    internal fun draftFrom(current: State): FinishedDraft? {
        if (current.steps.isEmpty()) return null
        val title = current.titleDraft.ifBlank {
            current.steps.firstOrNull()?.action?.take(24).orEmpty().ifBlank { "自动流程" }
        }
        val summary = current.steps.joinToString(" → ") { step ->
            if (step.targetApp.isNotBlank()) "[${step.targetApp}] ${step.action}" else step.action
        }
        val goalPrompt = buildString {
            appendLine("请按我之前录制的以下流程完成「$title」：")
            current.steps.forEach { step ->
                val prefix = if (step.targetApp.isNotBlank()) "（${step.targetApp}）" else ""
                val meta = formatStructuredMeta(step)
                appendLine("${step.index}. $prefix${step.action}$meta")
            }
            append("如遇登录、验证码或高风险确认步骤，暂停并通知我接管或拍板。")
        }
        return FinishedDraft(
            botId = current.botId,
            title = title,
            goalPrompt = goalPrompt,
            stepsSummary = summary,
            steps = current.steps,
        )
    }

    private fun formatStructuredMeta(step: RecordedStep): String {
        val parts = buildList {
            if (step.targetPackage.isNotBlank()) add("pkg=${sanitizeMetaValue(step.targetPackage)}")
            if (step.actionKind.isNotBlank()) add("kind=${sanitizeMetaValue(step.actionKind)}")
            if (step.targetText.isNotBlank()) add("text=${sanitizeMetaValue(step.targetText)}")
            if (step.contentDesc.isNotBlank()) add("desc=${sanitizeMetaValue(step.contentDesc)}")
            if (step.resourceIdHint.isNotBlank()) add("id=${sanitizeMetaValue(step.resourceIdHint)}")
        }
        return if (parts.isEmpty()) "" else " [meta: ${parts.joinToString("; ")}]"
    }

    private fun sanitizeMetaValue(raw: String): String = raw.replace("[", "(").replace("]", ")").replace(";", ",").trim()

    data class FinishedDraft(
        val botId: String,
        val title: String,
        val goalPrompt: String,
        val stepsSummary: String,
        val steps: List<RecordedStep> = emptyList(),
    )
}
