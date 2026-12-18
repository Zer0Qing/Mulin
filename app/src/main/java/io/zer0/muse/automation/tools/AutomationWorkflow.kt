package io.zer0.muse.automation.tools

import io.zer0.common.AppJson
import io.zer0.muse.automation.appcontrol.AppControlCore
import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.automation.core.DeviceAutomationDispatch
import io.zer0.muse.automation.core.DeviceCommandPolicy
import io.zer0.muse.automation.core.DeviceDispatchDenied
import io.zer0.muse.automation.core.ScreenInfo
import io.zer0.muse.automation.core.beforeDeviceAutomationAction
import io.zer0.muse.automation.core.checkDeviceAutomationDispatch
import io.zer0.muse.automation.vdisplay.VirtualDisplayClient
import io.zer0.muse.automation.vdisplay.VirtualDisplayInputCommand
import io.zer0.muse.automation.vdisplay.VirtualDisplayLeaseRegistry
import io.zer0.muse.automation.vdisplay.VirtualDisplaySemanticActions
import io.zer0.muse.automation.vdisplay.VirtualDisplayServerManager
import io.zer0.muse.tools.NodeScriptTool
import io.zer0.muse.tools.ToolOutcome
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

private val DISPLAY_REQUIRED_VIRTUAL_ACTIONS = setOf(
    "virtual_launch",
    "virtual_tap",
    "virtual_tap_text",
    "virtual_swipe",
    "virtual_text",
    "virtual_key",
    "virtual_wait",
    "virtual_read",
)
private val CACHED_DISPLAY_ID_REGEX = Regex("""displayId=(\d+)""")

/**
 * 受控设备工作流 —— 把安全的手机动作原语组合成一次可审计调用。
 *
 * 这是 Agent 编排层的第一块：动作集合是显式白名单，不接受任意 shell；每一步失败就停止，
 * 结果同时保留给模型的摘要和给编排/UI 使用的结构化 details。
 */
