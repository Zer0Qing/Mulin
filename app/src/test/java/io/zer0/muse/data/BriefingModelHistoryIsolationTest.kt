package io.zer0.muse.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.devicecontext.markDeviceContextReply
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class BriefingModelHistoryIsolationTest {
    @Test
    fun requestHistoryOmitsBriefingBodyAndMarkedDeviceReply() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sessions = SessionRepository(mockk(), mockk(), mockk(), context, mockk())
        val sessionId = "briefing-conversation"
        val original = UIMessage(
            id = Uuid.parse(briefingSeedId(sessionId)),
            role = MessageRole.ASSISTANT,
            content = "Original briefing",
        )
        val privateReply = UIMessage(role = MessageRole.ASSISTANT, content = "Device-derived reply")
        val user = UIMessage(role = MessageRole.USER, content = "A real question")
        assertTrue(markDeviceContextReply(context, privateReply.id.toString()))
        val visible = listOf(original, privateReply, user)
        assertEquals(listOf(user), sessions.historyForModel(sessionId, visible))
        assertEquals(listOf(original, privateReply, user), visible)
    }
}
