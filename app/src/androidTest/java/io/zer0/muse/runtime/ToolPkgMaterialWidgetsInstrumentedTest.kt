package io.zer0.muse.runtime

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.ui.plugin.LocalToolPkgPrivateMaterial
import io.zer0.muse.ui.plugin.ToolPkgView
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolPkgMaterialWidgetsInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private data class Event(val source: String?, val value: JsonElement, val close: Boolean = false)
    private val events = mutableListOf<Event>()

    private fun show(tree: String, enabled: androidx.compose.runtime.State<Boolean> = mutableStateOf(true)) {
        val node = Json.decodeFromString<JsonObject>(tree)
        compose.setContent {
            MuseTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Text("Host heading")
                    ToolPkgView(node, enabled.value) { source, value, close -> events.add(Event(source, value, close)) }
                }
            }
        }
    }

    @Test fun attachedMenuAndDismissReturnDistinctEventsAndLeaveHostHeadingVisible() {
        show("""
            {"type":"Column","children":[
              {"type":"DropdownMenu","expanded":true,"onDismiss":"0.0:widget-DropdownMenu-dismiss","children":[
                {"type":"DropdownMenuItem","selected":true,"onClick":"0.0.0:widget-DropdownMenuItem-click","slots":{"text":[{"type":"Text","text":"Alpha"}]}},
                {"type":"DropdownMenuItem","selected":false,"onClick":"0.0.1:widget-DropdownMenuItem-click","text":"Beta"},
                {"type":"DropdownMenuItem","text":"Unavailable option","enabled":false}
              ]}
            ]}
        """.trimIndent())
        compose.onNodeWithText("Host heading").assertIsDisplayed()
        compose.onNodeWithText("Alpha").assertIsSelected()
        compose.onNodeWithText("Unavailable option").assertIsNotEnabled()
        compose.onNodeWithText("Beta").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.common_close)).performClick()
        compose.runOnIdle {
            assertEquals(listOf(
                Event("0.0.1:widget-DropdownMenuItem-click", JsonNull),
                Event("0.0:widget-DropdownMenu-dismiss", JsonNull),
            ), events)
        }
    }

    @Test fun tabBadgesAndProgressAreVisibleAndDisabledAncestorStopsInput() {
        val enabled = mutableStateOf(true)
        show("""
            {"type":"Column","children":[
              {"type":"BadgedBox","children":[{"type":"Text","text":"Inbox"}],"slots":{"badge":[{"type":"Badge","children":[{"type":"Text","text":"3"}]}]}},
              {"type":"PrimaryTabRow","selectedTabIndex":0,"slots":{"tabs":[
                {"type":"Tab","onClick":"0.1.s0.0:widget-Tab-click","children":[{"type":"Text","text":"Overview"}]},
                {"type":"LeadingIconTab","onClick":"0.1.s0.1:widget-LeadingIconTab-click","slots":{"text":[{"type":"Text","text":"Details"}],"icon":[{"type":"Icon","name":"check"}]}}
              ]}},
              {"type":"LinearProgressIndicator","progress":0.45}
            ]}
        """.trimIndent(), enabled)
        compose.onNodeWithText("Inbox").assertIsDisplayed()
        compose.onNodeWithText("3").assertIsDisplayed()
        compose.onNodeWithText("Overview").assertIsSelected()
        compose.onNodeWithText("Details").performClick()
        compose.onNode(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.45f, 0f..1f),
        )).assertIsDisplayed()
        compose.runOnIdle { enabled.value = false }
        compose.onNodeWithText("Details").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf(Event("0.1.s0.1:widget-LeadingIconTab-click", JsonNull)), events) }
    }

    @Test fun radioLabelSharesTheSelectableRowAndAcceptsTouch() {
        val enabled = mutableStateOf(true)
        show("""
            {"type":"Column","children":[
              {"type":"RadioButton","label":"First option","selected":true,"onClick":"first-click","onChange":"first-change"},
              {"type":"RadioButton","label":"Second option","onChange":"second-change"}
            ]}
        """.trimIndent(), enabled)
        val radioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        compose.onNode(radioRole and hasText("First option") and hasClickAction()).assertIsSelected()
        compose.onNode(radioRole and hasText("Second option") and hasClickAction()).assertIsDisplayed()
        compose.onNodeWithText("Second option", useUnmergedTree = true).performTouchInput { click() }
        compose.onNodeWithText("First option", useUnmergedTree = true).performTouchInput { click() }
        compose.runOnIdle { enabled.value = false }
        compose.onNode(radioRole and hasText("Second option")).assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(listOf(Event("second-change", JsonPrimitive(true)), Event("first-click", JsonNull)), events)
        }
    }

    @Test fun filterChipRendersItsNestedLabelAndKeepsItsClickEvent() {
        show("""
            {"type":"Column","children":[
              {"type":"FilterChip","selected":true,"onClick":"filter-click","slots":{"label":[
                {"type":"Row","children":[{"type":"Text","text":"Nested filter label"}]}
              ]}},
              {"type":"FilterChip","label":"Plain filter label","onClick":"plain-click"}
            ]}
        """.trimIndent())
        compose.onNodeWithText("Nested filter label").assertIsDisplayed().assertIsOn().performClick()
        compose.onNodeWithText("Plain filter label").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(Event("filter-click", JsonNull), Event("plain-click", JsonNull)), events) }
    }

    @Test fun textIsSubmittedExplicitlyAndConfirmationUsesItsOwnAction() {
        show("""
            {"type":"Column","children":[
              {"type":"TextField","value":"Original","onChange":"0.0:widget-TextField-change","slots":{"supportingText":[{"type":"Text","text":"Display name"}]}},
              {"type":"AlertDialog","slots":{
                "title":[{"type":"Text","text":"Review changes"}],
                "confirmButton":[{"type":"Button","text":"Keep changes","onClick":"0.1.s3.0:widget-Button-click"}]
              }}
            ]}
        """.trimIndent())
        compose.onNodeWithText("Display name").assertIsDisplayed()
        compose.onNodeWithText("Original").performTextReplacement("New value")
        compose.runOnIdle { assertEquals(emptyList<Event>(), events) }
        compose.onNodeWithText(compose.activity.getString(R.string.common_save)).performScrollTo().performClick()
        compose.onNodeWithText("Review changes").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Keep changes").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(
                Event("0.0:widget-TextField-change", JsonPrimitive("New value")),
                Event("0.1.s3.0:widget-Button-click", JsonNull),
            ), events)
        }
    }

    @Test fun pickerConfirmationUsesUtcDayAndStructuredClockValue() {
        show("""
            {"type":"Column","children":[
              {"type":"DatePicker","onChange":"0.0:widget-DatePicker-change","initialSelectedDateMillis":0,"confirmText":"Use date"},
              {"type":"TimePicker","onChange":"0.1:widget-TimePicker-change","initialHour":8,"initialMinute":15,"is24Hour":true,"confirmText":"Use time"}
            ]}
        """.trimIndent())
        compose.onNodeWithText("Use date").performScrollTo().performClick()
        compose.onNodeWithText("Use time").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(
                Event("0.0:widget-DatePicker-change", JsonPrimitive(0L)),
                Event("0.1:widget-TimePicker-change", buildJsonObject { put("hour", 8); put("minute", 15) }),
            ), events)
        }
    }

    @Test fun privateWidgetCannotPublishMenuControlsInSystemOverlay() {
        val node = Json.decodeFromString<JsonObject>("""
            {"type":"DropdownMenu","expanded":true,"privateUiOnly":true,"children":[
              {"type":"DropdownMenuItem","text":"Private option","onClick":"0.0:widget-DropdownMenuItem-click"}
            ]}
        """.trimIndent())
        val unavailable = compose.activity.getString(R.string.toolpkg_component_unavailable, "DropdownMenu")
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalToolPkgPrivateMaterial provides false) {
                    ToolPkgView(node, true) { source, value, close -> events.add(Event(source, value, close)) }
                }
            }
        }
        compose.onNodeWithText(unavailable).assertIsDisplayed()
        compose.onNodeWithText("Private option").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<Event>(), events) }
    }
}