// 这是个「工作流引擎」：run/断点恢复 + 每类动作一个 executeXxx + 虚拟屏一族。
// 27 个函数确实偏多，但按职责拆成协作类需要把 journal / displayLeases / manager 一起搬，
// 会让「一步执行到底走哪条路」更难跟（且结构测试锚点也要跟着改）。
// 这里选择显式保留并写清理由 —— 与 UiAgentRunner 的处理一致：例外要看得见，不藏在基线里。
@Suppress("TooManyFunctions")
class AutomationWorkflow(
    private val manager: AutomationManager,
    private val journal: WorkflowJournal? = null,
    private val virtualDisplayClient: VirtualDisplayClient? = null,
    private val virtualDisplayManager: VirtualDisplayServerManager? = null,
    private val nodeScriptExecutor: (suspend (String, Long) -> SkillEngineResult)? = null,
    private val displayLeases: VirtualDisplayLeaseRegistry = VirtualDisplayLeaseRegistry(),
) {
    suspend fun run(
        steps: List<AutomationWorkflowStep>,
        runId: String,
        retryUnknown: Boolean = false,
        /** 每步进度（写进任务卡 progressText）。默认空实现，供后台宿主无 UI 时复用。 */
        onProgress: (String) -> Unit = {},
    ): ToolOutcome {
        AutomationWorkflowBindings.validate(steps)?.let { return ToolOutcome.error(it) }
        val durableJournal = journal ?: return ToolOutcome.error("工作流断点日志不可用，拒绝执行不可恢复的设备动作")
        return durableJournal.withRunLock(runId) {
            if (durableJournal.deviceRunFile(runId).exists()) {
                return@withRunLock ToolOutcome.error("请从原会话恢复此工作流。")
            }
            runLocked(steps, runId, retryUnknown, durableJournal, onProgress)
        }
    }

    internal suspend fun runManaged(
        steps: List<AutomationWorkflowStep>?,
        runId: String,
        owner: String,
        resume: Boolean,
        recovery: DeviceWorkflowRecovery,
        beforeSteps: (suspend (String) -> Unit)? = null,
        mayExecute: (suspend () -> Boolean)? = null,
        onProgress: (String) -> Unit,
    ): ToolOutcome {
        val durableJournal = journal ?: return ToolOutcome.error("工作流断点日志不可用")
        return recovery.run(runId, owner, resume, steps, beforeSteps) { planned ->
            runLocked(planned, runId, false, durableJournal, onProgress, recoveryOwner = owner, mayExecute = mayExecute)
        }
    }

    private suspend fun runLocked(
        steps: List<AutomationWorkflowStep>,
        runId: String,
        retryUnknown: Boolean,
        durableJournal: WorkflowJournal,
        onProgress: (String) -> Unit,
        recoveryOwner: String? = null,
        mayExecute: (suspend () -> Boolean)? = null,
    ): ToolOutcome {
        val requireRecoveryDecision = recoveryOwner != null
        val hasStructuredResults = steps.any { it.outputSchema != null }
        val results = mutableListOf<AutomationWorkflowStepResult>()
        // 断点准备（读日志、判定「上一步结果未知」、算虚拟屏刷新点）整块抽走：
        // 它原来占 runLocked 前半段、且贡献了大部分分支。
        val state = when (val plan = prepareResume(steps, runId, retryUnknown, durableJournal, recoveryOwner)) {
            is ResumePlan.Blocked -> return plan.outcome
            is ResumePlan.Ready -> plan.state
        }
        for ((index, step) in steps.withIndex()) {
            if (currentCoroutineContext()[DeviceAutomationDispatch] == null && mayExecute?.invoke() == false) {
                return ToolOutcome.error("执行授权已撤回。")
            }
            // 20 步的流程中途没有反馈时，用户看到的就是一个转圈。
            onProgress("第 ${index + 1}/${steps.size} 步：${step.action}")
            val result = if (index < state.resumeFrom) restoreFromCache(state, runId, index, step) else null
            val resolved = result ?: if (index < state.resumeFrom) {
                // A fresh observation must never replace an already-completed checkpoint.
                if (AutomationWorkflowBindings.readIsNeeded(steps, index, state.resumeFrom)) {
                    val read = executeStep(index, step, runId)
                    if (read.success) read else result(index, step.action.trim().lowercase(), true, "未读到可用的当前画面，已保留原断点")
                } else {
                    result(index, step.action.trim().lowercase(), true, "已从工作流断点恢复")
                }
            } else {
                val input = AutomationWorkflowBindings.resolve(step, results)
                val key = state.expectedKeys.getValue(index)
                when {
                    input == null -> recordBlockedStep(durableJournal, runId, index, key, step, "前序步骤没有可用文本，本步未执行")
                    missingDisplayAfterManualSetup(input, runId, results) ->
                        recordBlockedStep(durableJournal, runId, index, key, step, "前序步骤没有创建本运行的虚拟屏，本步未执行")
                    else -> {
                        val usesProtectedInput = listOfNotNull(step.textFrom, step.verifyTextFrom).any { source ->
                            results.getOrNull(source - 1)?.structuredOutput != null
                        }
                        runStepDurably(durableJournal, runId, index, key, input, usesProtectedInput)
                    }
                }
            }
            results += resolved
            if (!resolved.success) break
        }
        val completed = results.count { it.success }
        val success = results.size == steps.size && completed == steps.size
        val summary = buildString {
            val recovered = results.any { it.resolution != null }
            append(
                when {
                    success && recovered -> "工作流完成（含人工补录或跳过）"
                    success -> "工作流完成"
                    else -> "工作流在第 ${completed + 1} 步停止"
                },
            )
            append("($completed/${steps.size})")
            append("，run_id=$runId")
            if (!success && requireRecoveryDecision) append("。若有待核对步骤，请先在自动化设置处理，再用此编号续跑。")
        }
        val visibleSteps = results.map { item ->
            item.copy(
                outputText = null,
                structuredOutput = null,
                message = if (hasStructuredResults) safeWorkflowStepMessage(item) else item.message,
            )
        }
        val content = buildString {
            append(summary)
            for ((index, item) in visibleSteps.withIndex()) {
                appendLine()
                val message = if (success && index >= state.resumeFrom) results[index].message else item.message
                append("[${item.index}] ${item.action}: $message")
            }
        }
        val details = mapOf(
            "runId" to runId,
            "resumeFrom" to state.resumeFrom,
            "completed" to completed,
            "total" to steps.size,
            "steps" to visibleSteps,
        )
        val outcome = if (success) {
            val delivery = results.drop(state.resumeFrom).mapNotNull { item ->
                item.structuredOutput?.let { "第 ${item.index + 1} 步结果\n$it" }
            }
            ToolOutcome.ok((listOf(content) + delivery).joinToString("\n"), details)
        } else {
            ToolOutcome.error(content, details).copy(resultUnconfirmed = results.any { it.outcomeUnknown })
        }
        return if (hasStructuredResults) outcome.copy(progressSummary = summary) else outcome
    }

    private fun safeWorkflowStepMessage(item: AutomationWorkflowStepResult): String = when {
        item.outputFailure != null -> "结果校验失败：${item.outputFailure.message}"
        item.structuredOutput != null -> "结构化结果已核验"
        item.action !in LIVE_SCREEN_READ_ACTIONS && item.action != "node_script" -> item.message
        item.success -> "步骤已完成"
        else -> "步骤未完成"
    }

    /** 断点状态（准备阶段的产物）。 */
    private class ResumeState(
        val expectedKeys: Map<Int, String>,
        val cached: Map<Int, AutomationWorkflowStepResult>,
        val resumeFrom: Int,
        val cachedEnsureToRefresh: Int?,
    )

    /** 断点准备结果：要么可以继续，要么直接给调用方一个错误结论。 */
    private sealed interface ResumePlan {
        class Ready(val state: ResumeState) : ResumePlan
        class Blocked(val outcome: ToolOutcome) : ResumePlan
    }

    /**
     * 读断点日志、判定「上一步结果未知」、算出虚拟屏需要在哪一步刷新。
     *
     * 这些判定原来散在 [runLocked] 的前半段，把它拆出来后主流程只剩「逐步执行」。
     */
    @Suppress("ReturnCount")
    private suspend fun prepareResume(
        steps: List<AutomationWorkflowStep>,
        runId: String,
        retryUnknown: Boolean,
        durableJournal: WorkflowJournal,
        recoveryOwner: String?,
    ): ResumePlan {
        val requireRecoveryDecision = recoveryOwner != null
        val expectedKeys = workflowStepKeys(steps, durableJournal)
        val recorded = try {
            durableJournal.loadForDeviceResume(runId, recoveryOwner).mapValues { (_, entry) ->
                steps.getOrNull(entry.nodeSeq)?.let { verifyWorkflowCompletion(it, entry) } ?: entry
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return ResumePlan.Blocked(
                ToolOutcome.error("无法读取工作流断点:${error.message ?: "run_id 无效或日志不可读"}"),
            )
        }
        if (recorded.keys.sorted().withIndex().any { (index, sequence) -> index != sequence }) {
            return ResumePlan.Blocked(
                ToolOutcome.error("工作流断点有缺失，请先核对实际操作结果。"),
            )
        }
        if (recorded.any { (sequence, entry) -> expectedKeys[sequence] != entry.key }) {
            return ResumePlan.Blocked(
                ToolOutcome.error("运行 $runId 的已记录步骤发生变更，请恢复原步骤或以新的运行编号执行。"),
            )
        }
        if (recorded.values.any { it.status !in WORKFLOW_KNOWN_STATUSES }) {
            return ResumePlan.Blocked(ToolOutcome.error("运行 $runId 的断点状态无法识别，已暂停。"))
        }
        val resume = durableJournal.resumeFromEntries(recorded, expectedKeys)
        val unavailable = recorded[resume.resumeFromSeq]?.takeIf { it.status == STATUS_RESULT_UNAVAILABLE }
        if (unavailable != null) {
            return ResumePlan.Blocked(ToolOutcome.error(
                "第 ${unavailable.nodeSeq + 1} 步的完成结果无法核验，结果可能未知。请核对实际结果并补录后续跑。",
                mapOf("runId" to runId, "resumeFrom" to unavailable.nodeSeq),
            ))
        }
        if (recorded.keys.any { it > resume.resumeFromSeq }) {
            return ResumePlan.Blocked(ToolOutcome.error("运行 $runId 的断点顺序不一致，请先核对实际操作。"))
        }
        val cachedResults = mutableMapOf<Int, AutomationWorkflowStepResult>()
        for ((index, entry) in resume.cached) {
            val action = steps[index].action.trim().lowercase()
            if (isTransientScreenWorkflowResult(action, entry.result)) continue
            val result = decodeWorkflowResult(index, steps[index], entry.result)
            if (result == null) {
                return ResumePlan.Blocked(
                    ToolOutcome.error(
                        "第 ${index + 1} 步已经记录为完成，但结果无法读取。请先核对实际操作，工作流已暂停。",
                        mapOf("runId" to runId, "resumeFrom" to index),
                    ),
                )
            }
            cachedResults[index] = result
        }
        val resumeFrom = resume.resumeFromSeq
        val previousAtResume = recorded[resumeFrom]
        if (previousAtResume?.status == STATUS_RESULT_REJECTED) {
            val message = runCatching {
                AppJson.decodeFromString(AutomationWorkflowStepResult.serializer(), previousAtResume.result)
            }.getOrNull()?.outputFailure?.message
            return ResumePlan.Blocked(ToolOutcome.error(
                "第 ${resumeFrom + 1} 步动作已返回，结果校验失败，已停止后续步骤。" +
                    (message?.let { " $it" } ?: "") + " 请补录符合约束的 JSON 后续跑。",
                mapOf("runId" to runId, "resumeFrom" to resumeFrom),
            ))
        }
        val uncertain = previousAtResume?.status in setOf(STATUS_RUNNING, STATUS_FAILED)
        val needsDecision = if (requireRecoveryDecision) previousAtResume?.status in WORKFLOW_PAUSE_STATUSES else uncertain && !retryUnknown
        if (needsDecision) {
            val action = steps.getOrNull(resumeFrom)?.action ?: "unknown"
            val guidance = when {
                !requireRecoveryDecision -> "请确认后用同一 run_id 并显式设置 retry_unknown=true 重试。"
                steps.getOrNull(resumeFrom)?.outputSchema != null ->
                    "请在自动化设置补录符合约束的 JSON 或确认重试，再使用 run_id=$runId 续跑。"
                else -> "请在自动化设置的待核对步骤中选择补录、跳过或确认重试，再使用 run_id=$runId 续跑。"
            }
            val stateMessage = if (uncertain) "动作结果可能未知" else "上次执行未成功"
            return ResumePlan.Blocked(
                ToolOutcome.error(
                    "工作流在第 ${resumeFrom + 1} 步($action)中断，$stateMessage。$guidance",
                    mapOf(
                        "runId" to runId,
                        "resumeFrom" to resumeFrom,
                        "outcomeUnknown" to uncertain,
                        "uncertainAction" to action,
                    ),
                ),
            )
        }
        return ResumePlan.Ready(
            ResumeState(
                expectedKeys = expectedKeys,
                cached = cachedResults,
                resumeFrom = resumeFrom,
                cachedEnsureToRefresh = ensureToRefresh(steps, resumeFrom),
            ),
        )
    }

    /**
     * 需要刷新虚拟屏的那一步：当「下一步要用虚拟屏」而「下一步之前没有 virtual_ensure」时，
     * 必须把断点前最后一次 ensure 也算作过期 —— 否则复用的 displayId 可能已经被回收。
     */
    private fun ensureToRefresh(steps: List<AutomationWorkflowStep>, resumeFrom: Int): Int? {
        val nextDisplayActionIndex = steps.indices.firstOrNull { index ->
            index >= resumeFrom && steps[index].action.trim().lowercase() in DISPLAY_REQUIRED_VIRTUAL_ACTIONS
        }
        val nextEnsureIndex = steps.indices.firstOrNull { index ->
            index >= resumeFrom && steps[index].action.trim().equals("virtual_ensure", ignoreCase = true)
        }
        if (nextDisplayActionIndex == null || (nextEnsureIndex != null && nextDisplayActionIndex >= nextEnsureIndex)) {
            return null
        }
        return steps.indices.lastOrNull { index ->
            index < resumeFrom && steps[index].action.trim().equals("virtual_ensure", ignoreCase = true)
        }
    }

    /**
     * 命中缓存就直接还原（不重放设备动作）。返回 null 表示这一步没命中缓存，需要真正执行。
     */
    private suspend fun restoreFromCache(
        state: ResumeState,
        runId: String,
        index: Int,
        step: AutomationWorkflowStep,
    ): AutomationWorkflowStepResult? {
        val cachedStep = state.cached[index] ?: return null
        if (cachedStep.resolution != null) return cachedStep
        val restored = restoreCachedDisplayLease(
            runId = runId,
            index = index,
            step = step,
            cached = cachedStep,
            refreshDisplay = index == state.cachedEnsureToRefresh,
        )
        return when {
            !restored.success -> restored
            step.action.trim().equals("node_script", ignoreCase = true) ->
                restored.copy(message = "Node 脚本结果（安全断点恢复）: ${restored.message}")
            step.action.trim().equals("virtual_ensure", ignoreCase = true) && restored.displayId != null ->
                restored.copy(message = "虚拟屏已就绪 displayId=${restored.displayId}")
            else -> restored.copy(message = "已从工作流断点恢复")
        }
    }

    private fun missingDisplayAfterManualSetup(
        input: AutomationWorkflowStep,
        runId: String,
        prior: List<AutomationWorkflowStepResult>,
    ): Boolean {
        val action = input.action.trim().lowercase()
        if (action !in DISPLAY_REQUIRED_VIRTUAL_ACTIONS || displayLeases.displayFor(runId) != null) return false
        return prior.lastOrNull { it.action == "virtual_ensure" || it.action == "virtual_launch" }?.resolution != null
    }

    private suspend fun recordBlockedStep(
        journal: WorkflowJournal,
        runId: String,
        index: Int,
        key: String,
        step: AutomationWorkflowStep,
        reason: String,
    ): AutomationWorkflowStepResult {
        val failed = failure(index, step.action, reason)
        return try {
            journal.recordRequired(runId, index, key, "", STATUS_FAILED_KNOWN, WorkflowJournal.NODE_KIND_TOOL_ONLY)
            failed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            io.zer0.common.Logger.w("AutomationWorkflow", "Unable to save a blocked step checkpoint: ${error.javaClass.simpleName}")
            failed.copy(message = "$reason，且无法保存断点")
        }
    }

    /** Persist intent before side effects and completion after; if completion persistence fails, next run blocks. */
    private suspend fun runStepDurably(
        journal: WorkflowJournal,
        runId: String,
        index: Int,
        key: String,
        step: AutomationWorkflowStep,
        usesProtectedInput: Boolean,
    ): AutomationWorkflowStepResult {
        try {
            journal.recordRequired(runId, index, key, "", STATUS_RUNNING, WorkflowJournal.NODE_KIND_TOOL_ONLY)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return failure(index, step.action, "无法持久化动作开始状态，未执行:${error.message ?: "日志写入失败"}")
        }
        val executed = executeStep(index, step, runId, usesProtectedInput)
        val result = if (!executed.success && usesProtectedInput && !executed.notDispatched) {
            executed.copy(message = "使用结构化结果的后续步骤未完成")
        } else {
            executed
        }
        return try {
            journal.recordRequired(
                runId,
                index,
                key,
                resultForJournal(step, result),
                when {
                    result.success -> "done"
                    result.outputFailure != null -> STATUS_RESULT_REJECTED
                    result.notDispatched -> STATUS_NOT_DISPATCHED
                    result.outcomeUnknown -> STATUS_FAILED
                    else -> STATUS_FAILED_KNOWN
                },
                when {
                    result.structuredOutput != null -> WorkflowJournal.NODE_KIND_PROTECTED_DEVICE_RESULT
                    step.action.trim().equals("node_script", ignoreCase = true) && result.outputFailure == null ->
                        WorkflowJournal.NODE_KIND_SENSITIVE_TOOL
                    else -> WorkflowJournal.NODE_KIND_TOOL_ONLY
                },
            )
            result
        } catch (cancelled: CancellationException) {
            // The action may already have taken effect. Keep the durable `running` marker so resume blocks
            // instead of silently replaying an unknown side effect.
            throw cancelled
        } catch (error: Exception) {
            val detail = if (step.outputSchema == null && !usesProtectedInput) "：${error.message ?: "日志写入失败"}" else ""
            failure(index, step.action, "动作已尝试但无法持久化结果，恢复时会按未知副作用处理$detail", outcomeUnknown = true)
        }
    }

    private fun resultForJournal(step: AutomationWorkflowStep, result: AutomationWorkflowStepResult): String {
        // Screen snapshots may contain private messages or account data; keep them in the live tool response only.
        if (step.action.trim().lowercase() in LIVE_SCREEN_READ_ACTIONS) return ""
        return AppJson.encodeToString(AutomationWorkflowStepResult.serializer(), result)
    }

    private suspend fun executeStep(
        index: Int,
        step: AutomationWorkflowStep,
        runId: String,
        usesProtectedInput: Boolean = false,
    ): AutomationWorkflowStepResult {
        val action = step.action.trim().lowercase()
        val actionCountBefore = currentCoroutineContext()[DeviceAutomationDispatch]?.actionsStarted ?: 0
        return runCatching {
            checkDeviceAutomationDispatch()
            when (action) {
                "launch" -> executeLaunch(index, action, step)
                "tap_text" -> executeTapText(index, action, step)
                "input_text" -> executeInputText(index, action, step)
                "swipe" -> executeSwipe(index, action, step)
                "back" -> result(index, action, manager.back(), "返回")
                "home" -> result(index, action, manager.home(), "回到桌面")
                "wait" -> executeWait(index, action, step)
                "read" -> readResult(index, action, step, manager.readScreen(), 20)
                "node_script" -> executeNodeScript(index, action, step)
                "virtual_ensure", "virtual_launch", "virtual_tap", "virtual_tap_text", "virtual_swipe", "virtual_text",
                "virtual_key", "virtual_wait", "virtual_read", "virtual_close",
                -> executeVirtualStep(index, action, step, runId)
                else -> failure(index, action, "不支持的动作")
            }
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }.getOrElse { error ->
            if (error is DeviceDispatchDenied) {
                val notDispatched = error.actionsStarted == actionCountBefore
                failure(
                    index,
                    action,
                    if (notDispatched) "${error.reason.message} 本步未派发。" else "${error.reason.message} 已停止后续动作。",
                    outcomeUnknown = !notDispatched,
                ).copy(notDispatched = notDispatched)
            } else {
                val message = if (step.outputSchema == null && !usesProtectedInput) {
                    "执行异常:${error.message ?: "unknown"}"
                } else {
                    "执行异常，动作结果待核对"
                }
                failure(index, action, message, outcomeUnknown = true)
            }
        }
    }

    private suspend fun executeNodeScript(index: Int, action: String, step: AutomationWorkflowStep): AutomationWorkflowStepResult {
        val code = step.code?.takeIf { it.isNotBlank() }
            ?: return failure(index, action, "缺少 code")
        if (code.length > NodeScriptTool.MAX_SCRIPT_CHARS) {
            return failure(index, action, "脚本超过最大长度(${NodeScriptTool.MAX_SCRIPT_CHARS} 字符)")
        }
        val executor = nodeScriptExecutor ?: return failure(index, action, "Node 脚本运行时未初始化")
        val timeoutMs = (step.timeoutMs ?: DEFAULT_NODE_SCRIPT_TIMEOUT_MS).coerceIn(1_000L, MAX_NODE_SCRIPT_TIMEOUT_MS)
        val schema = step.outputSchema?.let { AutomationOutputSchema.compile(it).getOrThrow() }
        beforeDeviceAutomationAction()
        return when (val outcome = executor(code, timeoutMs)) {
            is SkillEngineResult.Success -> {
                if (schema == null) {
                    result(index, action, true, NodeScriptTool.formatResultJson(outcome))
                        .copy(outputText = AutomationWorkflowBindings.fromJson(outcome.valueJson))
                } else {
                    when (val checked = schema.check(outcome.valueJson)) {
                        is AutomationOutputCheck.Valid -> result(index, action, true, "结构化结果已核验")
                            .withStructuredOutput(checked.value)
                        is AutomationOutputCheck.Invalid -> failure(index, action, "动作已返回，结果校验失败：${checked.reason.message}")
                            .copy(outputFailure = checked.reason)
                    }
                }
            }
            is SkillEngineResult.Error -> failure(
                index,
                action,
                "Node 脚本执行失败，副作用可能已发生；不会自动重放。" +
                    if (schema == null) NodeScriptTool.formatResultJson(outcome) else "",
                outcomeUnknown = true,
            )
        }
    }

    private suspend fun executeLaunch(index: Int, action: String, step: AutomationWorkflowStep): AutomationWorkflowStepResult {
        val pkg = step.packageName?.trim().orEmpty()
        return if (!AppControlCore.isValidPackageName(pkg)) {
            failure(index, action, "包名无效")
        } else {
            result(index, action, manager.launchApp(pkg), "启动 $pkg")
        }
    }

    private suspend fun executeTapText(index: Int, action: String, step: AutomationWorkflowStep): AutomationWorkflowStepResult {
        val text = step.text?.takeIf { it.isNotBlank() } ?: return failure(index, action, "缺少 text")
        val outcome = manager.tapByTextWithRetryDetailed(
            text = text,
            exact = step.exact,
            maxSwipes = step.maxSwipes,
            verifyText = step.verifyText?.takeIf { it.isNotBlank() },
        )
        return result(index, action, outcome.success, "匹配=${outcome.matched},验证=${outcome.verified},尝试=${outcome.attempts}")
    }

    private suspend fun executeInputText(index: Int, action: String, step: AutomationWorkflowStep): AutomationWorkflowStepResult {
        val text = step.text ?: return failure(index, action, "缺少 text")
        return result(index, action, manager.inputText(text), "已输入文本（${text.length} 个字符）")
    }

    private suspend fun executeSwipe(index: Int, action: String, step: AutomationWorkflowStep): AutomationWorkflowStepResult {
        val points = listOf(step.x1, step.y1, step.x2, step.y2)
        return if (points.any { it == null }) {
            failure(index, action, "缺少 x1/y1/x2/y2")
        } else {
            result(
                index,
                action,
                manager.swipe(step.x1!!, step.y1!!, step.x2!!, step.y2!!, step.durationMs.coerceIn(50L, 5_000L)),
                "滑动",
            )
        }
    }

    private suspend fun executeWait(index: Int, action: String, step: AutomationWorkflowStep): AutomationWorkflowStepResult {
        val ms = step.durationMs.coerceIn(50L, 10_000L)
        delay(ms)
        return result(index, action, true, "等待 ${ms}ms")
    }

    private fun readResult(
        index: Int,
        action: String,
        step: AutomationWorkflowStep,
        screen: ScreenInfo,
        maxNodes: Int,
    ): AutomationWorkflowStepResult {
        if (screen.requiresUserAction()) return failure(index, action, "当前界面需要本人处理")
        val viewId = step.outputViewId ?: return result(index, action, true, screen.toSummary(maxNodes))
        val id = viewId.trim().removePrefix("@").removePrefix("id/")
        val expectedPackage = step.packageName?.takeIf { it.isNotBlank() }
        if (screen.incompleteReason != null || (expectedPackage != null && screen.packageName != expectedPackage)) {
            return failure(index, action, "无法确认控件所在的当前界面")
        }
        val node = screen.nodes.singleOrNull {
            val resourceId = it.viewIdResourceName
            resourceId != null && (resourceId == id || resourceId.substringAfterLast('/') == id)
        }?.takeIf { it.isEnabled && !it.isEditable && !it.isProtectedInput }
        val output = (node?.text?.takeIf { it.isNotBlank() } ?: node?.contentDescription)?.let(AutomationWorkflowBindings::validText)
            ?: return failure(index, action, "未找到可供后续步骤使用的控件文本")
        return result(index, action, true, "已读取指定控件的文本").copy(outputText = output)
    }

    /** 创建虚拟屏并把 displayId 登记为本 run 的 lease，回一条就绪结果。 */
    private suspend fun ensureAndLease(
        index: Int,
        action: String,
        step: AutomationWorkflowStep,
        runId: String,
        client: VirtualDisplayClient,
    ): AutomationWorkflowStepResult {
        val display = ensureVirtualDisplay(step, client)
            .getOrElse { return failure(index, action, "创建虚拟屏失败:${it.message}") }
        displayLeases.acquire(runId, display.displayId)
        return result(
            index,
            action,
            true,
            "虚拟屏已就绪 displayId=${display.displayId} (${display.width}x${display.height})",
            displayId = display.displayId,
        )
    }

    /** 虚拟屏 id 解析结果：要么可用，要么已经产出终止结果。 */
    private sealed interface DisplayResolution {
        class Ready(val displayId: Int) : DisplayResolution
        class Done(val result: AutomationWorkflowStepResult) : DisplayResolution
    }

    /**
     * 解析本步要用的虚拟屏 displayId（含 lease 归属校验、`virtual_ensure` 之后的兼容登记、<0 时自动创建）。
     *
     * 从 [executeVirtualStep] 前半段搬出：这段有 4 个提前 return 和 3 层嵌套，
     * 和后面的动作分发叠在一起时读不出主流程。搬出后主流程只剩「解析 id → 分发动作」。
     */
    @Suppress("ReturnCount", "LongMethod")
    private suspend fun resolveDisplay(
        index: Int,
        action: String,
        step: AutomationWorkflowStep,
        runId: String,
        client: VirtualDisplayClient,
        displayManager: VirtualDisplayServerManager,
    ): DisplayResolution {
        val leasedDisplayId = displayLeases.displayFor(runId)
        if (step.displayId != null && leasedDisplayId != null && !displayLeases.isKnownDisplayId(runId, step.displayId)) {
            return DisplayResolution.Done(
                failure(index, action, "displayId=${step.displayId} 不属于当前 run_id 的虚拟屏 lease"),
            )
        }
        if (action == "virtual_close" && leasedDisplayId == null) {
            return DisplayResolution.Done(failure(index, action, "当前 run_id 没有可释放的虚拟屏 lease"))
        }
        val displayId = leasedDisplayId ?: step.displayId ?: displayManager.lastDisplayId
        if (displayId < 0) {
            if (action != "virtual_launch") {
                return DisplayResolution.Done(failure(index, action, "虚拟屏未创建；请先执行 virtual_ensure"))
            }
            val display = ensureVirtualDisplay(step, client).getOrElse {
                return DisplayResolution.Done(failure(index, action, "创建虚拟屏失败:${it.message}"))
            }
            displayLeases.acquire(runId, display.displayId)
            return DisplayResolution.Done(
                launchOnVirtualDisplay(index, action, step, client, display.displayId),
            )
        }
        if (leasedDisplayId == null && action != "virtual_close") {
            // 兼容旧的 workflow：历史步骤依赖 manager.lastDisplayId，
            // 首次使用时把该兼容 display 登记为共享 lease，后续 close 仍受 owner 保护。
            displayLeases.acquire(runId, displayId)
        }
        return DisplayResolution.Ready(displayId)
    }

    /**
     * 关闭虚拟屏：释放 lease，能销毁就销毁；服务重启导致屏幕已消失时按**幂等成功**处理。
     */
    private suspend fun closeVirtualDisplay(
        index: Int,
        action: String,
        runId: String,
        displayId: Int,
        client: VirtualDisplayClient,
        displayManager: VirtualDisplayServerManager,
    ): AutomationWorkflowStepResult {
        beforeDeviceAutomationAction()
        val canDestroy = displayLeases.release(runId, displayId)
        if (!canDestroy) {
            return result(index, action, true, "已释放 run_id 对虚拟屏 $displayId 的 lease，屏幕仍被其他 workflow 使用")
        }
        val destroyed = client.destroy(displayId)
        // A service restart can make the old display disappear before close.
        // VirtualDisplayClient clears the stale compatibility id in that case;
        // treat the already-gone display as an idempotent successful close and
        // never re-acquire a lease for a dead display.
        val staleDisplayGone = !destroyed && displayManager.lastDisplayId != displayId
        if (!destroyed && !staleDisplayGone) displayLeases.acquire(runId, displayId)
        return result(
            index,
            action,
            destroyed || staleDisplayGone,
            if (staleDisplayGone) "虚拟屏 $displayId 已不存在，按幂等关闭处理" else "销毁虚拟屏 $displayId",
        )
    }

    private suspend fun executeVirtualStep(
        index: Int,
        action: String,
        step: AutomationWorkflowStep,
        runId: String,
    ): AutomationWorkflowStepResult {
        val client = virtualDisplayClient
        val displayManager = virtualDisplayManager
        if (client == null || displayManager == null) return failure(index, action, "虚拟屏工作流未初始化")
        if (action == "virtual_ensure") return ensureAndLease(index, action, step, runId, client)

        val displayId = when (val resolved = resolveDisplay(index, action, step, runId, client, displayManager)) {
            is DisplayResolution.Done -> return resolved.result
            is DisplayResolution.Ready -> resolved.displayId
        }

        return when (action) {
            "virtual_launch" -> launchOnVirtualDisplay(index, action, step, client, displayId)
            "virtual_read" -> {
                val screen = manager.readScreenOnDisplay(displayId)
                    ?: return failure(index, action, "虚拟屏语义读屏不可用；需要 Shizuku 或 Root")
                readResult(index, action, step, screen, 30)
            }
            "virtual_tap_text" -> executeVirtualTapText(index, action, step, displayManager, displayId)
            "virtual_close" -> closeVirtualDisplay(index, action, runId, displayId, client, displayManager)
            else -> executeVirtualInput(index, action, step, displayManager, displayId)
        }
    }

    private suspend fun restoreCachedDisplayLease(
        runId: String,
        index: Int,
        step: AutomationWorkflowStep,
        cached: AutomationWorkflowStepResult,
        refreshDisplay: Boolean,
    ): AutomationWorkflowStepResult {
        if (!step.action.trim().equals("virtual_ensure", ignoreCase = true)) return cached
        val displayId = cached.displayId
            ?: CACHED_DISPLAY_ID_REGEX.find(cached.message)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: return cached
        displayLeases.acquire(runId, displayId)
        if (!refreshDisplay) return cached.copy(displayId = displayId)

        val client = virtualDisplayClient ?: return failure(index, step.action, "虚拟屏工作流未初始化")
        val display = ensureVirtualDisplay(step, client)
            .getOrElse { return failure(index, step.action, "恢复虚拟屏失败:${it.message}") }
        displayLeases.acquire(runId, display.displayId)
        return cached.copy(
            message = "虚拟屏服务重启后已刷新 displayId=${display.displayId} (${display.width}x${display.height})",
            displayId = display.displayId,
        )
    }

    private suspend fun ensureVirtualDisplay(
        step: AutomationWorkflowStep,
        client: VirtualDisplayClient,
    ): Result<VirtualDisplayClient.DisplayHandle> {
        val width = step.width ?: 720
        val height = step.height ?: 1280
        val dpi = step.dpi ?: 320
        if (width !in 320..1920 || height !in 320..2560 || dpi !in 120..640) {
            return Result.failure(IllegalArgumentException("虚拟屏尺寸或密度超出安全范围"))
        }
        return client.ensureDisplay(width, height, dpi)
    }

    private suspend fun launchOnVirtualDisplay(
        index: Int,
        action: String,
        step: AutomationWorkflowStep,
        client: VirtualDisplayClient,
        displayId: Int,
    ): AutomationWorkflowStepResult {
        val packageName = step.packageName?.trim().orEmpty()
        if (!AppControlCore.isValidPackageName(packageName)) return failure(index, action, "包名无效")
        return result(index, action, client.openApp(packageName, displayId), "在虚拟屏 $displayId 启动 $packageName")
    }

    /** Semantic interaction stays on the selected virtual display and never falls back to the user's foreground UI. */
    private suspend fun executeVirtualTapText(
        index: Int,
        action: String,
        step: AutomationWorkflowStep,
        displayManager: VirtualDisplayServerManager,
        displayId: Int,
    ): AutomationWorkflowStepResult {
        val text = step.text?.trim()?.takeIf { it.isNotEmpty() }
            ?: return failure(index, action, "缺少 text")
        val outcome = VirtualDisplaySemanticActions.tapText(
            manager = manager,
            displayManager = displayManager,
            displayId = displayId,
            text = text,
            exact = step.exact,
            maxSwipes = step.maxSwipes,
            verifyText = step.verifyText,
        )
        return if (outcome.success) {
            result(index, action, true, "匹配=${outcome.matched},验证=${outcome.verified},尝试=${outcome.attempts}")
        } else {
            failure(
                index,
                action,
                "匹配=${outcome.matched},验证=${outcome.verified},尝试=${outcome.attempts}${outcome.error?.let { ",$it" }.orEmpty()}",
                outcomeUnknown = outcome.outcomeUnknown,
            )
        }
    }

    // 参数校验型函数：每个不合法输入都是一句直接回给模型的话（文本不支持/坐标非法/按键非法/策略拒绝），
    // 拆成 Result 只会让调用点更长。
    @Suppress("ReturnCount")
    private suspend fun executeVirtualInput(
        index: Int,
        action: String,
        step: AutomationWorkflowStep,
        displayManager: VirtualDisplayServerManager,
        displayId: Int,
    ): AutomationWorkflowStepResult {
        val inputAction = action.removePrefix("virtual_")
        val args = buildMap {
            step.x?.let { put("x", it.toString()) }
            step.y?.let { put("y", it.toString()) }
            step.x1?.let { put("x1", it.toString()) }
            step.y1?.let { put("y1", it.toString()) }
            step.x2?.let { put("x2", it.toString()) }
            step.y2?.let { put("y2", it.toString()) }
            put("duration_ms", step.durationMs.toString())
            put("ms", step.durationMs.toString())
            step.text?.let { put("text", it) }
            step.key?.let { put("key", it) }
        }
        step.text?.let { text ->
            VirtualDisplayInputCommand.textRejectionReason(text)?.let {
                return failure(index, action, "虚拟屏输入参数无效:$it")
            }
        }
        val command = VirtualDisplayInputCommand.build(displayId, inputAction, args)
            ?: return failure(index, action, "虚拟屏输入参数无效（检查坐标/按键是否为合法值）")
        if (command.waitMs != null) {
            delay(command.waitMs)
            return result(index, action, true, "虚拟屏 $displayId 等待 ${command.waitMs}ms")
        }
        when (val check = DeviceCommandPolicy.validate(command.shellCommand)) {
            is DeviceCommandPolicy.Check.Invalid -> return failure(index, action, "输入命令被策略拒绝:${check.reason}")
            DeviceCommandPolicy.Check.Valid -> Unit
        }
        val execution = displayManager.exec(command.shellCommand)
        return result(
            index,
            action,
            execution.exitCode == 0,
            if (execution.exitCode == 0) {
                "虚拟屏 $displayId ${command.description}成功"
            } else {
                "虚拟屏 $displayId ${command.description}失败(exit=${execution.exitCode})"
            },
        )
    }

    private fun result(index: Int, action: String, success: Boolean, message: String, displayId: Int? = null) =
        AutomationWorkflowStepResult(index, action, success, message, outcomeUnknown = !success, displayId = displayId)

    private fun failure(index: Int, action: String, message: String, outcomeUnknown: Boolean = false) =
        AutomationWorkflowStepResult(index, action, false, message, outcomeUnknown)
}

@Serializable
data class AutomationWorkflowStep(
    val action: String,
    val packageName: String? = null,
    val displayId: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val dpi: Int? = null,
    val x: Int? = null,
    val y: Int? = null,
    val key: String? = null,
    val text: String? = null,
    val verifyText: String? = null,
    val exact: Boolean = false,
    val maxSwipes: Int = 0,
    val x1: Int? = null,
    val y1: Int? = null,
    val x2: Int? = null,
    val y2: Int? = null,
    val durationMs: Long = 400L,
    val code: String? = null,
    val timeoutMs: Long? = null,
    val textFrom: Int? = null,
    val verifyTextFrom: Int? = null,
    val outputViewId: String? = null,
    val outputSchema: JsonObject? = null,
)

@Serializable
data class AutomationWorkflowStepResult(
    val index: Int,
    val action: String,
    val success: Boolean,
    val message: String,
    val outcomeUnknown: Boolean = false,
    val displayId: Int? = null,
    val outputText: String? = null,
    val resolution: DeviceWorkflowResolution? = null,
    val notDispatched: Boolean = false,
    val structuredOutput: JsonObject? = null,
    val outputFailure: AutomationOutputFailure? = null,
)

internal object AutomationWorkflowParser {
    private const val MAX_STEPS = 20

    fun parse(json: String): Result<List<AutomationWorkflowStep>> = runCatching {
        val raw = AppJson.parseToJsonElement(json)
        require(raw is JsonArray) { "steps 必须是 JSON 数组" }
        require(raw.none { step -> step is JsonObject && "outputSchema" in step && step["outputSchema"] !is JsonObject }) {
            "outputSchema 必须是对象"
        }
        val steps = AppJson.decodeFromJsonElement(ListSerializer(AutomationWorkflowStep.serializer()), raw)
        require(steps.isNotEmpty()) { "steps 不能为空" }
        require(steps.size <= MAX_STEPS) { "steps 最多支持 $MAX_STEPS 步" }
        AutomationWorkflowBindings.validate(steps)?.let { error(it) }
        steps
    }
}

internal fun workflowStepKeys(steps: List<AutomationWorkflowStep>, journal: WorkflowJournal): Map<Int, String> =
    steps.mapIndexed { index, step -> index to workflowStepKey(step, index, journal) }.toMap()

internal fun workflowStepKey(step: AutomationWorkflowStep, index: Int, journal: WorkflowJournal): String {
    val prompt = AppJson.encodeToString(AutomationWorkflowStep.serializer(), step)
    return journal.computeKey(prompt, "automation_workflow:$index")
}

internal fun isTransientScreenWorkflowResult(action: String, result: String): Boolean =
    action in LIVE_SCREEN_READ_ACTIONS && result.isEmpty()

internal fun AutomationWorkflowStepResult.withStructuredOutput(output: JsonObject): AutomationWorkflowStepResult =
    copy(structuredOutput = output, outputText = AutomationWorkflowBindings.validText(output.toString()))

internal fun decodeWorkflowResult(index: Int, step: AutomationWorkflowStep, payload: String): AutomationWorkflowStepResult? {
    val cached = runCatching {
        AppJson.decodeFromString(AutomationWorkflowStepResult.serializer(), payload)
    }.getOrNull()?.takeIf { it.success && it.index == index && it.action == step.action.trim().lowercase() }
        ?: return null
    val declaration = step.outputSchema ?: return cached
    val schema = AutomationOutputSchema.compile(declaration).getOrNull() ?: return null
    val value = cached.structuredOutput ?: return null
    return (schema.check(value.toString()) as? AutomationOutputCheck.Valid)?.let { cached.withStructuredOutput(it.value) }
}

internal fun verifyWorkflowCompletion(step: AutomationWorkflowStep, entry: WorkflowJournal.Entry): WorkflowJournal.Entry {
    if (step.outputSchema == null || entry.status != "done") return entry
    if (entry.nodeKind == WorkflowJournal.NODE_KIND_PROTECTED_DEVICE_RESULT &&
        decodeWorkflowResult(entry.nodeSeq, step, entry.result) != null
    ) return entry
    return entry.copy(result = "", status = STATUS_RESULT_UNAVAILABLE)
}

internal const val STATUS_RUNNING = "running"
private val LIVE_SCREEN_READ_ACTIONS = setOf("read", "virtual_read")
internal const val STATUS_FAILED = "failed"
internal const val STATUS_FAILED_KNOWN = "failed_known"
internal const val STATUS_NOT_DISPATCHED = "not_dispatched"
internal const val STATUS_RESULT_REJECTED = WorkflowJournal.DEVICE_RESULT_REJECTED
internal const val STATUS_RESULT_UNAVAILABLE = WorkflowJournal.DEVICE_RESULT_UNAVAILABLE
internal val WORKFLOW_PAUSE_STATUSES = setOf(
    STATUS_RUNNING, STATUS_FAILED, STATUS_FAILED_KNOWN, STATUS_RESULT_REJECTED, STATUS_RESULT_UNAVAILABLE,
)
private val WORKFLOW_KNOWN_STATUSES = WORKFLOW_PAUSE_STATUSES + setOf("done", WORKFLOW_RETRY_APPROVED, STATUS_NOT_DISPATCHED)
private const val DEFAULT_NODE_SCRIPT_TIMEOUT_MS = 30_000L
private const val MAX_NODE_SCRIPT_TIMEOUT_MS = 300_000L
