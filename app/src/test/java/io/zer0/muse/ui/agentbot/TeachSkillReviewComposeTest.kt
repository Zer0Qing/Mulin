package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.TeachAppVersionReader
import io.zer0.muse.data.agentbot.TeachSkillCompiler
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_CARD_TAG
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TeachSkillReviewComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun accessibleStepKeepsTheTrialWarningVisibleWithTechnicalDetailsCollapsed() {
        val packageName = compose.activity.packageName
        val installed = checkNotNull(TeachAppVersionReader.installed(compose.activity).read(packageName))
        val recorded = installed.copy(code = installed.code + 1, name = "Recorded fixture")
        val step = TeachSkillCompiler.CompiledStep(
            index = 1, action = "Select a draft", targetApp = packageName, targetPackage = packageName,
            targetText = "Daily summary", actionKind = "click", resourceIdHint = "fixture_draft_chip",
            appVersion = recorded, selectorMatchCount = 1,
        )
        val approvalStep = TeachSkillCompiler.CompiledStep(2, "Send the draft", "Messages", riskReason = "Send")
        var saved: Pair<String, Set<Int>>? = null
        compose.setContent {
            MaterialTheme {
                TeachSkillReviewDialog(fixture(step, approvalStep), onDismiss = {}) { title, selection ->
                    saved = title to selection
                }
            }
        }

        val stepRow = compose.onNode(
            hasText(compose.activity.getString(R.string.agent_hub_teach_trial_step, step.index, step.action)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
        )
        val details = node(R.string.agent_hub_teach_review_step_details)
        val detailsState = { id: Int ->
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, compose.activity.getString(id))
        }
        val rawId = compose.onNodeWithText("fixture_draft_chip", substring = true)
        val rawPackage = compose.onNodeWithText(packageName, substring = true)
        val version = compose.onNodeWithText(compose.activity.getString(R.string.agent_hub_teach_trial_recorded_version, recorded.label))
        stepRow.assertIsOn()
        stepRow.assert(SemanticsMatcher("includes the exact recorded target text") { node ->
            node.config[SemanticsProperties.Text].any { it.text.lineSequence().contains(step.targetText) }
        })
        node(R.string.agent_hub_teach_review_confirmation).performScrollTo().assertIsDisplayed()
        node(R.string.teach_replay_start).assertDoesNotExist()
        node(R.string.agent_hub_teach_trial_scope).assertExists()
        details.assert(detailsState(R.string.bot_details_collapsed))
        rawId.assertDoesNotExist()
        rawPackage.assertDoesNotExist()
        version.assertDoesNotExist()

        node(R.string.agent_hub_teach_trial_run).performScrollTo().performClick()
        val versionWarning = compose.activity.getString(R.string.agent_hub_teach_trial_version_changed)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(versionWarning)).fetchSemanticsNodes().isNotEmpty() }
        node(R.string.agent_hub_teach_trial_version_changed).performScrollTo().assertIsDisplayed()
        rawId.assertDoesNotExist()

        details.performScrollTo().performClick()
        details.assert(detailsState(R.string.bot_details_expanded))
        rawId.performScrollTo().assertIsDisplayed()
        rawPackage.assertExists()
        version.assertExists()
        stepRow.assertIsOn()
        details.performScrollTo().performClick()
        rawId.assertDoesNotExist()

        stepRow.performScrollTo().performClick().assertIsOff()
        node(R.string.agent_hub_teach_trial_version_changed).assertDoesNotExist()
        node(R.string.agent_hub_teach_review_save).performClick()
        compose.runOnIdle { assertEquals("Review fixture" to setOf(2), saved) }
    }

    @Test
    fun saveFailureCanRetryScopeChangeBlocksSavingAndDiscardStillNeedsConfirmation() {
        val step = TeachSkillCompiler.CompiledStep(1, "Confirm the draft", "Notes")
        val review = mutableStateOf(fixture(step))
        var saves = 0
        var discards = 0
        compose.setContent {
            MaterialTheme {
                TeachSkillReviewDialog(review.value, onDismiss = { discards++ }) { _, _ ->
                    saves++
                    review.value = review.value.copy(error = R.string.agent_hub_teach_review_failed)
                }
            }
        }
        val save = node(R.string.agent_hub_teach_review_save)
        save.performClick()
        node(R.string.agent_hub_teach_review_failed).performScrollTo().assertIsDisplayed()
        save.assertIsEnabled().performClick()
        compose.runOnIdle { review.value = review.value.copy(error = R.string.agent_hub_teach_scope_changed) }
        node(R.string.agent_hub_teach_scope_changed).performScrollTo().assertIsDisplayed()
        save.assertIsNotEnabled()

        node(R.string.settings_unsaved_discard).performClick()
        node(R.string.settings_unsaved_changes_title).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, discards) }
        val confirmationCard = hasTestTag(MUSE_DIALOG_CARD_TAG) and hasAnyDescendant(
            hasText(compose.activity.getString(R.string.settings_unsaved_changes_title)),
        )
        compose.onNode(
            hasText(compose.activity.getString(R.string.settings_unsaved_discard)) and hasAnyAncestor(confirmationCard),
        ).performClick()
        compose.runOnIdle {
            assertEquals(2, saves)
            assertEquals(1, discards)
        }
    }

    private fun node(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

    private fun fixture(vararg steps: TeachSkillCompiler.CompiledStep) = TeachSkillReview(
        target = TeachRecordingTarget(ReplyPreferenceScope("assistant", "session", "space", 0, 0), "Writer", "Work"),
        compiled = TeachSkillCompiler.CompiledSkill(
            skill = SkillEntity("fixture", "Review fixture", ""),
            title = "Review fixture",
            summary = "",
            executionPrompt = "",
            steps = steps.toList(),
            confirmationPoints = emptyList(),
        ),
    )
}
