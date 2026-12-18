package io.zer0.muse.automation.tools

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.ToolOutcome
import io.zer0.muse.tools.WorkflowJournal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

@Serializable
enum class DeviceWorkflowResolution { SKIP, SUPPLY_TEXT, RETRY }

internal data class DeviceWorkflowPause(
    val runId: String,
    val stepIndex: Int,
    val action: String,
    val outcomeUnknown: Boolean,
    val recordedAt: Long,
    val checkpointId: String,
    val structured: Boolean = false,
    val allowedResolutions: Set<DeviceWorkflowResolution> = DeviceWorkflowResolution.entries.toSet(),
)

internal enum class DeviceWorkflowSettlement { SAVED, STALE, INVALID_INPUT, NOT_ALLOWED }

internal sealed interface DeviceWorkflowCheckpointState {
    data class Pending(val pause: DeviceWorkflowPause) : DeviceWorkflowCheckpointState
    data object Ready : DeviceWorkflowCheckpointState
    data object Unavailable : DeviceWorkflowCheckpointState
    data object Busy : DeviceWorkflowCheckpointState
}

class DeviceWorkflowRecovery(private val journal: WorkflowJournal) {
    private val running = ConcurrentHashMap.newKeySet<String>()
    private val changes = MutableStateFlow(0L)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal fun observePending(): Flow<List<DeviceWorkflowPause>> = changes.mapLatest { loadPending() }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal fun observeCheckpoint(runId: String): Flow<DeviceWorkflowCheckpointState> = changes.mapLatest { checkpoint(runId) }

    internal suspend fun checkpoint(runId: String): DeviceWorkflowCheckpointState = withContext(Dispatchers.IO) {
        if (runId in running) return@withContext DeviceWorkflowCheckpointState.Busy
        try {
            val manifest = readManifest(runId) ?: return@withContext DeviceWorkflowCheckpointState.Unavailable
            if (!journal.pathOf(runId).isFile) return@withContext DeviceWorkflowCheckpointState.Unavailable
            val steps = readProtectedPlan(manifest) ?: return@withContext DeviceWorkflowCheckpointState.Unavailable
            val entries = verifiedEntries(runId, manifest, steps) ?: return@withContext DeviceWorkflowCheckpointState.Unavailable
            if (entries.any { entry ->
                    val action = manifest.actions[entry.nodeSeq]
                    entry.status == "done" && !isTransientScreenWorkflowResult(action, entry.result) &&
                        decodeWorkflowResult(entry.nodeSeq, steps[entry.nodeSeq], entry.result) == null
                }
            ) {
                return@withContext DeviceWorkflowCheckpointState.Unavailable
            }
            val waiting = entries.firstOrNull { it.status != "done" }
            when {
                runId in running -> DeviceWorkflowCheckpointState.Busy
                waiting == null -> DeviceWorkflowCheckpointState.Ready
                waiting != entries.lastOrNull() && waiting.status != STATUS_RESULT_UNAVAILABLE -> DeviceWorkflowCheckpointState.Unavailable
                waiting.status in setOf(WORKFLOW_RETRY_APPROVED, STATUS_NOT_DISPATCHED) -> DeviceWorkflowCheckpointState.Ready
                waiting.status in WORKFLOW_PAUSE_STATUSES -> pauseFor(runId, manifest, waiting, steps[waiting.nodeSeq])
                    ?.let { DeviceWorkflowCheckpointState.Pending(it) } ?: DeviceWorkflowCheckpointState.Unavailable
                else -> DeviceWorkflowCheckpointState.Unavailable
            }
        } catch (error: IOException) {
            Logger.w(TAG, "Unable to read workflow checkpoint: ${error.javaClass.simpleName}")
            DeviceWorkflowCheckpointState.Unavailable
        } catch (error: IllegalStateException) {
            Logger.w(TAG, "Invalid workflow checkpoint: ${error.javaClass.simpleName}")
            DeviceWorkflowCheckpointState.Unavailable
        } catch (error: IllegalArgumentException) {
            Logger.w(TAG, "Invalid workflow identity: ${error.javaClass.simpleName}")
            DeviceWorkflowCheckpointState.Unavailable
        }
    }

