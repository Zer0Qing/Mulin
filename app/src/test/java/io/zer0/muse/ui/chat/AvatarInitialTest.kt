package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AvatarInitialTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun missingImageShowsOneWholeGraphemeOrTheFallback() {
        val initials = listOf("林", "𠮷", "😀", "👍🏽", "🇧🇷", "👨‍👩‍👧‍👦", "e\u0301")
        compose.setContent {
            MaterialTheme {
                Column {
                    initials.forEach { ChatUserAvatar(null, it + "name") }
                    ChatUserAvatar(null, "")
                }
            }
        }
        (initials + "U").forEach { compose.onNodeWithText(it).assertExists() }
    }
}
