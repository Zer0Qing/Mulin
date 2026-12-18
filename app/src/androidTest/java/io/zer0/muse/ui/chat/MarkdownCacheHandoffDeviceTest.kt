package io.zer0.muse.ui.chat

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.perf.MarkdownParseCache
import io.zer0.muse.ui.markdown.MarkdownText
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkdownCacheHandoffDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @After
    fun clearCache() {
        MarkdownParseCache.clear()
    }

    @Test
    fun streamingReplacementIsDisplayedWithoutCachingIntermediateBodies() {
        val cardId = "markdown-regression-fixture"
        val first = "First synthetic prefix"
        val rewritten = "Different synthetic revision"
        val final = "Complete revised text"
        val text = mutableStateOf(first)
        val streaming = mutableStateOf(true)
        val segment = mutableStateOf(0)
        compose.setContent {
            MaterialTheme {
                MarkdownText(text.value, isStreaming = streaming.value, cardId = cardId, cardSegment = segment.value)
            }
        }
        awaitText(first)
        assertFalse(MarkdownParseCache.containsKey(MarkdownParseCache.keyOf(cardId, first)))
        compose.runOnIdle {
            segment.value = 1
            text.value = rewritten
        }
        awaitText(rewritten)
        compose.onNodeWithText(first).assertDoesNotExist()
        assertFalse(MarkdownParseCache.containsKey(MarkdownParseCache.keyOf(cardId, rewritten)))

        compose.runOnIdle {
            text.value = final
            streaming.value = false
        }
        compose.onNodeWithText(final).assertExists()
        compose.onNodeWithText(rewritten).assertDoesNotExist()
        assertTrue(MarkdownParseCache.containsKey(MarkdownParseCache.keyOf(cardId, final)))
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1
        }
    }
}
