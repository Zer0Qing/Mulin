package io.zer0.muse.ui.groupchat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupChatLiveReplyComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `live phases share one speaker header and token updates preserve the announcement node`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val name = "Juniper · Planning and research coordination · 知识整理"
        var reply by mutableStateOf(
            GroupLiveReply("juniper", null, name, 100L, whisper = false, meetingAction = null, reasoning = null, content = null),
        )
        compose.setContent {
            MuseMotion.Provide {
                MaterialTheme {
                    Surface(modifier = Modifier.fillMaxWidth().testTag("reply")) {
                        Box(Modifier.padding(horizontal = MusePaddings.screen)) {
                            GroupChatLiveReply(reply, ChatPreferences(showReasoning = true))
                        }
                    }
                }
            }
        }
        val liveRegion = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        val waitingHeader = compose.onNodeWithContentDescription("$name, Preparing a reply").fetchSemanticsNode()
        assertEquals(1, compose.onAllNodes(liveRegion).fetchSemanticsNodes().size)
        capture("waiting")

        val thinking = GroupChatActivityHub.StreamingReasoning(
            "Compare both options.",
            startedAtMs = System.currentTimeMillis(),
            isThinkingActive = true,
        )
        compose.runOnIdle { reply = reply.copy(reasoning = thinking) }
        val reasoningHeader = compose.onNodeWithContentDescription("$name, Reasoning").fetchSemanticsNode()
        assertEquals(waitingHeader.id, reasoningHeader.id)
        assertEquals(waitingHeader.boundsInRoot, reasoningHeader.boundsInRoot)
        capture("reasoning")

        compose.runOnIdle {
            reply = reply.copy(
                content = "My recommendation",
                reasoning = thinking.copy(isThinkingActive = false, durationMs = 2_000L),
            )
        }
        val replyingHeader = compose.onNodeWithContentDescription("$name, Replying").fetchSemanticsNode()
        assertEquals(waitingHeader.id, replyingHeader.id)
        assertEquals(waitingHeader.boundsInRoot, replyingHeader.boundsInRoot)
        compose.runOnIdle { reply = reply.copy(content = "My recommendation is ready.") }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasText("My recommendation is ready.")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("My recommendation is ready.").assertExists()
        assertEquals(replyingHeader.id, compose.onNodeWithContentDescription("$name, Replying").fetchSemanticsNode().id)
        assertEquals(1, compose.onAllNodes(liveRegion).fetchSemanticsNodes().size)
        capture("replying")

        compose.runOnIdle {
            reply = reply.copy(
                speakerId = "wren",
                speakerName = "Wren",
                turnStartedAt = 200L,
                whisper = true,
                reasoning = null,
                content = null,
            )
        }
        val whisperStatus = compose.activity.getString(R.string.groupchat_whisper_running)
        compose.onNodeWithContentDescription("Wren, $whisperStatus").assertExists()
        assertEquals(1, compose.onAllNodes(liveRegion).fetchSemanticsNodes().size)
    }

    private fun capture(phase: String) {
        val directory = System.getenv("MUSE_GROUP_CHAT_CAPTURE_DIR") ?: return
        val bounds = compose.onNodeWithTag("reply").fetchSemanticsNode().boundsInRoot
        val activity = compose.activity
        val bitmap = compose.runOnIdle {
            val content = activity.findViewById<View>(android.R.id.content)
            Bitmap.createBitmap(bounds.width.roundToInt(), bounds.height.roundToInt(), Bitmap.Config.ARGB_8888).also {
                content.draw(Canvas(it))
            }
        }
        File(directory, "$phase.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
