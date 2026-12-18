package io.zer0.muse.data.agentbot

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.computenode.ComputeTargetRouter
import io.zer0.muse.computenode.TaskExecutionTargetBinding
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.tools.ToolDataPrivacy
import kotlinx.serialization.Serializable
import java.util.UUID

/** 显示名只在选定或观察到执行时记录，历史不依赖之后的节点目录。 */
@Serializable
data class TaskDeviceChoice(
    val key: String,
    val name: String = "",
    val pairing: String = "",
) {
    val remote: Boolean get() = key.startsWith(ComputeTargetRouter.TARGET_NODE_PREFIX)

    fun allows(node: RemoteComputeNodeEntity): Boolean = node.encryptedNodeToken.isNotBlank() && (
        key == "auto" ||
            (key == ComputeTargetRouter.nodeTarget(node.nodeId) && pairing.isNotBlank() && pairing == node.pairingIdentity())
        )

    internal companion object {
        val phone = TaskDeviceChoice(ExecutionPlace.Phone.stableKey)
        val auto = TaskDeviceChoice("auto")

        fun capture(binding: TaskExecutionTargetBinding, node: RemoteComputeNodeEntity?): TaskDeviceChoice {
            val selected = (binding as? TaskExecutionTargetBinding.Explicit)?.place ?: return auto
            if (selected == ExecutionPlace.Phone) return phone
            if (node == null || selected.stableKey != ComputeTargetRouter.nodeTarget(node.nodeId)) {
                return TaskDeviceChoice(selected.stableKey)
            }
            return computer(node)
        }

        fun computer(node: RemoteComputeNodeEntity): TaskDeviceChoice {
            val name = node.name.trim().takeUnless { it == node.host || it == node.nodeId }.orEmpty()
            return TaskDeviceChoice(
                ComputeTargetRouter.nodeTarget(node.nodeId),
                ToolDataPrivacy.redactText(name).take(120),
                node.pairingIdentity(),
            )
        }
    }
}

private fun RemoteComputeNodeEntity.pairingIdentity(): String = goalLedgerKey(
    nodeId, createdAt.toString(), connectionMode, host, sshPort.toString(), daemonPort.toString(),
    username, authType, encryptedCredential, encryptedNodeToken, tlsFingerprint,
)

@Serializable
enum class DeviceOperation {
    SHELL,
    PYTHON,
    NODE,
    TERMINAL,
    FILE,
    ;

    internal companion object {
        fun tool(name: String): DeviceOperation? = byTool[name]

        private val byTool = mapOf(
            "execute_shell" to SHELL,
            "execute_python_script" to PYTHON,
            "execute_node_script" to NODE,
            "terminal_job_start" to TERMINAL,
        )
    }
}

@Serializable
enum class DeviceReceiptPhase { PREPARED, SUBMITTING, OBSERVED, ENDED, BLOCKED, INTERRUPTED }

@Serializable
data class TaskDeviceReceipt(
    val operationId: String,
    val revision: Int,
    val kind: DeviceOperation,
    val selected: TaskDeviceChoice,
    val phase: DeviceReceiptPhase,
    val actual: TaskDeviceChoice? = null,
    val readiness: String? = null,
    val executionId: String = "",
    val process: String,
) {
    internal fun encoded(): String = AppJson.encodeToString(serializer(), this)

    internal fun forHistory(run: TaskRunEntity): TaskDeviceReceipt {
        val unfinished = phase in setOf(DeviceReceiptPhase.PREPARED, DeviceReceiptPhase.SUBMITTING, DeviceReceiptPhase.OBSERVED)
        return if (unfinished && (process != processIdentity || (run.finishedAt > 0 && kind != DeviceOperation.TERMINAL))) {
            copy(phase = DeviceReceiptPhase.INTERRUPTED)
        } else {
            this
        }
    }

    internal companion object {
        val processIdentity: String = UUID.randomUUID().toString()

        fun read(raw: String): TaskDeviceReceipt? = runCatching { AppJson.decodeFromString(serializer(), raw) }.getOrNull()?.takeIf {
            it.operationId.isNotBlank() && it.revision > 0 &&
                (it.phase != DeviceReceiptPhase.BLOCKED || it.actual == null) &&
                (it.actual == null || it.actual.key != "auto") &&
                (it.phase !in setOf(DeviceReceiptPhase.OBSERVED, DeviceReceiptPhase.ENDED) || it.actual != null) &&
                (it.actual == null || it.kind == DeviceOperation.FILE || it.selected.key == "auto" || it.selected.key == it.actual.key)
        }
    }
}

internal suspend fun AgentBotRepository.recordFileDevice(
    task: BotTaskEntity,
    run: TaskRunEntity,
    fileAttempt: String,
    phase: DeviceReceiptPhase,
    generation: Long = ProcessWriteGate.generation,
) {
    resultOf {
        val receipt = TaskDeviceReceipt(
            operationId = goalLedgerKey(task.taskId, run.runId, "workspace", fileAttempt),
            revision = run.taskRevision,
            kind = DeviceOperation.FILE,
            selected = taskDeviceSelection(task),
            phase = phase,
            actual = TaskDeviceChoice.phone.takeIf { phase == DeviceReceiptPhase.ENDED },
            process = TaskDeviceReceipt.processIdentity,
        )
        recordDeviceReceipt(task, run, generation, receipt)
    }.onError { _, error ->
        Logger.w("TaskDevice", "File location evidence unavailable; the original write receipt remains authoritative", error)
    }
}
