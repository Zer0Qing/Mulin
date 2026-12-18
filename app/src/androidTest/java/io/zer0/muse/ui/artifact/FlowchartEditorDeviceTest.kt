package io.zer0.muse.ui.artifact

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.artifact.FlowchartLayout
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class FlowchartEditorDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun draggingChangesOnlyTheSelectedNodeAndRestoresTheDraftBeforeSaving() {
        val source = "flowchart TD\nA[Start] --> B[Finish]"
        val graph = requireNotNull(FlowchartLayout.parse(source))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val save = context.getString(R.string.mermaid_save_copy)
        val saved = AtomicReference<String>()
        val restorationTester = StateRestorationTester(compose)
        restorationTester.setContent {
            MuseTheme {
                ArtifactFlowchartEditor(
                    graph,
                    busy = false,
                    conflicted = false,
                    error = null,
                    saveCopy = true,
                    onClose = {},
                    onSave = saved::set,
                )
            }
        }

        compose.onNodeWithText(save).assertIsNotEnabled()
        compose.onNodeWithContentDescription("Start").performTouchInput {
            swipe(center, center + Offset(width * 0.3f, height * 0.4f))
        }
        restorationTester.emulateSavedInstanceStateRestore()
        compose.onNodeWithText(save).performClick()
        val result = requireNotNull(FlowchartLayout.parse(requireNotNull(saved.get())))

        assertEquals(source, result.source)
        assertTrue(result.positions.getValue("A").x > graph.positions.getValue("A").x)
        assertTrue(result.positions.getValue("A").y > graph.positions.getValue("A").y)
        assertEquals(graph.positions.getValue("B"), result.positions.getValue("B"))
    }
}
