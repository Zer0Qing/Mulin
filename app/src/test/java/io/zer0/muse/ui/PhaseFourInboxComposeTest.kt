package io.zer0.muse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.agentdm.AgentMessageDao
import io.zer0.muse.data.agentdm.AgentMessageEntity
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.quicktask.QuickTaskInboxContent
import io.zer0.muse.quicktask.QuickTaskInboxMaterial
import io.zer0.muse.ui.agentdm.AgentDmScreen
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhaseFourInboxComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun agentInboxKeepsReadStateAndMessageDetail() {
        val message = AgentMessageEntity("message", "research", "default", "资料已核对，等你确认。")
        val rows = MutableStateFlow(listOf(message))
        val unread = MutableStateFlow(1)
        val dao = mockk<AgentMessageDao> {
            every { observeInboxRows(any()) } returns rows
            every { observeInboxUnreadCount() } returns unread
            coEvery { markRead(message.id) } coAnswers {
                rows.value = listOf(message.copy(isRead = true))
                unread.value = 0
                1
            }
        }
        val assistants = mockk<AssistantRepository> {
            every { observeAll } returns flowOf(
                listOf(AssistantEntity(id = "research", name = "资料助手"), AssistantEntity(id = "default", name = "小聆")),
            )
        }
        val taskRepository = mockk<io.zer0.muse.data.agentbot.AgentBotRepository>()
        val dmRepository = AgentDmRepository(dao)
        var wentBack = false
        compose.setContent {
            MuseTheme(darkTheme = false) {
                AgentDmScreen(
                    onBack = { wentBack = true },
                    repository = dmRepository,
                    assistantRepository = assistants,
                    taskRepository = taskRepository,
                )
            }
        }
        val unreadLabel = compose.activity.getString(R.string.agent_inbox_unread_state)
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, unreadLabel)).assertExists()
        capture("agent-inbox-light")
        compose.onNodeWithText(message.content).performClick()
        compose.waitUntil(5_000) { rows.value.single().isRead }
        compose.onNodeWithText(compose.activity.getString(R.string.common_close)).performClick()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.action_back)).performClick()
        assertEquals(true, wentBack)
    }

    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    @Test
    fun materialInboxKeepsRowsUsableInDarkLargeText() {
        val material = QuickTaskInboxMaterial("material", "会议纪要\n核对项目进度并保存材料。", System.currentTimeMillis(), false)
        var opened: QuickTaskInboxMaterial? = null
        compose.setContent {
            MuseTheme(darkTheme = true, fontSizeScale = "large") {
                androidx.compose.material3.Surface {
                    QuickTaskInboxContent(listOf(material), busy = false, onOpen = { opened = it }, onRemove = {})
                }
            }
        }
        capture("material-inbox-dark-large")
        compose.onNodeWithText(material.label).performClick()
        assertEquals(material, opened)
    }

    private fun capture(name: String) {
        val directory = System.getenv("MUSE_PHASE4_INBOX_CAPTURE_DIR")?.let(::File) ?: return
        compose.runOnIdle {
            val content = compose.activity.findViewById<View>(android.R.id.content)
            val bitmap = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
            content.draw(Canvas(bitmap))
            directory.mkdirs()
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
