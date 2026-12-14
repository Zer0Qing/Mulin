package io.zer0.muse.data.agentbot

import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CancellationException
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

internal data class BotLiveWorkFence(
    val binding: BotLiveBinding,
    val stateVersion: Long,
    val controlSequence: Long,
) {
    constructor(state: BotLiveState) : this(state.binding, state.stateVersion, state.controlSequence)

    fun matches(state: BotLiveState?): Boolean = state != null && BotLiveWorkFence(state) == this && permitsWork(state)

    companion object {
        fun permitsWork(state: BotLiveState): Boolean = state.binding.runId.isNotBlank() && !state.revoked && !state.hasPendingControl &&
            state.unresolvedActions == 0 &&
            (state.phase == BotLivePhase.RUNNING || state.phase == BotLivePhase.FINISHED)
    }
}

internal class BotLiveWorkGate(
    private val fence: BotLiveWorkFence,
    private val enabled: () -> Boolean,
    private val ownsOrigin: suspend (BotLiveBinding) -> Boolean,
    private val readState: suspend (String) -> BotLiveState?,
) {
    fun locallyEnabled(): Boolean = enabled() && !ProcessWriteGate.restoring &&
        ProcessWriteGate.generation == fence.binding.generation

    suspend fun current(): Boolean = locallyEnabled() && ownsOrigin(fence.binding) &&
        fence.matches(readState(fence.binding.taskId)) && locallyEnabled()

    suspend fun <T> useClick(click: BotLiveWorkClick<T>, action: suspend (T) -> Unit): Boolean {
        if (!click.consume(fence) || !current()) return false
        action(click.value)
        return true
    }
}

internal class BotLiveWorkClick<T>(private val fence: BotLiveWorkFence, val value: T) {
    private val consumed = AtomicBoolean()

    fun consume(expected: BotLiveWorkFence): Boolean = fence == expected && consumed.compareAndSet(false, true)
}

internal enum class BotLiveWorkAvailability {
    READ,
    DRAFT,
    CONNECT,
    PERSON,
    UNSUPPORTED,
    LOCKED,
}

internal enum class BotLiveWorkWorkspace { NOT_SELECTED, UNAVAILABLE, READ, WRITE }

internal suspend fun inspectBotLiveWorkWorkspace(workspace: WorkspaceManager, sessionId: String): BotLiveWorkWorkspace {
    val ids = workspace.sessionMountIds(sessionId) ?: return BotLiveWorkWorkspace.NOT_SELECTED
    if (ids.isEmpty()) return BotLiveWorkWorkspace.UNAVAILABLE
    val selected = workspace.mounts().filter { it.id in ids }
    return when {
        selected.any { it.canRead && it.canWrite } -> BotLiveWorkWorkspace.WRITE
        selected.any { it.canRead } -> BotLiveWorkWorkspace.READ
        else -> BotLiveWorkWorkspace.UNAVAILABLE
    }
}

internal sealed interface BotLiveWorkDraft {
    data class Form(val title: String, val fields: List<Field>) : BotLiveWorkDraft {
        data class Field(val name: String = "", val value: String = "")
    }

    data class Mail(val recipient: String, val subject: String, val body: String) : BotLiveWorkDraft {
        fun isValid(): Boolean = recipient.trim().matches(addressPattern) && subject.isNotBlank() && body.isNotBlank()

        private companion object {
            val addressPattern = Regex("[A-Za-z0-9_.+%-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+")
        }
    }

    data class Calendar(
        val title: String,
        val location: String,
        val startMillis: Long,
        val endMillis: Long,
        val zone: ZoneId,
    ) : BotLiveWorkDraft {
        companion object {
            fun preview(title: String, location: String, start: String, end: String, zone: ZoneId): Calendar? {
                if (title.isBlank()) return null
                val begin = parseTime(start, zone) ?: return null
                val finish = parseTime(end, zone) ?: return null
                if (finish <= begin) return null
                return Calendar(title.trim(), location.trim(), begin, finish, zone)
            }

            private fun parseTime(input: String, zone: ZoneId): Long? = try {
                val local = LocalDateTime.parse(input.trim().replace(' ', 'T'))
                // Ambiguous and skipped wall times need a different time from the user.
                zone.rules.getValidOffsets(local).singleOrNull()?.let { local.toInstant(it).toEpochMilli() }
            } catch (error: DateTimeException) {
                Logger.d("BotLiveWork", "Calendar draft time is incomplete or invalid")
                null
            }
        }
    }
}

internal inline fun <T> botLiveWorkAttempt(onFailure: () -> T, block: () -> T): T = try {
    block()
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    Logger.w("BotLiveWork", "Task work operation failed: ${error.javaClass.simpleName}")
    onFailure()
}

internal fun BotRoutineEntity.isBotLiveWorkPreview(binding: BotLiveBinding): Boolean =
    botId == binding.botId && enabled && runStepByStep && goalPrompt.isNotBlank() &&
        !isSkillBacked && triggerType == RoutineTriggerType.MANUAL && visibleInSpace(binding.spaceId) &&
        RoutineWorkflowPlan.isValid(RoutineWorkflowPlan.stepsFrom(stepsSummary))
