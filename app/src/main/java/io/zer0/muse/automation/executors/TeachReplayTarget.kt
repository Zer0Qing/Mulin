package io.zer0.muse.automation.executors

import android.view.accessibility.AccessibilityNodeInfo
import io.zer0.common.Logger
import io.zer0.muse.data.agentbot.TeachReplayCheck
import io.zer0.muse.data.agentbot.TeachReplayStop
import io.zer0.muse.data.agentbot.TeachSkillCompiler
import io.zer0.muse.data.agentbot.TeachSkillTrial

internal object TeachReplayTarget {
    fun check(
        step: TeachSkillTrial.Step,
        click: Boolean,
        readRoot: () -> AccessibilityNodeInfo?,
        activity: (windowId: Int, pkg: String) -> String,
        mayClick: () -> Boolean,
    ): TeachReplayCheck {
        val root = readRoot() ?: return TeachReplayCheck.Stopped(TeachReplayStop.TARGET_APP)
        return try {
            if (root.packageName?.toString() != step.targetPackage) return TeachReplayCheck.Stopped(TeachReplayStop.TARGET_APP)
            if (activity(root.windowId, step.targetPackage) != step.activityName) {
                return TeachReplayCheck.Stopped(TeachReplayStop.PAGE_CHANGED)
            }
            when (step.actionKind) {
                "window_changed" -> if (click) TeachReplayCheck.Stopped(TeachReplayStop.MANUAL_STEP) else TeachReplayCheck.Ready
                "click" -> checkControl(root, step, click, readRoot, activity, mayClick)
                else -> TeachReplayCheck.Stopped(TeachReplayStop.MANUAL_STEP)
            }
        } catch (error: RuntimeException) {
            Logger.w("TeachReplayTarget", "Could not check the current replay target", error)
            TeachReplayCheck.Stopped(if (click) TeachReplayStop.RESULT_UNKNOWN else TeachReplayStop.CONTROL_CHANGED)
        } finally {
            root.recycle()
        }
    }

    private fun checkControl(
        root: AccessibilityNodeInfo,
        step: TeachSkillTrial.Step,
        click: Boolean,
        readRoot: () -> AccessibilityNodeInfo?,
        activity: (Int, String) -> String,
        mayClick: () -> Boolean,
    ): TeachReplayCheck {
        val candidates = root.findAccessibilityNodeInfosByViewId(step.viewId)
        try {
            val visible = candidates.filter { it.isVisibleToUser }
            if (visible.isEmpty()) return TeachReplayCheck.Stopped(TeachReplayStop.CONTROL_MISSING)
            if (visible.size != 1) return TeachReplayCheck.Stopped(TeachReplayStop.CONTROL_AMBIGUOUS)
            val node = visible.single()
            if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled || !node.isClickable ||
                node.isEditable || node.isPassword || node.packageName?.toString() != step.targetPackage ||
                node.windowId != root.windowId || node.viewIdResourceName != step.viewId ||
                step.targetText.isNotBlank() && node.text?.toString()?.trim() != step.targetText ||
                step.contentDescription.isNotBlank() && node.contentDescription?.toString()?.trim() != step.contentDescription
            ) {
                return TeachReplayCheck.Stopped(TeachReplayStop.CONTROL_CHANGED)
            }
            val caption = "${node.text?.toString().orEmpty()} ${node.contentDescription?.toString().orEmpty()}"
            if (TeachSkillCompiler.classifyRisk(caption, step.targetPackage) != null) {
                return TeachReplayCheck.Stopped(TeachReplayStop.MANUAL_STEP)
            }
            if (!click) return TeachReplayCheck.Ready
            val current = readRoot() ?: return TeachReplayCheck.Stopped(TeachReplayStop.PAGE_CHANGED)
            try {
                if (current.windowId != root.windowId || current.packageName?.toString() != step.targetPackage ||
                    activity(current.windowId, step.targetPackage) != step.activityName || !mayClick()
                ) {
                    return TeachReplayCheck.Stopped(TeachReplayStop.PAGE_CHANGED)
                }
                return if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    TeachReplayCheck.Ready
                } else {
                    TeachReplayCheck.Stopped(TeachReplayStop.RESULT_UNKNOWN)
                }
            } finally {
                current.recycle()
            }
        } finally {
            candidates.forEach { it.recycle() }
        }
    }
}
