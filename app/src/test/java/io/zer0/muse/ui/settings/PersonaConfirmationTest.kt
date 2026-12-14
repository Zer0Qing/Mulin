package io.zer0.muse.ui.settings

import android.content.Context
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.zer0.memory.fact.ProfileSnapshotEntity
import io.zer0.muse.R
import io.zer0.muse.ui.agentbot.ConfirmedSourceChip
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PersonaConfirmationTest {
    @get:Rule val rule = createComposeRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun snapshotFailureAndDelayedRetryPreserveTheEditorUntilSuccess() {
        val retry = CompletableDeferred<Boolean>()
        var attempts = 0
        var saves = 0
        var exits = 0
        rule.setContent {
            ProfileSnapshotOverrideDialog(
                target = ProfileSnapshotEntity(section = "section", updatedAt = "fixture"),
                onSave = {
                    attempts++
                    if (attempts == 1) throw java.io.IOException("fixture")
                    retry.await()
                },
                onDone = { exits++ },
                onSaved = { saves++ },
            )
        }
        val save = rule.onNodeWithText(context.getString(R.string.common_save))
        rule.onNode(hasSetTextAction()).performTextReplacement("corrected")
        save.performClick()
        rule.onNodeWithText(context.getString(R.string.memory_audit_save_failed)).assertExists()
        rule.onNodeWithText("corrected").assertExists()
        save.performClick()
        save.assertIsNotEnabled()
        assertEquals(0, saves)
        assertEquals(0, exits)
        retry.complete(true)
        rule.waitUntil(5_000) { exits == 1 }
        assertEquals(1, saves)
    }

    @Test
    fun sourceChipShowsTheDestinationAndOnlyOpensOnConfirmation() {
        val url = "https://example.invalid/"
        var opens = 0
        rule.setContent {
            ConfirmedSourceChip("Source", url) {
                opens++
                throw android.content.ActivityNotFoundException()
            }
        }
        rule.onNodeWithText("Source").performClick()
        rule.onNodeWithText(url).assertExists()
        rule.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
        assertEquals(0, opens)
        rule.onNodeWithText("Source").performClick()
        rule.onNodeWithText(context.getString(R.string.markdown_open_link_confirm_open)).performClick()
        assertEquals(1, opens)
        assertEquals(context.getString(R.string.persona_source_open_failed), MuseToast.message.value?.text)
    }
}
