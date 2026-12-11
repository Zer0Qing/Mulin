package io.zer0.muse.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.zer0.muse.mcp.McpTransportType
import io.zer0.muse.ui.settings.McpTransportSelector
import io.zer0.muse.ui.settings.label
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class McpTransportSelectorWiringTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `narrow large text selection displays each transport label and saves the choice`() {
        val selected = mutableStateOf(McpTransportType.STREAMABLE_HTTP)
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                    Column(Modifier.width(240.dp)) {
                        McpTransportSelector(selected = selected.value, onSelect = { selected.value = it })
                    }
                }
            }
        }

        control(McpTransportType.STREAMABLE_HTTP).assertIsDisplayed().performClick()
        option(McpTransportType.STREAMABLE_HTTP).assertIsSelected()
        McpTransportType.entries.forEach { type ->
            option(type).assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNode(
                hasText(label(type)) and hasAnyAncestor(isDialog()),
                useUnmergedTree = true,
            )
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
            val layout = layouts.single()
            val lastLine = layout.lineCount - 1
            // The paragraph retains the available width even when the measured text node shrinks to its glyphs.
            assertFalse("${label(type)} is clipped vertically", layout.didOverflowHeight)
            assertEquals(label(type).length, layout.getLineEnd(lastLine, visibleEnd = true))
            repeat(layout.lineCount) { line ->
                assertFalse("${label(type)} is ellipsized", layout.isLineEllipsized(line))
                assertTrue(
                    "${label(type)} extends beyond the measured width of ${layout.size.width}px",
                    layout.getLineLeft(line) >= -1f && layout.getLineRight(line) <= layout.size.width + 1f,
                )
            }
        }
        option(McpTransportType.STDIO).performClick()
        compose.runOnIdle { assertEquals(McpTransportType.STDIO, selected.value) }
        control(McpTransportType.STDIO).assertIsDisplayed().performClick()
        option(McpTransportType.STDIO).assertIsSelected()
        option(McpTransportType.SSE).performClick()
        compose.runOnIdle { assertEquals(McpTransportType.SSE, selected.value) }
        control(McpTransportType.SSE).assertIsDisplayed()
    }

    private fun control(type: McpTransportType) = compose.onNodeWithText(label(type))

    private fun option(type: McpTransportType) =
        compose.onNode(hasText(label(type)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))

    private fun label(type: McpTransportType) = compose.activity.getString(type.label())
}
