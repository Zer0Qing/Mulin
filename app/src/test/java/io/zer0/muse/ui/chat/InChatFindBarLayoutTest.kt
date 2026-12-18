package io.zer0.muse.ui.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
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
@Config(sdk = [33], application = Application::class, qualifiers = "ru-rRU-w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InChatFindBarLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun narrowFindKeepsTheFocusedQueryWideWhenResultsAppear() {
        var query by mutableStateOf("")
        var opens = 0
        var next = 0
        var closed = false
        val results = ChatFindResult.Ready(List(1234) { it.toString() })
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                MuseTheme {
                    Box(Modifier.width(240.dp)) {
                        InChatFindBar(
                            query = query,
                            onQueryChange = { query = it },
                            result = if (query.isEmpty()) ChatFindResult.Empty else results,
                            currentIndex = 1234,
                            onPrev = {},
                            onNext = { next++ },
                            onOpenMatch = { opens++ },
                            onClose = { closed = true },
                            onRetry = {},
                        )
                    }
                }
            }
        }

        val context = compose.activity
        val field = compose.onNode(hasSetTextAction() and hasContentDescription(context.getString(R.string.chat_find_placeholder)))
        field.performClick().performTextInput("word")
        field.assertIsFocused().assertIsDisplayed()
        val fieldBounds = field.fetchSemanticsNode().boundsInRoot
        assertTrue(fieldBounds.width >= with(compose.density) { 160.dp.toPx() })

        val count = compose.onNodeWithText(context.getString(R.string.chat_find_count, 1234, 1234))
        assertTrue(count.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top >= fieldBounds.bottom)
        count.performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.chat_find_prev)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.chat_find_next)).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.chat_find_close)).assertIsDisplayed().performClick()

        compose.runOnIdle {
            assertEquals("word", query)
            assertEquals(1, opens)
            assertEquals(1, next)
            assertTrue(closed)
        }
    }
}