    internal suspend fun run(
        runId: String,
        owner: String,
        resume: Boolean,
        steps: List<AutomationWorkflowStep>?,
        beforeSteps: (suspend (String) -> Unit)?,
        execute: suspend (List<AutomationWorkflowStep>) -> ToolOutcome,
    ): ToolOutcome = journal.withRunLock(runId) {
        val admitted = withContext(Dispatchers.IO) { admit(runId, owner, resume, steps) }
        val planned = when (admitted) {
            is Admission.Allowed -> admitted.steps
            is Admission.Blocked -> return@withRunLock ToolOutcome.error(admitted.reason)
        }
        running.add(runId)
        changes.update { it + 1 }
        try {
            beforeSteps?.invoke(runId)
            execute(planned)
        } finally {
            running.remove(runId)
            changes.update { it + 1 }
        }
    }

    internal suspend fun settle(pause: DeviceWorkflowPause, resolution: DeviceWorkflowResolution, suppliedText: String? = null): Boolean =
        settleWithResult(pause, resolution, suppliedText) == DeviceWorkflowSettlement.SAVED

    internal suspend fun settleWithResult(
        pause: DeviceWorkflowPause,
        resolution: DeviceWorkflowResolution,
        suppliedText: String? = null,
    ): DeviceWorkflowSettlement = journal.withRunLock(pause.runId) {
        val manifest = withContext(Dispatchers.IO) { readManifest(pause.runId) }
            ?: return@withRunLock DeviceWorkflowSettlement.STALE
        val steps = if (manifest.protectedPlan != null) {
            readProtectedPlan(manifest) ?: return@withRunLock DeviceWorkflowSettlement.STALE
        } else {
            null
        }
        val entry = waitingCheckpoint(pause.runId, manifest, steps) ?: return@withRunLock DeviceWorkflowSettlement.STALE
        if (entry.nodeSeq != pause.stepIndex || entry.checkpointId != pause.checkpointId) {
            return@withRunLock DeviceWorkflowSettlement.STALE
        }
        val step = steps?.getOrNull(entry.nodeSeq)
        if (steps != null && (step == null || workflowStepKey(step, entry.nodeSeq, journal) != entry.key)) {
            return@withRunLock DeviceWorkflowSettlement.STALE
        }
        if (resolution !in allowedResolutions(entry, step)) return@withRunLock DeviceWorkflowSettlement.NOT_ALLOWED

        val text = if (resolution == DeviceWorkflowResolution.SUPPLY_TEXT) {
            suppliedText?.let(AutomationWorkflowBindings::validText) ?: return@withRunLock DeviceWorkflowSettlement.INVALID_INPUT
        } else {
            null
        }
        val declaration = step?.outputSchema
        val checked = if (declaration != null && text != null) {
            val schema = AutomationOutputSchema.compile(declaration).getOrNull() ?: return@withRunLock DeviceWorkflowSettlement.STALE
            (schema.check(text) as? AutomationOutputCheck.Valid)?.value ?: return@withRunLock DeviceWorkflowSettlement.INVALID_INPUT
        } else {
            null
        }
        withContext(Dispatchers.IO) { touchManifest(pause.runId) }
        if (resolution == DeviceWorkflowResolution.RETRY) {
            journal.approveDeviceRetry(pause.runId, manifest.owner, entry)
        } else {
            val payload = AppJson.encodeToString(
                AutomationWorkflowStepResult.serializer(),
                AutomationWorkflowStepResult(
                    index = entry.nodeSeq,
                    action = manifest.actions[entry.nodeSeq],
                    success = true,
                    message = if (text == null) "用户确认跳过此步骤" else "用户已补录结果",
                    outputText = text.takeIf { checked == null },
                    structuredOutput = checked,
                    resolution = resolution,
                ),
            )
            journal.recordRequired(
                pause.runId,
                entry.nodeSeq,
                entry.key,
                payload,
                "done",
                when {
                    checked != null -> WorkflowJournal.NODE_KIND_PROTECTED_DEVICE_RESULT
                    text != null -> WorkflowJournal.NODE_KIND_SENSITIVE_TOOL
                    else -> WorkflowJournal.NODE_KIND_TOOL_ONLY
                },
            )
        }
        changes.update { it + 1 }
        DeviceWorkflowSettlement.SAVED
    }

