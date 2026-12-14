package io.zer0.muse.ui.schedule

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.zer0.muse.automation.core.AutomationExecutionState
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.data.schedule.ScheduledTaskNoticeStatus
import io.zer0.muse.data.schedule.executionPresentation
import io.zer0.muse.data.schedule.scheduledNoticeStatus
import io.zer0.muse.schedule.ScheduledTaskRunner
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion

internal data class ScheduleReceiptMark(
    val id: String,
    val at: Long,
    val state: AutomationExecutionState,
    val missed: Boolean,
    val notice: ScheduledTaskNoticeStatus?,
)

private fun ScheduledTaskExecutionEntity.motionMark() = ScheduleReceiptMark(
    id = id,
    at = executedAt,
    state = executionPresentation().state,
    missed = status == ScheduledTaskRunner.STATUS_MISSED,
    notice = scheduledNoticeStatus,
)

internal fun changedScheduleReceipt(
    previous: List<ScheduleReceiptMark>?,
    current: List<ScheduleReceiptMark>,
): String? {
    if (previous == null) return null
    val newest = current.firstOrNull() ?: return null
    val oldHead = previous.firstOrNull()
    // Only a new head can be a live arrival when the history query expands.
    if (oldHead == null || newest.at > oldHead.at || (newest.at == oldHead.at && newest.id > oldHead.id)) {
        return newest.id
    }
    val previousById = previous.associateBy { it.id }
    return current.firstOrNull { mark ->
        previousById[mark.id]?.let { old -> old != mark } == true
    }?.id
}

internal class ScheduleReceiptMotion {
    private val pulse = Animatable(0f)
    private var receiptId by mutableStateOf<String?>(null)

    fun pulseFor(id: String): Float = if (id == receiptId) pulse.value else 0f

    suspend fun show(id: String?, spec: FiniteAnimationSpec<Float>) {
        receiptId = id
        pulse.snapTo(if (id == null) 0f else 1f)
        if (id != null) pulse.animateTo(0f, spec)
    }
}

@Composable
internal fun rememberScheduleReceiptMotion(executions: List<ScheduledTaskExecutionEntity>?): ScheduleReceiptMotion {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val enabled = !MuseMotion.isReducedMotion() && lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val motion = remember(enabled) { ScheduleReceiptMotion() }
    val spec = MuseMotion.tween<Float>(MuseAnimation.FAST_MS, MuseAnimation.EaseInCubic)
    val current = remember(executions) { executions?.map { it.motionMark() } }
    var previous by remember(motion) { mutableStateOf(current) }

    LaunchedEffect(motion, current) {
        val changed = current?.let { changedScheduleReceipt(previous, it) }
        previous = current
        motion.show(changed.takeIf { enabled }, spec)
    }
    return motion
}
