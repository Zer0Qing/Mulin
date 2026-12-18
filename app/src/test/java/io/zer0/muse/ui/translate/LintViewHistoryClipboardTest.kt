package io.zer0.muse.ui.translate

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "es")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LintViewHistoryClipboardTest {
    @get:Rule
    val compose = createComposeRule()

    @After
    fun clearToast() {
        MuseToast.clear()
    }

    @Test
    fun historyLongPressCopiesBothFullTextsWithTheExistingSeparator() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
        val item = TranslateViewModel.TranslateHistoryItem(
            id = "copy-history",
            sourceText = "50% complete\nNext step",
            translatedText = "50% completo\nSiguiente paso",
            sourceLanguage = "English",
            targetLanguage = "Español",
        )

        compose.setContent {
            MaterialTheme {
                TranslateHistoryItemCard(
                    item = item,
                    onClick = { error("Long press opened the history entry") },
                    onToggleFavorite = { error("Long press changed the favorite") },
                    onReuseSource = { error("Long press reused the source") },
                    onDelete = { error("Long press deleted the history entry") },
                )
            }
        }
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
            .performSemanticsAction(SemanticsActions.OnLongClick) { assertTrue(it()) }
        compose.runOnIdle {
            assertEquals(
                "50% complete\nNext step\n\n50% completo\nSiguiente paso",
                clipboard.primaryClip?.getItemAt(0)?.text?.toString(),
            )
            assertEquals(
                context.getString(R.string.translate_history_copied),
                MuseToast.message.value?.text,
            )
        }
    }
}
