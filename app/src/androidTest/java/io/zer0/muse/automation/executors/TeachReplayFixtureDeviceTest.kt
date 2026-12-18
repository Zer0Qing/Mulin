package io.zer0.muse.automation.executors

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.data.agentbot.AgentTeachRecorder
import io.zer0.muse.data.agentbot.TeachAppVersion
import io.zer0.muse.data.agentbot.TeachAppVersionReader
import io.zer0.muse.data.agentbot.TeachReplay
import io.zer0.muse.data.agentbot.TeachReplayCheck
import io.zer0.muse.data.agentbot.TeachReplayPlan
import io.zer0.muse.data.agentbot.TeachReplayStop
import io.zer0.muse.data.agentbot.TeachSkillCompiler
import io.zer0.muse.data.agentbot.TeachSkillTrial
import io.zer0.muse.tools.WorkflowJournal
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TeachReplayFixtureDeviceTest {
    @Test
    fun recordedFixtureCanBeEditedCheckedResumedAndReplayedWithoutGuessing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val originalFlags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = originalFlags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        try {
            val pkg = context.packageName
            val activity = TeachReplayFixtureActivity::class.java.name
            val version = checkNotNull(TeachAppVersionReader.installed(context).read(pkg))
            ActivityScenario.launch(TeachReplayFixtureActivity::class.java).use { scenario ->
                val recorder = AgentTeachRecorder()
                recorder.start("device-fixture", "Recorded checklist")
                for ((position, name) in listOf("test_teach_open", "test_teach_finish").withIndex()) {
                    automation.waitForIdle(200, 5_000)
                    val step = capture(automation, pkg, activity, version, position + 1, "$pkg:id/$name")
                    recorder.recordStructuredStep(
                        action = step.action, targetPackage = pkg, targetText = step.targetText,
                        contentDesc = step.contentDescription, actionKind = step.actionKind, appVersion = version,
                        selectorMatchCount = 1, activityName = activity, viewId = step.viewId,
                    )
                    assertEquals(TeachReplayCheck.Ready, checkTarget(automation, activity, step, click = true))
                }
                recorder.recordStep("Personal note")
                scenario.onActivity {
                    assertEquals(1, it.openCount)
                    assertEquals(1, it.finishCount)
                    it.reset()
                    it.missingFinish = true
                }

                runBlocking {
                    val compiler = TeachSkillCompiler()
                    val recorded = compiler.compileDetailed(checkNotNull(recorder.finish()))
                    val edited = checkNotNull(compiler.revise(recorded, "Fixture checklist", setOf(1, 2)))
                    assertEquals(2, edited.steps.size)
                    val journal = WorkflowJournal(File(context.cacheDir, "teach-fixture-${UUID.randomUUID()}"))
                    val plan = checkNotNull(TeachReplayPlan.saved(edited.skill, journal))
                    val replay = TeachReplay(journal) { step, click -> checkTarget(automation, activity, step, click) }

                    automation.waitForIdle(200, 5_000)
                    assertEquals(0, replay.inspectNext(plan).completed)
                    scenario.onActivity { assertEquals(1, it.openCount) }
                    assertEquals(1, replay.advance(plan, 0).completed)
                    automation.waitForIdle(200, 5_000)
                    val paused = replay.advance(plan, 1)
                    assertEquals(TeachReplayStop.CONTROL_MISSING, paused.stop)
                    assertEquals(1, paused.completed)
                    scenario.onActivity {
                        assertEquals(2, it.openCount)
                        assertEquals(1, it.finishCount)
                        it.missingFinish = false
                        it.render()
                    }
                    automation.waitForIdle(200, 5_000)
                    assertTrue(replay.advance(plan, 1).finished)
                    scenario.onActivity {
                        assertEquals(2, it.openCount)
                        assertEquals(2, it.finishCount)
                        it.duplicates = true
                        it.reset()
                    }
                    automation.waitForIdle(200, 5_000)
                    assertEquals(0, replay.restartFinished(plan).completed)
                    assertEquals(TeachReplayStop.CONTROL_AMBIGUOUS, replay.advance(plan, 0).stop)
                    scenario.onActivity { assertEquals(2, it.openCount) }
                }
            }
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
        }
    }

    private fun checkTarget(automation: UiAutomation, activity: String, step: TeachSkillTrial.Step, click: Boolean): TeachReplayCheck =
        TeachReplayTarget.check(
            step,
            click,
            { automation.rootInActiveWindow },
            { _, _ -> activity },
            { true },
        )

    private fun capture(
        automation: UiAutomation,
        pkg: String,
        activity: String,
        version: TeachAppVersion,
        index: Int,
        id: String,
    ): TeachSkillTrial.Step {
        val root = checkNotNull(automation.rootInActiveWindow)
        try {
            assertEquals(pkg, root.packageName.toString())
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            try {
                val node = nodes.single()
                val text = node.text?.toString().orEmpty()
                return TeachSkillTrial.Step(
                    index, text, "click", pkg, false, version, 1,
                    activityName = activity, viewId = id, targetText = text,
                )
            } finally {
                nodes.forEach { it.recycle() }
            }
        } finally {
            root.recycle()
        }
    }
}
