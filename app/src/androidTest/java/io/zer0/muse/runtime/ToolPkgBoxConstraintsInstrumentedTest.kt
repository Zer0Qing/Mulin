package io.zer0.muse.runtime

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.ui.plugin.ToolPkgView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolPkgBoxConstraintsInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun honorsAlignmentAndPropagatesMinimumConstraintsWhenRequested() {
        val tree = Json.parseToJsonElement(
            """{
                "type":"BoxWithConstraints","width":120,"height":80,"contentAlignment":"bottomEnd",
                "children":[{"type":"Text","text":"Child","width":40,"height":24}]
            }""",
        ).jsonObject
        val propagate = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    val node = JsonObject(tree + ("propagateMinConstraints" to JsonPrimitive(propagate.value)))
                    ToolPkgView(node, true, parent = Modifier.size(120.dp, 80.dp).testTag("viewport")) { _, _, _ -> }
                }
            }
        }

        val viewport = compose.onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        val child = compose.onNodeWithText("Child")
        val aligned = child.getUnclippedBoundsInRoot()
        assertEquals(40f, (aligned.right - aligned.left).value, 1f)
        assertEquals(24f, (aligned.bottom - aligned.top).value, 1f)
        assertEquals(viewport.right.value, aligned.right.value, 1f)
        assertEquals(viewport.bottom.value, aligned.bottom.value, 1f)

        compose.runOnIdle { propagate.value = true }
        val expanded = child.getUnclippedBoundsInRoot()
        assertEquals(viewport.left.value, expanded.left.value, 1f)
        assertEquals(viewport.top.value, expanded.top.value, 1f)
        assertEquals(viewport.right.value, expanded.right.value, 1f)
        assertEquals(viewport.bottom.value, expanded.bottom.value, 1f)
    }
}
