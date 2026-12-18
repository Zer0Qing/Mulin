package io.zer0.muse.ui.plugin

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPkgModifierSpecTest {
    private fun decode(ops: String): List<ToolPkgModifierOp> = decodeToolPkgModifiers(Json.parseToJsonElement(ops))

    @Test fun retainsOrderAndRepeatedOperations() {
        val ops = decode(
            """[
                {"name":"fillMaxWidth","args":[0.5]},
                {"name":"padding","args":[4,5,6,7]},
                {"name":"size","args":[120,33]},
                {"name":"padding","args":[{"all":4,"horizontal":5,"top":9}]},
                {"name":"offset","args":[{"y":-8}]},
                {"name":"width","args":[40]}
            ]""",
        )
        assertEquals(
            listOf(
                ToolPkgModifierOp.Fill(ToolPkgAxes.Width, 0.5f),
                ToolPkgModifierOp.Padding(4f, 5f, 6f, 7f),
                ToolPkgModifierOp.Size(120f, 33f, false),
                ToolPkgModifierOp.Padding(5f, 9f, 5f, 4f),
                ToolPkgModifierOp.Offset(0f, -8f),
                ToolPkgModifierOp.Size(40f, null, false),
            ),
            ops,
        )
    }

    @Test fun supportsPositionalAndObjectBoundsWithOptionalValues() {
        val ops = decode(
            """[
                {"name":"widthIn","args":[null,81]},
                {"name":"heightIn","args":[{"min":15,"minHeight":20,"max":90}]},
                {"name":"sizeIn","args":[2,7,12,17]},
                {"name":"requiredWidthIn","args":[{"maxWidth":44}]},
                {"name":"requiredHeightIn"},
                {"name":"requiredSizeIn","args":[{"min":2,"minHeight":9,"max":88}]},
                {"name":"defaultMinSize","args":[21]},
                {"name":"defaultMinSize","args":[{"all":3,"minWidth":7}]}
            ]""",
        )
        assertEquals(
            listOf(
                ToolPkgModifierOp.Bounds(maxWidth = 81f, required = false),
                ToolPkgModifierOp.Bounds(minHeight = 20f, maxHeight = 90f, required = false),
                ToolPkgModifierOp.Bounds(2f, 12f, 7f, 17f, required = false),
                ToolPkgModifierOp.Bounds(maxWidth = 44f, required = true),
                ToolPkgModifierOp.Bounds(required = true),
                ToolPkgModifierOp.Bounds(2f, 88f, 9f, 88f, required = true),
                ToolPkgModifierOp.MinSize(21f, null),
                ToolPkgModifierOp.MinSize(7f, 3f),
            ),
            ops,
        )
    }

    @Test fun normalizesScopedAlignmentWrapAndClickTokens() {
        val deep = "0" + ".1023".repeat(20) + ":modifier-click-23"
        val ops = decode(
            """[
                {"name":"wrapContentWidth","args":["left",true]},
                {"name":"wrapContentHeight"},
                {"name":"wrapContentSize","args":[{"align":"endTop","unbounded":true}]},
                {"name":"align","args":["centerVertically"]},
                {"name":"weight","args":[2,false]},
                {"name":"matchParentSize"},
                {"name":"clickable","args":["$deep"]}
            ]""",
        )
        assertEquals(
            listOf(
                ToolPkgModifierOp.Wrap(ToolPkgAxes.Width, ToolPkgAlignment.Left, true),
                ToolPkgModifierOp.Wrap(ToolPkgAxes.Height, ToolPkgAlignment.Center, false),
                ToolPkgModifierOp.Wrap(ToolPkgAxes.Both, ToolPkgAlignment.TopEnd, true),
                ToolPkgModifierOp.Align(ToolPkgAlignment.CenterVertically),
                ToolPkgModifierOp.Weight(2f, false),
                ToolPkgModifierOp.MatchParentSize,
                ToolPkgModifierOp.Click(deep),
            ),
            ops,
        )
    }

    @Test fun decodesSolidGradientShapesShadowAndInsets() {
        val ops = decode(
            """[
                {"name":"background","args":[{"__colorToken":"primary","alpha":0.25},{"type":"cut","radius":3,"topRight":7}]},
                {"name":"border","args":[2,{"type":"verticalGradient","colors":["#AB0212",{"__colorToken":"secondary"}]}]},
                {"name":"clip","args":[{"type":"pill"}]},
                {"name":"clipToBounds"},
                {"name":"shadow","args":[5,{"type":"rounded","bottomEnd":6},false]},
                {"name":"shadow","args":[{"elevation":11}]},
                {"name":"imePadding"},{"name":"statusBarsPadding"},{"name":"navigationBarsPadding"},
                {"name":"systemBarsPadding"},{"name":"safeDrawingPadding"}
            ]""",
        )
        assertEquals(
            listOf(
                ToolPkgModifierOp.Background(
                    ToolPkgPaint.Solid(ToolPkgColor("primary", 0.25f)),
                    ToolPkgShape.Corners(ToolPkgCorners(3f, 7f, 3f, 3f), cut = true, absolute = true),
                ),
                ToolPkgModifierOp.Border(
                    2f,
                    ToolPkgPaint.Gradient(
                        listOf(
                            ToolPkgColor("#AB0212", null),
                            ToolPkgColor("secondary", null),
                        ),
                    ),
                    null,
                ),
                ToolPkgModifierOp.Clip(ToolPkgShape.Circle), ToolPkgModifierOp.ClipToBounds,
                ToolPkgModifierOp.Shadow(5f, ToolPkgShape.Corners(ToolPkgCorners(0f, 0f, 6f, 0f), cut = false, absolute = false), false),
                ToolPkgModifierOp.Shadow(11f, null, true),
                ToolPkgModifierOp.Insets(ToolPkgInsets.Ime), ToolPkgModifierOp.Insets(ToolPkgInsets.StatusBars),
                ToolPkgModifierOp.Insets(ToolPkgInsets.NavigationBars), ToolPkgModifierOp.Insets(ToolPkgInsets.SystemBars),
                ToolPkgModifierOp.Insets(ToolPkgInsets.SafeDrawing),
            ),
            ops,
        )
    }

    @Test fun boundsDimensionsAndTransformsBeforeMeasuring() {
        val ops = decode(
            """[
                {"name":"fillMaxSize","args":[2]},
                {"name":"requiredSize","args":[1e100,-9]},
                {"name":"padding","args":[300,-3]},
                {"name":"offset","args":[-1e100,5000]},
                {"name":"widthIn","args":[90,20]},
                {"name":"aspectRatio","args":[0.001]},
                {"name":"alpha","args":[-5]},
                {"name":"rotate","args":[1086]},
                {"name":"scale","args":[-40]},
                {"name":"zIndex","args":[16]},
                {"name":"weight","args":[0.00001]}
            ]""",
        )
        assertEquals(
            listOf(
                ToolPkgModifierOp.Fill(ToolPkgAxes.Both, 1f),
                ToolPkgModifierOp.Size(960f, 0f, true),
                ToolPkgModifierOp.Padding(256f, 0f, 256f, 0f),
                ToolPkgModifierOp.Offset(-960f, 960f),
                ToolPkgModifierOp.Bounds(90f, 90f, required = false),
                ToolPkgModifierOp.AspectRatio(0.0625f),
                ToolPkgModifierOp.Alpha(0f), ToolPkgModifierOp.Rotate(6f),
                ToolPkgModifierOp.Scale(-4f), ToolPkgModifierOp.ZIndex(8f), ToolPkgModifierOp.Weight(0.01f, true),
            ),
            ops,
        )
    }

    @Test fun rejectsForgedActionsAndMalformedOrOversizedData() {
        assertTrue(
            decode(
                """[
                {"name":"clickable","args":["0:click"]},{"name":"onGloballyPositioned","args":["0:modifier-click-0"]},
                {"name":"externalProcess"},{"name":"width","args":["20"]},{"name":"height","args":[1e400]},
                {"name":"padding","args":[1,2,3]},{"name":"padding","args":[{"all":"bad"}]},
                {"name":"scale","args":{"value":2}},{"name":"clip","args":[{"type":"other"}]},
                {"name":"weight","args":[0]},{"name":"aspectRatio","args":[-5]},
                {"name":"fillMaxHeight","args":[true]},
                {"name":"background","args":[{"type":"verticalGradient","colors":["#AB0212"]}]}
            ]""",
            ).isEmpty(),
        )
        assertTrue(decode(List(25) { """{"name":"clipToBounds"}""" }.joinToString(",", "[", "]")).isEmpty())
    }
}
