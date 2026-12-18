package io.zer0.muse.ui.plugin

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
class ToolPkgDisclosureComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun nestedActionsLeaveCompositionBeforeTheAccordionFinishesClosing() {
        val accordion = Json.decodeFromString<JsonObject>(
            """
            {
              "type": "Accordion",
              "label": "Extension controls",
              "onChange": "toggle",
              "children": [{"type": "Button", "text": "Run fixture", "onClick": "run"}]
            }
            """.trimIndent(),
        )
        var expanded by mutableStateOf(false)
        var clicks = 0
        compose.setContent {
            MaterialTheme {
                MuseMotion.WithAnimatorScale(1f) {
                    val node = JsonObject(accordion + ("expanded" to JsonPrimitive(expanded)))
                    ToolPkgView(node, true) { action, value, _ ->
                        when (action) {
                            "toggle" -> expanded = value == JsonPrimitive(true)
                            "run" -> clicks++
                            else -> error("Unexpected fixture action: $action")
                        }
                    }
                }
            }
        }

        val open = compose.onNodeWithText(compose.activity.getString(R.string.common_expand))
        val close = compose.onNodeWithText(compose.activity.getString(R.string.common_collapse))
        val run = compose.onNodeWithText("Run fixture")
        run.assertDoesNotExist()
        open.performClick()
        run.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, clicks) }

        compose.mainClock.autoAdvance = false
        try {
            close.performClick()
            compose.mainClock.advanceTimeBy(32)
            run.assertDoesNotExist()
            open.assertIsDisplayed().performClick()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        run.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(2, clicks) }
    }
}