    private suspend fun loadPending(): List<DeviceWorkflowPause> = withContext(Dispatchers.IO) {
        journal.deviceRunIds().mapNotNull { runId ->
            if (runId in running) return@mapNotNull null
            try {
                val manifest = readManifest(runId) ?: return@mapNotNull null
                val steps = if (manifest.protectedPlan != null) {
                    readProtectedPlan(manifest) ?: return@mapNotNull null
                } else {
                    null
                }
                val entry = waitingCheckpoint(runId, manifest, steps) ?: return@mapNotNull null
                pauseFor(runId, manifest, entry, steps?.getOrNull(entry.nodeSeq))?.takeUnless { runId in running }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (error: IOException) {
                Logger.w(TAG, "Unable to inspect workflow checkpoint: ${error.javaClass.simpleName}")
                null
            } catch (error: IllegalStateException) {
                Logger.w(TAG, "Workflow checkpoint failed validation: ${error.javaClass.simpleName}")
                null
            }
        }.sortedByDescending { it.recordedAt }
    }

    private suspend fun waitingCheckpoint(
        runId: String,
        manifest: Manifest,
        steps: List<AutomationWorkflowStep>?,
    ): WorkflowJournal.Entry? {
        val entries = verifiedEntries(runId, manifest, steps) ?: return null
        val waiting = entries.firstOrNull { it.status != "done" } ?: return null
        return waiting.takeIf {
            it.status in WORKFLOW_PAUSE_STATUSES && (it == entries.lastOrNull() || it.status == STATUS_RESULT_UNAVAILABLE)
        }
    }

    private suspend fun verifiedEntries(
        runId: String,
        manifest: Manifest,
        steps: List<AutomationWorkflowStep>?,
    ): List<WorkflowJournal.Entry>? {
        if (steps != null && (workflowStepKeys(steps, journal).values.toList() != manifest.keys ||
                steps.map { it.action.trim().lowercase() } != manifest.actions)
        ) return null
        val entries = journal.loadForDeviceResume(runId, manifest.owner).values.sortedBy { it.nodeSeq }
        if (entries.withIndex().any { (index, entry) -> index != entry.nodeSeq || manifest.keys.getOrNull(index) != entry.key }) {
            return null
        }
        return entries.map { entry -> steps?.get(entry.nodeSeq)?.let { verifyWorkflowCompletion(it, entry) } ?: entry }
    }

    private fun pauseFor(
        runId: String,
        manifest: Manifest,
        entry: WorkflowJournal.Entry,
        step: AutomationWorkflowStep?,
    ): DeviceWorkflowPause? {
        val checkpoint = entry.checkpointId ?: return null
        val allowed = allowedResolutions(entry, step)
        if (allowed.isEmpty()) return null
        return DeviceWorkflowPause(
            runId,
            entry.nodeSeq,
            manifest.actions[entry.nodeSeq],
            entry.status in setOf(STATUS_RUNNING, STATUS_FAILED),
            entry.ts,
            checkpoint,
            step?.outputSchema != null,
            allowed,
        )
    }

    private fun allowedResolutions(entry: WorkflowJournal.Entry, step: AutomationWorkflowStep?): Set<DeviceWorkflowResolution> = when {
        entry.status == STATUS_RESULT_UNAVAILABLE || entry.status == STATUS_RESULT_REJECTED ->
            if (step == null) emptySet() else setOf(DeviceWorkflowResolution.SUPPLY_TEXT)
        step?.outputSchema != null -> setOf(DeviceWorkflowResolution.SUPPLY_TEXT, DeviceWorkflowResolution.RETRY)
        else -> DeviceWorkflowResolution.entries.toSet()
    }

    @Suppress("ReturnCount")
    private suspend fun admit(runId: String, owner: String, resume: Boolean, supplied: List<AutomationWorkflowStep>?): Admission {
        val existing = readManifest(runId)
        if (resume) {
            if (existing == null || existing.owner != owner || !journal.pathOf(runId).isFile) {
                return Admission.Blocked("找不到本会话可恢复的运行 $runId，或断点已过期。请先核对设备上的结果。")
            }
        } else if (existing != null || journal.pathOf(runId).exists()) {
            return Admission.Blocked("这个运行编号已被使用")
        }
        val steps = supplied ?: existing?.let { readProtectedPlan(it) }
            ?: return Admission.Blocked("无法读取原步骤。请在原会话提供完整步骤后再继续。")
        AutomationWorkflowBindings.validate(steps)?.let { return Admission.Blocked(it) }
        val keys = workflowStepKeys(steps, journal).values.toList()
        if (existing != null && keys.take(existing.keys.size) != existing.keys) {
            return Admission.Blocked("运行 $runId 的步骤已变化。请恢复原有步骤后再继续。")
        }
        if (existing != null && keys == existing.keys && supplied == null) {
            touchManifest(runId)
        } else {
            val plainPlan = AppJson.encodeToString(ListSerializer(AutomationWorkflowStep.serializer()), steps)
            val protectedPlan = journal.protectDevicePlan(plainPlan)
            writeManifest(runId, Manifest(owner, steps.map { it.action.trim().lowercase() }, keys, protectedPlan))
        }
        if (!resume) journal.createDeviceRunLog(runId)
        return Admission.Allowed(steps)
    }

    private suspend fun readProtectedPlan(manifest: Manifest): List<AutomationWorkflowStep>? {
        val encrypted = manifest.protectedPlan ?: return null
        val plain = journal.readDevicePlan(encrypted) ?: return null
        return AutomationWorkflowParser.parse(plain).getOrNull()
    }

    private fun touchManifest(runId: String) {
        Files.setLastModifiedTime(journal.deviceRunFile(runId).toPath(), FileTime.fromMillis(System.currentTimeMillis()))
    }

    private fun readManifest(runId: String): Manifest? {
        val file = journal.deviceRunFile(runId)
        if (!file.exists()) return null
        check(file.isFile && file.length() <= MAX_MANIFEST_BYTES) { "Invalid device workflow record" }
        val manifest = try {
            AppJson.decodeFromString(Manifest.serializer(), file.readText(Charsets.UTF_8))
        } catch (error: kotlinx.serialization.SerializationException) {
            throw IllegalStateException("Invalid device workflow record", error)
        }
        check(manifest.actions.size == manifest.keys.size) { "Inconsistent device workflow record" }
        return manifest
    }

    private fun writeManifest(runId: String, manifest: Manifest) {
        val file = journal.deviceRunFile(runId)
        val scratch = File.createTempFile("workflow-", ".part", file.parentFile)
        try {
            val bytes = AppJson.encodeToString(Manifest.serializer(), manifest).toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_MANIFEST_BYTES) { "device workflow plan exceeds storage limit" }
            FileOutputStream(scratch).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            Files.move(scratch.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (scratch.exists() && !scratch.delete()) Logger.w(TAG, "Unable to remove temporary workflow record")
        }
    }

    @Serializable
    private data class Manifest(val owner: String, val actions: List<String>, val keys: List<String>, val protectedPlan: String? = null)

    private sealed interface Admission {
        data class Allowed(val steps: List<AutomationWorkflowStep>) : Admission
        data class Blocked(val reason: String) : Admission
    }

    companion object {
        private const val TAG = "DeviceWorkflowRecovery"
        private const val MAX_MANIFEST_BYTES = 8_388_608L

        fun owner(context: ToolExecutionContext?): String? {
            val execution = context ?: return null
            val session = execution.sessionId?.takeIf { it.isNotBlank() } ?: return null
            val identity = listOf(execution.scope, execution.spaceId, execution.assistantId.orEmpty(), session, execution.taskId.orEmpty())
                .joinToString("") { "${it.length}:$it" }
            val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }
    }
}

internal const val WORKFLOW_RETRY_APPROVED = WorkflowJournal.DEVICE_RETRY_APPROVED
