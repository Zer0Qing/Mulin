package io.zer0.muse.ui.knowledge

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KnowledgeReaderLandingTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun laterJumpLandsOnceAndTheHighlightDoesNotChangeTheScrollPosition() {
        val body = (1..30).joinToString("\n") { "Paragraph $it" }
        val scroll = ScrollState(0)
        var pending by mutableStateOf<KnowledgeReaderJump?>(null)
        var handled = 0
        compose.setContent {
            MuseTheme {
                MuseMotion.WithAnimatorScale(1f) {
                    Box(Modifier.height(120.dp).verticalScroll(scroll)) {
                        Ui106ReaderBody(
                            body = body,
                            pageStart = 0,
                            terms = emptyList(),
                            activeMatch = null,
                            marks = emptyList(),
                            typeSize = KnowledgeReaderTypeSize.STANDARD,
                            scroll = scroll,
                            viewportTop = { 0f },
                            pendingJump = pending,
                            onJumpHandled = {
                                handled++
                                pending = null
                            },
                            onPosition = {},
                        )
                    }
                }
            }
        }
        compose.runOnIdle {
            pending = KnowledgeReaderJump(body.indexOf("Paragraph 2"), highlight = true)
            pending = KnowledgeReaderJump(body.indexOf("Paragraph 20"), highlight = true)
        }
        compose.waitForIdle()
        var landed = 0
        compose.runOnIdle {
            landed = scroll.value
            assertTrue(landed > 0)
            assertEquals(1, handled)
        }
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle {
            assertEquals(landed, scroll.value)
            assertEquals(1, handled)
        }
    }
}
