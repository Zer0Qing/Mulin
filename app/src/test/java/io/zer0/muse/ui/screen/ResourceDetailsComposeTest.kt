package io.zer0.muse.ui.screen

import android.app.Application
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.R
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.theme.MuseMotion
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS-w320dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResourceDetailsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun toolParametersFollowRapidDisclosureChanges() {
        showParameters(scale = 1f)
        val header = compose.onNodeWithText(label(R.string.tools_detail_technical_details))
        val body = compose.onNodeWithText("Fiscal year")
        val id = compose.onNodeWithText("invoice_lookup")
        val copy = compose.onNodeWithContentDescription(label(R.string.tools_detail_copy_id))
        body.assertDoesNotExist()
        id.assertDoesNotExist()
        copy.assertDoesNotExist()

        compose.mainClock.autoAdvance = false
        try {
            header.performClick()
            compose.mainClock.advanceTimeBy(48)
            header.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse)).performClick()
            compose.mainClock.advanceTimeBy(32)
            copy.assertDoesNotExist()
            header.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).performClick()
        } finally {
            compose.mainClock.autoAdvance = true
        }

        body.assertIsDisplayed()
        compose.onNodeWithText("integer").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.tools_param_required)).assertIsDisplayed()
        id.assertIsDisplayed()
        copy.assertIsDisplayed().performClick()
        compose.runOnIdle {
            val clipboard = requireNotNull(compose.activity.getSystemService(ClipboardManager::class.java))
            assertEquals("invoice_lookup", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        }

        header.performClick()
        body.assertDoesNotExist()
        id.assertDoesNotExist()
        copy.assertDoesNotExist()
    }

    @Test
    fun reducedMotionChangesParameterVisibilityDirectly() {
        showParameters(scale = 0f)
        val header = compose.onNodeWithText(label(R.string.tools_detail_technical_details))
        val body = compose.onNodeWithText("Fiscal year")
        header.performClick()
        body.assertIsDisplayed()
        header.performClick()
        body.assertDoesNotExist()
    }

    private fun showParameters(scale: Float) {
        val tool = ToolRegistry.ToolDef(
            name = "invoice_lookup",
            description = "Find a ledger entry",
            parameters = mapOf("year" to "Fiscal year"),
            required = setOf("year"),
            parameterTypes = mapOf("year" to "integer"),
            riskLevel = ToolRiskLevel.SAFE,
        )
        compose.setContent {
            MaterialTheme {
                MuseMotion.WithAnimatorScale(scale) {
                    ToolTechnicalDetails(tool.catalogEntry(compose.activity.resources, emptyMap()))
                }
            }
        }
    }

    private fun label(id: Int) = compose.activity.getString(id)
}
