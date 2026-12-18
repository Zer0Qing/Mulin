package io.zer0.muse.tools

import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.terminal.TerminalJobRegistry
import io.zer0.muse.workspace.WorkspaceSessionBindingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException

object TerminalJobTools {
    private const val START_TOOL = "terminal_job_start"
    private const val START_DETAIL = "terminalJobStarted"
    private const val TAG = "TerminalJobTools"
    private val registry = TerminalJobRegistry.workspaceJobs

    internal fun registryForTests(): TerminalJobRegistry = registry

    internal fun startedJob(outcome: ToolOutcome, ownerSessionId: String): TerminalJobRegistry.StartedJob? {
        if (outcome.isError || outcome.resultUnconfirmed) return null
        val receipt = outcome.details[START_DETAIL] as? TerminalJobRegistry.StartedJob ?: return null
        return receipt.takeIf { registry.ownsStartedJob(it, ownerSessionId) }
    }

    fun register(
        toolRegistry: ToolRegistry,
        workspaceDir: File,
        bindings: WorkspaceSessionBindingStore,
        context: Context? = null,
        waits: DeferredResultStore? = null,
    ) {
        registerWithLauncher(toolRegistry, workspaceDir, bindings, context, ShellJobLauncher(workspaceDir), waits)
    }

