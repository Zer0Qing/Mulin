package io.zer0.muse.widget

import android.app.Application
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantDao
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageDao
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.WidgetConversationRow
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetChatNoticeLocaleTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun pendingOpenFailureUsesTheUiLanguageAtCompletion() {
        val activity = compose.activity
        val japanese = activity.createConfigurationContext(
            Configuration(activity.resources.configuration).apply { setLocale(Locale.JAPAN) },
        ).resources
        val failure = R.string.chat_open_session_failed
        assertNotEquals(activity.getString(failure), japanese.getString(failure))
        var uiResources by mutableStateOf(activity.resources)
        val assistant = AssistantEntity(id = "assistant", name = "Sample assistant")
        val row = WidgetConversationRow(id = "session", title = "Sample conversation", updatedAt = 1L)
        val assistantDao = mockk<AssistantDao>()
        val messageDao = mockk<MessageDao>()
        val db = mockk<MuseDb>()
        every { assistantDao.observeById(assistant.id) } returns flowOf(assistant)
        every { messageDao.observeWidgetConversations(assistant.id) } returns flowOf(listOf(row))
        every { db.assistantDao() } returns assistantDao
        every { db.messageDao() } returns messageDao

        val result = CompletableDeferred<Boolean>()
        val openRequests = mutableListOf<String>()
        var dismissed = false
        mockkObject(MuseDb.Companion)
        try {
            every { MuseDb.get(any()) } returns db
            MuseToast.clear()
            compose.setContent {
                CompositionLocalProvider(LocalResources provides uiResources) {
                    MaterialTheme {
                        WidgetChatConversationList(
                            assistantId = assistant.id,
                            onDismiss = { dismissed = true },
                            onOpen = { sessionId ->
                                openRequests += sessionId
                                result.await()
                            },
                        )
                    }
                }
            }

            compose.onNodeWithText(row.title).performClick()
            compose.runOnIdle {
                assertEquals(listOf(row.id), openRequests)
                assertNull(MuseToast.message.value)
                uiResources = japanese
            }
            compose.waitForIdle()
            compose.runOnIdle { assertTrue(result.complete(false)) }
            compose.runOnIdle {
                assertEquals(japanese.getString(failure), MuseToast.message.value?.text)
                assertEquals(listOf(row.id), openRequests)
                assertFalse(dismissed)
            }
            compose.onNodeWithText(row.title).assertExists()
        } finally {
            result.cancel()
            MuseToast.clear()
            unmockkObject(MuseDb.Companion)
        }
    }
}
