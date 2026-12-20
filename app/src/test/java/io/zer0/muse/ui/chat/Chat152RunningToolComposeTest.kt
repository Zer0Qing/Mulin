package io.zer0.muse.ui.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.tools.RunningToolReply
import io.zer0.muse.ui.common.chat.RunningToolReplyBody
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalCoroutinesApi::class)
class Chat152RunningToolComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theStillRunningHandlerOwnsTheTransientReply() = runTest {
        val visible = mutableStateOf(false)
        val release = CompletableDeferred<Unit>()
        val approval = CompletableDeferred<Unit>()
        val timer = RunningToolReply(backgroundScope, current = { true }, show = { visible.value = it })
        val reply = compose.onNodeWithText(compose.activity.getString(R.string.chat_running_tool_reply))
        compose.setContent {
            MuseTheme {
                Column {
                    Text("Synthetic request")
                    if (visible.value) RunningToolReplyBody(ChatPreferences())
                }
            }
        }
        val attempt = checkNotNull(timer.attempt("web_search"))
        backgroundScope.launch {
            approval.await()
            attempt.execute("web_search") { release.await() }
        }
        advanceTimeBy(9_000)
        runCurrent()
        reply.assertDoesNotExist()
        frame("01-approval-wait")
        approval.complete(Unit)
        runCurrent()
        advanceTimeBy(7_999)
        runCurrent()
        reply.assertDoesNotExist()
        advanceTimeBy(1)
        runCurrent()
        reply.assertIsDisplayed()
        frame("02-handler-still-running")
        release.complete(Unit)
        runCurrent()
        reply.assertDoesNotExist()
        frame("03-handler-complete")
    }

    private fun frame(name: String) {
        val output = System.getenv("MULIN_CHAT152_EVIDENCE") ?: return
        val folder = File(output, javaClass.simpleName)
        check(folder.exists() || folder.mkdirs())
        File(folder, "$name.png").outputStream().use {
            check(compose.drawChat152Frame().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
