package io.zer0.muse.ui

import android.app.Application
import android.view.LayoutInflater
import android.widget.TextClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.media.WindowWidthClass
import io.zer0.muse.ui.common.media.fillPageContent
import io.zer0.muse.ui.common.media.quickCaptureWidth
import io.zer0.muse.ui.navigation.rememberAssistantSelection
import io.zer0.muse.ui.quicknotes.QuickCaptureDraft
import io.zer0.muse.ui.theme.MusePageWidths
import io.zer0.muse.widget.useQuickWidgetIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w1440dp-h1024dp-mdpi")
class ThemeAdaptiveLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun listCapsRespectAvailablePaneWidthAndFullscreenOptOut() {
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillPageContent(true).testTag("list"))
                Box(Modifier.fillPageContent(true, MusePageWidths.memory).testTag("memory"))
                Box(Modifier.width(1024.dp)) {
                    Box(Modifier.fillPageContent(false).testTag("graph"))
                }
                Box(Modifier.width(614.dp)) {
                    Box(Modifier.fillPageContent(true).testTag("pane"))
                }
            }
        }
        compose.onNodeWithTag("list").assertWidthIsEqualTo(720.dp)
        compose.onNodeWithTag("memory").assertWidthIsEqualTo(820.dp)
        compose.onNodeWithTag("graph").assertWidthIsEqualTo(1024.dp)
        compose.onNodeWithTag("pane").assertWidthIsEqualTo(614.dp)
        assertEquals(288.dp, quickCaptureWidth(320.dp))
        assertEquals(360.dp, quickCaptureWidth(1440.dp))
    }

    @Test
    fun shrinkingAnAssistantPaneOpensOnlyTheSelectedDetailOnce() {
        val width = mutableStateOf(WindowWidthClass.Expanded)
        val opened = mutableListOf<String>()
        lateinit var selection: MutableState<String?>
        compose.setContent { selection = rememberAssistantSelection(width.value) { opened.add(it) } }
        compose.runOnIdle { selection.value = "chosen" }
        compose.runOnIdle {
            assertTrue(opened.isEmpty())
            width.value = WindowWidthClass.Medium
        }
        compose.runOnIdle {
            assertEquals(listOf("chosen"), opened)
            assertNull(selection.value)
            width.value = WindowWidthClass.Compact
        }
        compose.runOnIdle { assertEquals(listOf("chosen"), opened) }
    }

    @Test
    fun smallWidgetKeepsDistinctActionsAndLauncherUsesLiveTime() {
        assertTrue(useQuickWidgetIcons(192.dp, 4, 1f))
        assertTrue(useQuickWidgetIcons(320.dp, 3, 2f))
        assertFalse(useQuickWidgetIcons(400.dp, 4, 1f))
        compose.runOnUiThread {
            val root = LayoutInflater.from(compose.activity).inflate(R.layout.widget_muse_launcher, null)
            assertTrue(root.findViewById<android.view.View>(R.id.widget_muse_time) is TextClock)
        }
    }

    @Test
    fun compactBrandKeepsItsAccessibleNameAndBriefingKeepsItsDate() {
        val name = compose.activity.getString(R.string.app_name)
        val briefing = compose.activity.getString(R.string.daily_briefing_title)
        compose.setContent {
            io.zer0.muse.ui.theme.MuseTheme(fontSizeScale = "1.6") {
                androidx.compose.foundation.layout.Column(Modifier.width(200.dp)) {
                    Box(Modifier.width(48.dp)) { io.zer0.muse.ui.screen.ClassicHomeWordmark() }
                    io.zer0.muse.ui.common.DailyBriefingEntry("2026-12-12", true, {}, inCard = true)
                }
            }
        }
        compose.onNodeWithContentDescription(name).assertExists()
        compose.onNodeWithText(briefing).assertExists()
        compose.onNodeWithText("12", substring = true).assertExists()
    }

    @Test
    fun quickCaptureKeepsExactDraftUntilConfirmedSave() {
        val draft = QuickCaptureDraft()
        draft.collapse("  unfinished\n", saved = false)
        draft.collapse(null, saved = false)
        assertEquals("  unfinished\n", draft.text)
        draft.collapse("revised", saved = false)
        assertEquals("revised", draft.text)
        draft.collapse("revised", saved = true)
        assertEquals("", draft.text)
    }
}
