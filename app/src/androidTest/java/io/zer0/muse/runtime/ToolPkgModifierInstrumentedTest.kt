package io.zer0.muse.runtime

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.ui.plugin.ToolPkgView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ToolPkgModifierInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun node(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
    private val DpRect.width get() = right - left
    private val DpRect.height get() = bottom - top

    @Test fun orderedModifiersAndAbsoluteCoordinatesProduceDifferentSizes() {
        val tree = node(
            """{"type":"Column","spacing":0,"children":[
                {"type":"Text","text":"Size first","modifierOps":[{"name":"size","args":[100,40]},{"name":"padding","args":[5]}]},
                {"type":"Text","text":"Padding first","modifierOps":[{"name":"padding","args":[5]},{"name":"size","args":[100,40]}]},
                {"type":"Text","text":"Fraction","modifierOps":[{"name":"fillMaxWidth","args":[0.5]},{"name":"height","args":[32]}]},
                {"type":"Text","text":"Offset","modifierOps":[{"name":"offset","args":[{"x":17}]},{"name":"size","args":[80,32]}]}
            ]}""",
        )
        compose.setContent {
            MaterialTheme {
                ToolPkgView(tree, true, parent = Modifier.size(200.dp, 180.dp).testTag("viewport")) { _, _, _ -> }
            }
        }
        val viewport = compose.onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        val sizeFirst = compose.onNodeWithText("Size first").getUnclippedBoundsInRoot()
        val paddingFirst = compose.onNodeWithText("Padding first").getUnclippedBoundsInRoot()
        val fraction = compose.onNodeWithText("Fraction").getUnclippedBoundsInRoot()
        val offset = compose.onNodeWithText("Offset").getUnclippedBoundsInRoot()
        assertEquals(40f, (paddingFirst.top - sizeFirst.top).value, 1f)
        assertEquals(90f, (fraction.top - viewport.top).value, 1f)
        assertEquals(100f, fraction.width.value, 1f)
        assertEquals(17f, (offset.left - fraction.left).value, 1f)
    }

    @Test fun onlyTheActualRowColumnAndBoxParentsInterpretScopedOperations() {
        val tree = node(
            """{"type":"Column","spacing":0,"modifierOps":[{"name":"size","args":[180,180]}],"children":[
                {"type":"Row","spacing":0,"modifierOps":[{"name":"size","args":[180,60]}],"children":[
                    {"type":"Text","text":"Row start","modifierOps":[{"name":"weight","args":[1]},{"name":"align","args":["top"]},{"name":"height","args":[24]}]},
                    {"type":"Text","text":"Row bottom","modifierOps":[{"name":"weight","args":[2]},{"name":"align","args":["bottom"]},{"name":"height","args":[24]}]}
                ]},
                {"type":"Text","text":"Column end","modifierOps":[{"name":"weight","args":[1,false]},{"name":"align","args":["end"]},{"name":"size","args":[80,30]}]},
                {"type":"Box","modifierOps":[{"name":"size","args":[90,60]}],"children":[
                    {"type":"Text","text":"Box end","modifierOps":[{"name":"size","args":[50,24]},{"name":"align","args":["endBottom"]}]},
                    {"type":"Text","text":"Match","modifierOps":[{"name":"matchParentSize"}]}
                ]}
            ]}""",
        )
        compose.setContent { MaterialTheme { ToolPkgView(tree, true) { _, _, _ -> } } }
        val start = compose.onNodeWithText("Row start").getUnclippedBoundsInRoot()
        val bottom = compose.onNodeWithText("Row bottom").getUnclippedBoundsInRoot()
        val end = compose.onNodeWithText("Column end").getUnclippedBoundsInRoot()
        val box = compose.onNodeWithText("Box end").getUnclippedBoundsInRoot()
        val match = compose.onNodeWithText("Match").getUnclippedBoundsInRoot()
        assertEquals(60f, start.width.value, 1f)
        assertEquals(120f, bottom.width.value, 1f)
        assertEquals(36f, (bottom.top - start.top).value, 1f)
        assertEquals(30f, end.height.value, 1f)
        assertEquals(100f, (end.left - start.left).value, 1f)
        assertEquals(40f, (box.left - match.left).value, 1f)
        assertEquals(36f, (box.top - match.top).value, 1f)
        assertEquals(90f, match.width.value, 1f)
        assertEquals(60f, match.height.value, 1f)
    }

    @Test fun gradientBorderAndCircleClipKeepTheDrawableInsideTheNode() {
        val tree = node(
            """{"type":"Spacer","modifierOps":[
                {"name":"size","args":[64]},
                {"name":"clip","args":[{"type":"circle"}]},
                {"name":"border","args":[4,"#FFFFFF"]},
                {"name":"background","args":[{"type":"verticalGradient","colors":["#FF0000","#0000FF"]}]}
            ]}""",
        )
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(64.dp).background(Color.Black).testTag("paint")) {
                    ToolPkgView(tree, true) { _, _, _ -> }
                }
            }
        }
        val image = compose.onNodeWithTag("paint").captureToImage().toPixelMap()
        val x = image.width / 2
        assertEquals(Color.Black, image[0, 0])
        assertTrue(image[x, image.height / 32].red > 0.9f && image[x, image.height / 32].green > 0.9f)
        val upper = image[x, image.height / 4]
        val lower = image[x, image.height * 3 / 4]
        assertTrue(upper.red > upper.blue)
        assertTrue(lower.blue > lower.red)
    }

    @Test fun rtlResolvesRelativeOffsetAndPhysicalAlignmentIndependently() {
        val tree = node(
            """{"type":"Column","spacing":0,"modifierOps":[{"name":"size","args":[180,96]}],"children":[
                {"type":"Text","text":"Relative","modifierOps":[{"name":"align","args":["start"]},
                    {"name":"offset","args":[13]},{"name":"widthIn","args":[{"minWidth":51,"maxWidth":51}]},{"name":"height","args":[30]}]},
                {"type":"Text","text":"Physical","modifierOps":[{"name":"align","args":["left"]},
                    {"name":"size","args":[51,30]}]},
                {"type":"Text","text":"Capped","modifierOps":[{"name":"width","args":[60]},
                    {"name":"wrapContentWidth","args":[{"align":"right","unbounded":true}]},{"name":"requiredSize","args":[100,30]}]}
            ]}""",
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    ToolPkgView(tree, true, parent = Modifier.size(180.dp, 96.dp).testTag("rtl")) { _, _, _ -> }
                }
            }
        }
        val viewport = compose.onNodeWithTag("rtl").getUnclippedBoundsInRoot()
        val logical = compose.onNodeWithText("Relative").getUnclippedBoundsInRoot()
        val physical = compose.onNodeWithText("Physical").getUnclippedBoundsInRoot()
        val overflow = compose.onNodeWithText("Capped").getUnclippedBoundsInRoot()
        assertEquals(13f, (viewport.right - logical.right).value, 1f)
        assertEquals(0f, (physical.left - viewport.left).value, 1f)
        assertEquals(100f, overflow.width.value, 1f)
        assertEquals(0f, (viewport.right - overflow.right).value, 1f)
    }

    @Test fun theGuestCannotPaintOrTapOutsideItsViewportOrActivateATransparentChild() {
        val toolClicks = AtomicInteger()
        val hostClicks = AtomicInteger()
        val tree = node(
            """{"type":"Box","modifierOps":[{"name":"size","args":[80,68]}],"children":[
                {"type":"Text","text":"Visible","modifierOps":[{"name":"size","args":[64,32]},{"name":"clickable","args":["0.0:modifier-click-1"]}]},
                {"type":"Text","text":"Hidden","modifierOps":[{"name":"offset","args":[0,32]},
                    {"name":"size","args":[72,35]},{"name":"alpha","args":[0]},{"name":"clickable","args":["0.1:modifier-click-3"]}]},
                {"type":"Text","text":"Overflow","modifierOps":[{"name":"zIndex","args":[8]},{"name":"offset","args":[104,0]},
                    {"name":"requiredSize","args":[120,68]},{"name":"background","args":["#FF0000"]},
                    {"name":"clickable","args":["0.2:modifier-click-4"]}]}
            ]}""",
        )
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(180.dp, 68.dp).background(Color.White).testTag("host")) {
                    Box(
                        Modifier.align(Alignment.CenterEnd).size(80.dp, 68.dp).background(Color.Blue)
                            .testTag("approval").clickable { hostClicks.incrementAndGet() },
                    )
                    ToolPkgView(tree, true, parent = Modifier.size(80.dp, 68.dp)) { _, _, _ -> toolClicks.incrementAndGet() }
                }
            }
        }
        val host = compose.onNodeWithTag("host").captureToImage().toPixelMap()
        assertEquals(Color.Blue, host[host.width * 3 / 4, host.height / 2])
        compose.onNodeWithTag("approval").performTouchInput { click() }
        assertEquals(1, hostClicks.get())
        assertEquals(0, toolClicks.get())
        compose.onNodeWithText("Hidden").assertHasNoClickAction()
        compose.onNodeWithText("Visible").performTouchInput { click() }
        assertEquals(1, toolClicks.get())
    }
}
