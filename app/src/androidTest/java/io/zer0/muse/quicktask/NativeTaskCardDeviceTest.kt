package io.zer0.muse.quicktask

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.navigation.LocalNativeChatLinkSource
import io.zer0.muse.ui.navigation.NativeChatLinkSource
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeTaskCardDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun completedAssistantCardRequiresReviewAndReopensTheSameReceipt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = QuickTaskStore(context)
        val session = UUID.randomUUID().toString()
        val message = UUID.randomUUID().toString()
        val label = context.getString(R.string.quick_task_save_list)
        val open = context.getString(R.string.native_task_card_open_receipt)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(QuickTaskActivity::class.java.name, null, true)
        try {
            compose.setContent {
                MuseTheme {
                    CompositionLocalProvider(LocalNativeChatLinkSource provides NativeChatLinkSource(message, session)) {
                        MarkdownText(text = body, cardId = message)
                    }
                }
            }
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithText(label).performClick()
            assertTrue(runBlocking { store.library.first().materials.none { it.chatSessionId == session } })
            compose.onNode(hasText(label) and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText(open).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(open).performClick()
            val saved = runBlocking { store.library.first() }
            val material = saved.materials.single { it.chatSessionId == session }
            assertEquals(listOf("Bring boots"), saved.receipts.single { it.materialId == material.id }.draft.items)
        } finally {
            instrumentation.removeMonitor(monitor)
            runBlocking {
                val library = store.library.first()
                val materials = library.materials.filter { it.chatSessionId == session }
                val ids = materials.mapTo(mutableSetOf(), QuickTaskInboxMaterial::id)
                library.receipts.filter { it.materialId in ids }.forEach { store.remove(it.id) }
                materials.forEach { store.removeMaterial(it.id) }
            }
        }
    }

    @Test
    fun readOnlyHistoryShowsTheProposalWithoutAWriteAction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalNativeChatLinkSource provides NativeChatLinkSource("archived")) {
                    MarkdownText(text = body, cardId = "archived")
                }
            }
        }
        compose.onNodeWithText("Packing").assertExists()
        compose.onNodeWithText(context.getString(R.string.native_task_card_read_only)).assertExists()
        compose.onNodeWithText(context.getString(R.string.quick_task_save_list)).assertDoesNotExist()
    }

    private val body = """
        ```a2ui
        {"version":"1.0","createSurface":{"surfaceId":"packing","catalogId":"muse://task-cards/v1","components":[{"id":"root","component":"Checklist","title":"Packing","items":["Bring boots"]}]}}
        ```
    """.trimIndent()
}
