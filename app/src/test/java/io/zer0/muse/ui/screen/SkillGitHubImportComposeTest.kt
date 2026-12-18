package io.zer0.muse.ui.screen

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import io.zer0.muse.R
import io.zer0.muse.data.skill.SkillPackageImporter
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkillGitHubImportComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val inDialog = hasAnyAncestor(isDialog())

    @Test
    fun repositoryFieldKeepsItsNameAndDraftWhileAnInvalidSourceIsCorrected() {
        val reads = mutableListOf<String>()
        compose.setContent {
            var url by remember { mutableStateOf("") }
            MuseTheme {
                SkillGitHubImportDialog(
                    url = url,
                    onUrlChange = { url = it },
                    allowRead = true,
                    onDismiss = {},
                    onRead = { reads.add(it) },
                )
            }
        }

        val label = text(R.string.skill_github_repository_address)
        val field = compose.onNode(inDialog and hasSetTextAction() and hasContentDescription(label))
        val read = action(R.string.skill_link_read)
        dialogText(R.string.skill_url_hint).assertIsDisplayed()
        read.assertIsNotEnabled()

        field.performTextReplacement("https://example.com/owner/repo")
        read.performClick()
        field.assert(hasText("https://example.com/owner/repo"))
        dialogText(R.string.skill_github_repository_address).assertIsDisplayed()
        dialogText(R.string.skill_github_repository_invalid).assertIsDisplayed()
        compose.runOnIdle { assertTrue(reads.isEmpty()) }

        field.performTextReplacement(" https://github.com/owner/repo/tree/main ")
        dialogText(R.string.skill_github_repository_invalid).assertDoesNotExist()
        read.performClick()
        compose.runOnIdle { assertEquals(listOf("https://github.com/owner/repo/tree/main"), reads) }
        action(R.string.plugin_import_skills_action).assertDoesNotExist()
    }

    @Test
    fun loadingFailureCanBeRetriedAndOnlyTheImportButtonConfirmsNamedSkills() {
        val url = "https://github.com/owner/repo"
        val finishFirstRead = CompletableDeferred<Unit>()
        val failure = "Download failed: HTTP 503"
        var attempts = 0
        var approved = false

        compose.setContent {
            var open by remember { mutableStateOf(true) }
            MuseTheme {
                if (open) {
                    SkillLinkReviewDialog(url, onClose = { open = false }, readImmediately = true) { confirm ->
                        attempts += 1
                        if (attempts == 1) {
                            finishFirstRead.await()
                            SkillPackageImporter.Outcome.Failed(failure)
                        } else {
                            approved = confirm(SkillPackageImporter.Preview(listOf("Meeting notes", "Action list"), "reviewed"))
                            null
                        }
                    }
                }
            }
        }
        dialogText(R.string.ui106_extension_skill_reading).assertIsDisplayed()
        action(R.string.plugin_import_skills_action).assertDoesNotExist()
        compose.runOnIdle { finishFirstRead.complete(Unit) }

        compose.onNode(inDialog and hasText(failure)).assertIsDisplayed()
        compose.onNode(inDialog and hasText(url)).assertIsDisplayed()
        action(R.string.common_retry).performClick()

        dialogText(R.string.ui106_extension_skill_import_enabled).assertIsDisplayed()
        compose.onNode(inDialog and hasText("Meeting notes")).assertIsDisplayed()
        compose.onNode(inDialog and hasText("Action list")).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, attempts)
            assertFalse(approved)
        }
        action(R.string.plugin_import_skills_action).performClick()
        compose.runOnIdle { assertTrue(approved) }
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun cancellingThePreviewLeavesTheImportUnapproved() {
        var approved = false
        compose.setContent {
            var open by remember { mutableStateOf(true) }
            MuseTheme {
                if (open) {
                    SkillLinkReviewDialog(
                        url = "https://github.com/owner/repo",
                        onClose = { open = false },
                        readImmediately = true,
                    ) { confirm ->
                        approved = confirm(SkillPackageImporter.Preview(listOf("Meeting notes"), "reviewed"))
                        null
                    }
                }
            }
        }

        compose.onNode(inDialog and hasText("Meeting notes")).assertIsDisplayed()
        action(R.string.common_cancel).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertFalse(approved) }
    }

    private fun text(id: Int): String = compose.activity.getString(id)

    private fun dialogText(id: Int) = compose.onNode(inDialog and hasText(text(id)))

    private fun action(id: Int) = compose.onNode(inDialog and hasText(text(id)) and hasClickAction())
}
