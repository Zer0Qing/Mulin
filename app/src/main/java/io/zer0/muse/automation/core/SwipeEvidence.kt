package io.zer0.muse.automation.core

import kotlin.math.abs

/** 只有对应控件在手势轴上同向移动，才能把界面变化归为滑动。 */
internal enum class SwipeEvidence {
    MOVED, REVERSED, STILL, UNCERTAIN;

    fun message(): String = when (this) {
        MOVED -> ScreenChange.scrollResult(ScreenChange.Evidence.CHANGED)
        STILL -> ScreenChange.scrollResult(ScreenChange.Evidence.UNCHANGED)
        REVERSED -> "内容移动方向与手势相反，请重新读取屏幕并确认位置。"
        UNCERTAIN -> "已发出滑动手势，无法确认内容是否移动。请重新读取屏幕，避免重复滑动。"
    }
}

internal fun swipeEvidence(before: ScreenInfo?, after: ScreenInfo?, dx: Int, dy: Int): SwipeEvidence {
    if (before == null || after == null || before.packageName.isNullOrBlank() ||
        before.packageName != after.packageName || before.activityName != after.activityName ||
        before.screenWidth != after.screenWidth || before.screenHeight != after.screenHeight ||
        before.source != after.source || before.incompleteReason != null || after.incompleteReason != null ||
        before.requiresUserAction() || after.requiresUserAction() || before.nodes.isEmpty() || after.nodes.isEmpty()
    ) return SwipeEvidence.UNCERTAIN
    if (before.nodes == after.nodes) return SwipeEvidence.STILL
    val vertical = abs(dy) >= abs(dx)
    val distance = if (vertical) dy else dx
    if (distance == 0) return SwipeEvidence.UNCERTAIN
    fun anchors(info: ScreenInfo) = info.nodes.asSequence()
        .filter { it.boundsRight > it.boundsLeft && it.boundsBottom > it.boundsTop && !it.isEditable }
        .filter { !it.text.isNullOrBlank() || !it.contentDescription.isNullOrBlank() }
        .groupBy { it.copy(boundsLeft = 0, boundsRight = 0, boundsTop = 0, boundsBottom = 0) }
    val targets = anchors(after)
    val deltas = anchors(before).mapNotNull { (key, candidates) ->
        val first = candidates.singleOrNull() ?: return@mapNotNull null
        val last = targets[key]?.singleOrNull() ?: return@mapNotNull null
        val x = last.centerX - first.centerX
        val y = last.centerY - first.centerY
        val along = if (vertical) y else x
        val across = if (vertical) x else y
        along.takeIf { abs(it) >= 8 && abs(across) * 2 < abs(it) }
    }
    if (deltas.size < 2) return SwipeEvidence.UNCERTAIN
    val median = deltas.sorted()[deltas.size / 2]
    if (deltas.any { abs(it - median) > maxOf(4, abs(median) / 4) }) return SwipeEvidence.UNCERTAIN
    return if ((median > 0) == (distance > 0)) SwipeEvidence.MOVED else SwipeEvidence.REVERSED
}
