package io.zer0.muse.automation.executors

import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.TeachReplay
import io.zer0.muse.data.agentbot.TeachReplayPlan
import io.zer0.muse.data.agentbot.TeachReplayProgress
import io.zer0.muse.data.agentbot.TeachReplayStop
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal class TeachReplayOverlay(
    private val service: MuseAccessibilityService,
    private val plan: TeachReplayPlan,
    journal: WorkflowJournal,
    private val onClose: () -> Unit,
) {
    private val replay = TeachReplay(journal, service::checkTeachReplay)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + GlobalCoroutineExceptionHandler)
    private val window = service.getSystemService(WindowManager::class.java)
    private val theme = android.view.ContextThemeWrapper(service, android.R.style.Theme_Material_Light)
    private val progressText = TextView(theme)
    private val next = Button(theme).apply { isEnabled = false }
    private val takeOver = Button(theme).apply {
        setText(R.string.teach_replay_take_over)
        setOnClickListener { close() }
    }
    private val panel = LinearLayout(theme).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(android.R.drawable.dialog_holo_light_frame)
        addView(progressText)
        addView(
            LinearLayout(theme).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(next)
                addView(takeOver)
            },
        )
    }
    private var attached = false

    fun show(): Boolean {
        val manager = window ?: return false
        val width = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.currentWindowMetrics.bounds.width()
        } else {
            service.resources.displayMetrics.widthPixels
        }
        val maxWidth = (300 * service.resources.displayMetrics.density).toInt()
        val params = WindowManager.LayoutParams(
            minOf(width, maxWidth),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.END }
        val added = resultOf { manager.addView(panel, params) }
            .onError { _, cause -> Logger.w(TAG, "Could not show replay controls", cause) }
        if (added.isError) {
            scope.cancel()
            return false
        }
        attached = true
        update { replay.inspectNext(plan) }
        return true
    }

    fun close() {
        if (!attached) return
        attached = false
        scope.cancel()
        resultOf { window?.removeView(panel) }
            .onError { _, cause -> Logger.w(TAG, "Could not remove replay controls", cause) }
        onClose()
    }

    private fun update(action: suspend () -> TeachReplayProgress) {
        next.isEnabled = false
        scope.launch {
            val result = resultOf { action() }
            result.onSuccess(::render).onError { _, cause ->
                Logger.w(TAG, "Could not update replay progress", cause)
                progressText.setText(R.string.teach_replay_journal)
                next.isEnabled = false
            }
        }
    }

    private fun render(progress: TeachReplayProgress) {
        if (!attached) return
        val detail = when {
            progress.stop != null -> service.getString(progress.stop.labelResource())
            progress.finished -> service.getString(R.string.teach_replay_complete)
            else -> {
                val step = plan.steps[progress.completed]
                listOf(step.action, step.targetText.ifBlank { step.contentDescription.ifBlank { step.viewId } })
                    .filter(String::isNotBlank).distinct().joinToString(" · ")
            }
        }
        progressText.text = service.getString(R.string.teach_replay_progress, progress.completed, progress.total, detail)
        val action = when {
            progress.needsReview -> R.string.teach_replay_acknowledge
            progress.finished -> R.string.teach_replay_restart
            else -> R.string.teach_replay_next
        }
        next.setText(action)
        next.isEnabled = progress.stop != TeachReplayStop.JOURNAL
        next.setOnClickListener {
            update {
                if (progress.finished) {
                    replay.restartFinished(plan)
                } else if (progress.needsReview) {
                    val updated = replay.acknowledge(
                        plan,
                        progress.completed,
                        manualConfirmed = progress.stop == TeachReplayStop.MANUAL_STEP,
                    )
                    if (updated.stop == null && !updated.finished) replay.inspectNext(plan) else updated
                } else {
                    val updated = replay.advance(plan, progress.completed)
                    if (updated.stop == null && !updated.finished) replay.inspectNext(plan) else updated
                }
            }
        }
    }

    private companion object {
        const val TAG = "TeachReplayOverlay"
    }
}

@StringRes
private fun TeachReplayStop.labelResource(): Int = when (this) {
    TeachReplayStop.SERVICE -> R.string.teach_replay_access_required
    TeachReplayStop.RECORDING -> R.string.teach_replay_recording
    TeachReplayStop.TARGET_APP -> R.string.teach_replay_target_app
    TeachReplayStop.PAGE_CHANGED -> R.string.teach_replay_page_changed
    TeachReplayStop.VERSION_CHANGED -> R.string.agent_hub_teach_trial_version_changed
    TeachReplayStop.CONTROL_MISSING -> R.string.agent_hub_teach_trial_missing
    TeachReplayStop.CONTROL_AMBIGUOUS -> R.string.agent_hub_teach_trial_ambiguous
    TeachReplayStop.CONTROL_CHANGED -> R.string.teach_replay_control_changed
    TeachReplayStop.MANUAL_STEP -> R.string.teach_replay_manual
    TeachReplayStop.RESULT_UNKNOWN -> R.string.teach_replay_unknown
    TeachReplayStop.JOURNAL -> R.string.teach_replay_journal
}
