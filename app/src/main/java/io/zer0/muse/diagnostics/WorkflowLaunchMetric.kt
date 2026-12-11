package io.zer0.muse.diagnostics

import android.os.SystemClock
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

internal object WorkflowLaunchMetric {
    fun track(activity: ComponentActivity, activityStartedAt: Long, code: () -> WorkflowCode) {
        val span = WorkflowTraceRecorder.shared.start(WorkflowKind.STARTUP, WorkflowSource.ACTIVITY_CREATE, activityStartedAt)
        val root = activity.window.decorView
        val listener = object : ViewTreeObserver.OnDrawListener, DefaultLifecycleObserver {
            private var recorded = false

            override fun onDraw() {
                if (recorded) return
                recorded = true
                span.record(WorkflowStage.FIRST_DRAW, code())
                // Draw callbacks cannot unregister themselves while the observer is dispatching.
                root.post { detach() }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                detach()
            }

            private fun detach() {
                root.viewTreeObserver.takeIf(ViewTreeObserver::isAlive)?.removeOnDrawListener(this)
                activity.lifecycle.removeObserver(this)
            }
        }
        root.viewTreeObserver.addOnDrawListener(listener)
        activity.lifecycle.addObserver(listener)
    }

    fun now(): Long = SystemClock.elapsedRealtime()
}
