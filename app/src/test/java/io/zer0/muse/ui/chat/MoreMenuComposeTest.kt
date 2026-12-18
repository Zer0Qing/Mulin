package io.zer0.muse.ui.chat

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.AcquaintanceOwner
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.MuseFloatingActionMenu
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w411dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreMenuComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun floatingMenuPlacesDestructiveActionAfterOrdinaryActions() {
        var selected = false
        compose.setContent {
            MuseTheme {
                Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.TopEnd) {
                    Box {
                        Text("More")
                        MuseFloatingActionMenu(
                            items = listOf(
                                MuseFloatingActionItem("delete", MuseIcons.trash, "Delete", destructive = true) { selected = true },
                                MuseFloatingActionItem("search", MuseIcons.search, "Search") {},
                            ),
                            onDismiss = {},
                        )
                    }
                }
            }
        }
        val search = compose.onNodeWithText("Search").assertIsDisplayed().fetchSemanticsNode()
        val delete = compose.onNodeWithText("Delete").assertIsDisplayed()
        assertTrue(search.boundsInRoot.bottom < delete.fetchSemanticsNode().boundsInRoot.top)
        savePopup("floating-menu-light.png")
        delete.performClick()
        compose.runOnIdle { assertTrue(selected) }
    }

    @Test
    fun acquaintanceDateOpensAfterMoreAndCanBeSavedAndReset() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val owner = AcquaintanceOwner(AcquaintanceOwner.Kind.ASSISTANT, UUID.randomUUID().toString())
        val today = LocalDate.now()
        val created = today.minusDays(3).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val newDate = today.minusDays(8)
        val originalDuration = context.resources.getQuantityString(R.plurals.chat_companion_days, 3, 3)
        val updatedDuration = context.resources.getQuantityString(R.plurals.chat_companion_days, 8, 8)
        compose.setContent {
            MuseTheme {
                val header = classicAcquaintanceHeader(owner, created)
                ChatMoreMenuButton(emptyList(), listOf(header.editAction), emptyList())
                header.duration?.let { Text(it) }
            }
        }

        fun openDatePicker() {
            compose.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
            compose.onNodeWithText(context.getString(R.string.chat_acquaintance_date)).performClick()
        }

        compose.onNodeWithText(originalDuration).assertExists()
        openDatePicker()
        if (newDate.month != today.minusDays(3).month) {
            compose.onNodeWithContentDescription(context.getString(R.string.ui106_schedule_previous_month)).performClick()
        }
        compose.onNodeWithText(newDate.dayOfMonth.toString()).performClick().assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.common_confirm)).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(updatedDuration).fetchSemanticsNodes().isNotEmpty() }

        openDatePicker()
        compose.onNodeWithText(newDate.dayOfMonth.toString()).assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.chat_acquaintance_reset_date)).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(originalDuration).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun chatSheetKeepsFourActionsInOneRowAtNormalSize() = verifyChatSheet(fontScale = 1f, twoRows = false)

    @Test
    fun chatSheetWrapsQuickActionsAndKeepsSwitchFunctionalAtLargeSize() = verifyChatSheet(fontScale = 1.4f, twoRows = true)

    private fun verifyChatSheet(fontScale: Float, twoRows: Boolean) {
        val switchWrites = mutableListOf<Boolean>()
        compose.setContent {
            MuseTheme(darkTheme = twoRows, themeId = "forest") {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    var checked by remember { mutableStateOf(false) }
                    ChatMoreActionSheet(
                        quickActions = listOf(
                            ChatQuickAction("model", MuseIcons.memoryChip, "Model") {},
                            ChatQuickAction("find", MuseIcons.search, "Find") {},
                            ChatQuickAction("export", MuseIcons.share, "Export") {},
                            ChatQuickAction("pin", MuseIcons.pin, "Pin") {},
                        ),
                        sessionRows = listOf(
                            ChatMoreRow.Toggle("memory", MuseIcons.brain, "Use memory", checked) { enabled ->
                                switchWrites += enabled
                                checked = enabled
                            },
                            ChatMoreRow.Action("clear", MuseIcons.trash, "Clear chat history", destructive = true) {},
                        ),
                        toolRows = listOf(ChatMoreRow.Action("archive", MuseIcons.archive, "Archive") {}),
                        onDismiss = {},
                    )
                }
            }
        }

        val first = compose.onNodeWithText("Model").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val last = compose.onNodeWithText("Pin").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        if (twoRows) assertTrue(last.top >= first.bottom) else assertEquals(first.top, last.top, 1f)
        val archive = compose.onNodeWithText("Archive").assertIsDisplayed().fetchSemanticsNode()
        val clear = compose.onNodeWithText("Clear chat history").assertIsDisplayed().fetchSemanticsNode()
        val groupGap = with(compose.density) { 8.dp.toPx() }
        assertTrue(clear.boundsInRoot.top - archive.boundsInRoot.bottom >= groupGap)
        val memory = compose.onNodeWithContentDescription("Use memory")
        memory.assertIsOff().performClick().assertIsOn()
        savePopup(if (twoRows) "chat-more-dark-large.png" else "chat-more-light.png")
        memory.performClick().assertIsOff()
        compose.runOnIdle { assertEquals(listOf(true, false), switchWrites) }
    }

    private fun savePopup(name: String) {
        val screenshotDirectory = System.getenv("MULIN_PHASE2_SCREENSHOTS") ?: return
        compose.runOnIdle {
            val popup = WindowInspector.getGlobalWindowViews().last { it.isShown && it.width > 0 && it.height > 0 }
            val image = Bitmap.createBitmap(popup.width, popup.height, Bitmap.Config.ARGB_8888)
            popup.draw(Canvas(image))
            File(screenshotDirectory, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