    internal fun registerWithLauncher(
        toolRegistry: ToolRegistry,
        workspaceDir: File,
        bindings: WorkspaceSessionBindingStore,
        context: Context?,
        launcher: TerminalJobRegistry.Launcher,
        waits: DeferredResultStore? = null,
    ) {
        val sessionRequired = text(context, R.string.ux91_terminal_session_required, "后台命令需要会话。")
        val missing = text(context, R.string.ux91_terminal_missing, "当前会话没有这个后台作业。")
        toolRegistry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = START_TOOL,
                description = "在应用工作区提交一条后台 shell 命令。返回 job_id，可用 terminal_job_status 查询状态和退出码。",
                parameters = mapOf(
                    "command" to "要执行的 shell 命令（支持管道与重定向）",
                    "label" to "便于在本机识别的名称（可选）",
                ),
                required = setOf("command"),
                category = "built-in",
                riskLevel = ToolRiskLevel.HIGH,
            ),
        ) { args, execution ->
            if (execution == null) return@registerOutcomeWithContext ToolOutcome.error(sessionRequired)
            val sessionId = execution.sessionId?.takeIf(String::isNotBlank)
                ?: return@registerOutcomeWithContext ToolOutcome.error(sessionRequired)
            val command = args["command"]?.trim().orEmpty()
            if (command.isEmpty()) {
                return@registerOutcomeWithContext ToolOutcome.error(emptyCommandText(context))
            }
            if (ShellCommandBoundary.forbidReason(command, workspaceDir) != null) {
                return@registerOutcomeWithContext ToolOutcome.error(
                    text(context, R.string.ux91_terminal_command_blocked, "这条命令超出了后台执行的安全范围。"),
                )
            }
            if (execution.mayExecute?.invoke() == false) {
                return@registerOutcomeWithContext ToolOutcome.error(
                    text(context, R.string.tools_retry_context_changed, "执行上下文已变更，请重试。"),
                )
            }
            val label = args["label"]?.takeIf(String::isNotBlank) ?: command.take(40)
            start(bindings, launcher, execution, sessionId, label, command, context, waits)
        }

        toolRegistry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = "terminal_job_status",
                description = "查看本会话后台作业的运行状态和已确认的退出码。",
                parameters = mapOf("job_id" to "terminal_job_start 返回的 job_id"),
                required = setOf("job_id"),
                category = "built-in",
                riskLevel = ToolRiskLevel.NORMAL,
            ),
        ) { args, execution ->
            val sessionId = execution?.sessionId?.takeIf(String::isNotBlank)
                ?: return@registerOutcomeWithContext ToolOutcome.error(sessionRequired)
            val id = args["job_id"]?.trim().orEmpty()
            if (execution.mayExecute?.invoke() == false) return@registerOutcomeWithContext ToolOutcome.error(missing)
            val job = registry.get(id, sessionId)?.takeIf {
                registry.matchesOwner(id, sessionId, execution.assistantId, execution.spaceId, execution.taskId)
            }
            if (job == null) {
                if (execution.taskId != null) return@registerOutcomeWithContext ToolOutcome.error(missing)
                val evidence = savedTerminalEvidence(waits, id, execution, sessionId)
                    ?: return@registerOutcomeWithContext ToolOutcome.error(missing)
                // 内存台账里没有这条作业：只按持久回执对账，没有确认结果时标为待核实，绝不自动重跑命令。
                val state = if (evidence.outcome != null) evidence.state else TerminalJobRegistry.State.LOST
                return@registerOutcomeWithContext ToolOutcome.ok(
                    jobSummary(id, state, evidence.exitCode, context, reconciledFromJournal = true),
                )
            }
            io.zer0.muse.data.agentbot.recordBotLiveTerminalObservation(sessionId, job)
            val elapsed = ((job.endedAt ?: System.currentTimeMillis()) - job.startedAt).coerceAtLeast(0)
            ToolOutcome.ok(jobSummary(job, context) + "  elapsed_ms=$elapsed")
        }

        toolRegistry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = "terminal_job_kill",
                description = "终止本会话中仍在运行的后台作业。",
                parameters = mapOf("job_id" to "要终止的 job_id"),
                required = setOf("job_id"),
                category = "built-in",
                riskLevel = ToolRiskLevel.HIGH,
            ),
        ) { args, execution ->
            val sessionId = execution?.sessionId?.takeIf(String::isNotBlank)
                ?: return@registerOutcomeWithContext ToolOutcome.error(sessionRequired)
            val id = args["job_id"]?.trim().orEmpty()
            if (execution.mayExecute?.invoke() != false &&
                registry.matchesOwner(id, sessionId, execution.assistantId, execution.spaceId, execution.taskId) &&
                registry.kill(id, sessionId)
            ) {
                ToolOutcome.ok("job_id=$id  " + stateLabel(TerminalJobRegistry.State.KILLED, context))
            } else {
                ToolOutcome.error(
                    text(context, R.string.ux91_terminal_kill_failed, "未能终止作业，可用 terminal_job_status 核对状态。"),
                )
            }
        }

        toolRegistry.registerWithContext(
            ToolRegistry.ToolDef(
                name = "terminal_job_list",
                description = "列出本会话保留的后台作业及其状态。",
                parameters = emptyMap(),
                category = "built-in",
                riskLevel = ToolRiskLevel.NORMAL,
            ),
        ) { _, execution ->
            val sessionId = execution.sessionId?.takeIf(String::isNotBlank)
                ?: return@registerWithContext "Error: $sessionRequired"
            if (execution.mayExecute?.invoke() == false) return@registerWithContext "Error: $missing"
            val lines = mutableListOf<String>()
            val listed = mutableSetOf<String>()
            val jobs = registry.list(sessionId).filter {
                registry.matchesOwner(it.id, sessionId, execution.assistantId, execution.spaceId, execution.taskId)
            }
            jobs.forEach { job ->
                lines += jobSummary(job, context)
                listed += job.id
            }
            if (execution.taskId == null) {
                // 重连/重启后内存台账可能为空：同一会话、空间与助手的持久回执参与对账，不会重新执行命令。
                val savedTasks = waits?.tasks?.value?.values
                if (savedTasks != null) {
                    for (task in savedTasks) {
                        val evidence = task.terminal ?: continue
                        if (!evidence.owns(task, sessionId, execution.assistantId, execution.spaceId)) continue
                        if (!listed.add(evidence.jobId)) continue
                        val state = if (evidence.outcome != null) evidence.state else TerminalJobRegistry.State.LOST
                        lines += jobSummary(evidence.jobId, state, evidence.exitCode, context, reconciledFromJournal = true)
                    }
                }
            }
            if (lines.isEmpty()) {
                text(context, R.string.ux91_terminal_list_empty, "当前会话没有后台作业。")
            } else {
                lines.joinToString("\n")
            }
        }
    }

    private suspend fun start(
        bindings: WorkspaceSessionBindingStore,
        launcher: TerminalJobRegistry.Launcher,
        execution: ToolExecutionContext,
        sessionId: String,
        label: String,
        command: String,
        context: Context?,
        waits: DeferredResultStore?,
    ): ToolOutcome {
        if (execution.executionTarget?.trim()?.lowercase().orEmpty() !in setOf("", "auto", "local")) {
            return ToolOutcome.error("Error: This terminal runs only on the phone. The selected computer was not used.")
        }
        val deviceRun = currentCoroutineContext()[io.zer0.muse.data.agentbot.TaskDeviceRun]
        val binding = TerminalJobRegistry.Binding(
            ownerSessionId = sessionId,
            spaceId = execution.spaceId,
            assistantId = execution.assistantId,
            taskId = execution.taskId,
            requestUserMessageId = execution.requestUserMessageId,
            toolCallId = execution.toolCallId,
            executionPlace = io.zer0.muse.data.computenode.ExecutionPlace.Phone,
            selectedTarget = deviceRun?.selection?.key ?: execution.executionTarget,
            taskRunId = deviceRun?.runId,
            operationId = currentCoroutineContext()[io.zer0.muse.data.agentbot.TaskDeviceAttempt]?.operationId,
        )
        val caller = currentCoroutineContext()
        var accepted: TerminalJobRegistry.StartedJob? = null
        try {
            val attempt = caller[io.zer0.muse.data.agentbot.TaskDeviceAttempt]
            attempt?.prepareLocal()
            val result = bindings.startUnrestrictedCommand(sessionId) {
                caller.ensureActive()
                registry.submitBound(label, command, launcher, binding).also {
                    accepted = (it as? TerminalJobRegistry.SubmitResult.Accepted)?.startedJob
                }
            } ?: return ToolOutcome.error(
                text(context, R.string.ux91_terminal_scoped_session, "此会话按目录授权，请使用工作区工具。"),
            )
            val started = accepted
            if (started != null) {
                attempt?.terminal(started, registry)
                publishStarted(execution, started, waits)
            } else {
                attempt?.block()
            }
            return submissionOutcome(result, context)
        } catch (cancelled: CancellationException) {
            accepted?.let(registry::abandonStart)
            throw cancelled
        } catch (_: IOException) {
            return launchError(context)
        } catch (_: SecurityException) {
            return launchError(context)
        }
    }

    private suspend fun publishStarted(
        execution: ToolExecutionContext,
        receipt: TerminalJobRegistry.StartedJob,
        waits: DeferredResultStore?,
    ) {
        try {
            val callback = execution.onTerminalJobStarted
            if (callback != null) {
                callback(receipt)
                return
            }
            val origin = execution.delegationOrigin ?: return
            if (waits != null && execution.liveControl == null && !execution.isSubagentContext &&
                origin.anchorMessageId == execution.messageId
            ) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    observeTerminalWait(registry, waits, receipt, origin)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 作业已启动，保留提交回执，避免调用方把通知异常视作可重试的启动失败。
            Logger.w(TAG, "终端作业回执未能交付给宿主订阅")
        }
    }

    internal fun submissionOutcome(result: TerminalJobRegistry.SubmitResult, context: Context? = null): ToolOutcome = when (result) {
        is TerminalJobRegistry.SubmitResult.Accepted -> {
            val started = text(context, R.string.ux91_terminal_submitted, "已提交后台作业。可用 terminal_job_status 查询状态。")
            val receipt = result.startedJob
            val details = if (receipt == null) emptyMap() else mapOf(START_DETAIL to receipt)
            val device = if (receipt?.executionPlace == io.zer0.muse.data.computenode.ExecutionPlace.Phone) {
                "  " + text(context, R.string.hana_location_this_phone, "此手机")
            } else {
                ""
            }
            ToolOutcome.ok("job_id=${result.job.id}\n$started$device", details)
        }
        is TerminalJobRegistry.SubmitResult.Rejected -> ToolOutcome.error(
            when (result.reason) {
                TerminalJobRegistry.Rejection.EMPTY_COMMAND -> emptyCommandText(context)
                TerminalJobRegistry.Rejection.TOO_MANY_RUNNING -> text(
                    context,
                    R.string.ux91_terminal_cap,
                    "后台作业已达上限。可用 terminal_job_list 查看状态。",
                )
            },
        )
    }

    private fun launchError(context: Context?): ToolOutcome {
        Logger.w(TAG, "终端进程启动失败")
        return ToolOutcome.error(text(context, R.string.ux91_terminal_launch_failed, "无法启动后台作业。"))
    }

    private fun emptyCommandText(context: Context?) = text(context, R.string.ux91_terminal_command_empty, "请输入要执行的命令。")

    /** 持久回执按现有会话+助手+空间权限隔离；找不到或不匹配一律视为没有回执。 */
    private fun savedTerminalEvidence(
        waits: DeferredResultStore?,
        id: String,
        execution: ToolExecutionContext,
        sessionId: String,
    ): TerminalWait? {
        val saved = waits?.getTask("terminal:$id") ?: return null
        val evidence = saved.terminal ?: return null
        if (evidence.jobId != id) return null
        if (!evidence.owns(saved, sessionId, execution.assistantId, execution.spaceId)) return null
        return evidence
    }

    private fun jobSummary(job: TerminalJobRegistry.Snapshot, context: Context?): String =
        buildString {
            append(jobSummary(job.id, job.state, job.exitCode, context))
            if (job.executionPlace == io.zer0.muse.data.computenode.ExecutionPlace.Phone) {
                append("  ").append(text(context, R.string.hana_location_this_phone, "此手机"))
            }
        }

    private fun jobSummary(
        id: String,
        state: TerminalJobRegistry.State,
        code: Int?,
        context: Context?,
        reconciledFromJournal: Boolean = false,
    ): String = buildString {
        val outcome = io.zer0.muse.terminal.classifyTerminalJobOutcome(state, code)
        val label = when (outcome) {
            null -> stateLabel(TerminalJobRegistry.State.RUNNING, context)
            io.zer0.muse.terminal.TerminalJobOutcome.EXITED_OK -> stateLabel(TerminalJobRegistry.State.FINISHED, context)
            io.zer0.muse.terminal.TerminalJobOutcome.EXITED_NONZERO -> stateLabel(TerminalJobRegistry.State.FAILED, context)
            io.zer0.muse.terminal.TerminalJobOutcome.STOPPED_BY_USER -> stateLabel(TerminalJobRegistry.State.KILLED, context)
            io.zer0.muse.terminal.TerminalJobOutcome.RESULT_UNKNOWN_LOST -> stateLabel(TerminalJobRegistry.State.LOST, context)
        }
        append("job_id=$id  $label")
        if (outcome == io.zer0.muse.terminal.TerminalJobOutcome.EXITED_OK ||
            outcome == io.zer0.muse.terminal.TerminalJobOutcome.EXITED_NONZERO
        ) append("  exit_code=$code")
        if (outcome == io.zer0.muse.terminal.TerminalJobOutcome.RESULT_UNKNOWN_LOST) {
            append("  ").append(text(context, R.string.terminal_reconnect_verification_required, "待核实，不会自动重跑"))
        }
        if (reconciledFromJournal) append("  source=journal")
    }

    private fun stateLabel(state: TerminalJobRegistry.State, context: Context?): String = when (state) {
        TerminalJobRegistry.State.RUNNING -> text(context, R.string.ux91_terminal_running, "运行中")
        TerminalJobRegistry.State.FINISHED -> text(context, R.string.terminal_wait_zero, "终端命令已退出，退出码为 0。任务结果还需核对。")
        TerminalJobRegistry.State.FAILED -> text(context, R.string.ux91_terminal_failed, "退出码非零")
        TerminalJobRegistry.State.LOST -> text(context, R.string.terminal_wait_unknown, "无法确认命令的退出状态。请先核对结果。")
        TerminalJobRegistry.State.KILLED -> text(context, R.string.ux91_terminal_killed, "已终止")
    }

    private fun text(context: Context?, id: Int, fallback: String): String = context?.getString(id) ?: fallback
}

internal class ShellJobLauncher(private val workspaceDir: File) : TerminalJobRegistry.Launcher {
    override fun launch(command: String, onOutput: (String) -> Unit): TerminalJobRegistry.Handle {
        val process = ProcessBuilder("/system/bin/sh", "-c", command)
            .directory(workspaceDir)
            .redirectErrorStream(true)
            .start()
        val reader = Thread {
            try {
                val buffer = CharArray(4096)
                process.inputStream.bufferedReader().use { reader ->
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        onOutput(String(buffer, 0, count))
                    }
                }
            } catch (_: IOException) {
                Logger.w("ShellJobLauncher", "无法继续读取后台作业输出，退出状态仍由进程确认")
            }
        }.apply {
            isDaemon = true
            name = "muse-terminal-job"
        }
        try {
            reader.start()
        } catch (error: RuntimeException) {
            process.destroyForcibly()
            throw error
        }
        return object : TerminalJobRegistry.Handle {
            override fun waitFor(): Int {
                val exit = process.waitFor()
                reader.join(2_000)
                return exit
            }

            override fun kill() {
                process.destroyForcibly()
            }

            override fun requestKill(): Boolean {
                if (!process.isAlive) return false
                kill()
                return true
            }
        }
    }
}
