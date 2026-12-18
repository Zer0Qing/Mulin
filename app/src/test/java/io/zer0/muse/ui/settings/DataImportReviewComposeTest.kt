package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.`import`.ConversationImportConflict
import io.zer0.muse.data.`import`.ConversationImportFormat
import io.zer0.muse.data.`import`.ConversationImportPolicy
import io.zer0.muse.data.`import`.ConversationImportPreview
import io.zer0.muse.data.`import`.ConversationImportRow
import io.zer0.muse.data.`import`.ImportConfigurationKind
import io.zer0.muse.data.`import`.ImportResult
import io.zer0.muse.data.`import`.ReviewedConversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en-w320dp-h640dp", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DataImportReviewComposeTest {
    @get:Rule val compose = createComposeRule()

    private data class Submission(val ids: Set<String>, val policy: ConversationImportPolicy, val configuration: Boolean)

    private val inDialog = hasAnyAncestor(isDialog())
    private val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
    private val submissions = mutableListOf<Submission>()
    private var pickCount = 0

    @Test
    fun configurationOnlyConfirmsScopeAtLargeFontAndCancelPreservesChoice() {
        show(preview(kind = ImportConfigurationKind.Assistant), largeText = true)
        val settings = hasText(label(R.string.import_review_assistant_settings)) and switchRole
        compose.onNode(settings).assertIsOff().performClick().assertIsOn()
        clickPageAction(R.string.import_review_configuration)

        dialogText(R.string.import_review_confirm_configuration).assertIsDisplayed()
        dialogText(R.string.import_review_assistant_settings).assertIsDisplayed()
        dialogText(R.string.import_review_config_conflicts).assertExists()
        dialogText(R.string.ui107_importdata_preserved, 0).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.common_cancel)) and hasClickAction() and inDialog).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertTrue(submissions.isEmpty()) }

        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(settings)
        compose.onNode(settings).assertIsOn()
        clickPageAction(R.string.import_review_configuration)
        confirm(R.string.import_review_configuration)
        compose.runOnIdle {
            assertEquals(listOf(Submission(emptySet(), ConversationImportPolicy.KeepCopy, true)), submissions)
        }
    }

    @Test
    fun mixedSelectionTreatsSessionCopiesAndConfigurationConflictsIndependently() {
        show(
            preview(
                kind = ImportConfigurationKind.Provider,
                rows = listOf(row("new", ConversationImportConflict.New), row("duplicate", ConversationImportConflict.SameTitle)),
            ),
        )
        compose.onNode(hasText(label(R.string.settings_import_conversations_count, 2)) and switchRole).performClick()
        compose.onNode(hasText(label(R.string.import_review_provider_settings)) and switchRole).assertIsOff()
        clickPageAction(R.string.import_review_sessions)
        dialogText(R.string.import_review_confirm_sessions).assertExists()
        dialogText(R.string.import_review_config_conflicts).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.common_cancel)) and hasClickAction() and inDialog).performClick()

        val provider = hasText(label(R.string.import_review_provider_settings)) and switchRole
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(provider)
        compose.onNode(provider).performClick()
        clickPageAction(R.string.import_review_both)
        dialogText(R.string.ui107_importdata_preserved, 2).assertExists()
        dialogText(R.string.import_review_title_copies).assertExists()
        dialogText(R.string.import_review_config_conflicts).assertExists()
        compose.onNode(hasText(label(R.string.common_cancel)) and hasClickAction() and inDialog).performClick()

        clickPageAction(R.string.ui107_importdata_skip)
        clickPageAction(R.string.import_review_both)
        dialogText(R.string.ui107_importdata_preserved, 1).assertExists()
        dialogText(R.string.import_review_titles_skipped, 1).assertExists()
        dialogText(R.string.import_review_title_copies).assertDoesNotExist()
        confirm(R.string.import_review_both)
        compose.runOnIdle {
            assertEquals(listOf(Submission(setOf("new", "duplicate"), ConversationImportPolicy.Skip, true)), submissions)
        }
    }

    @Test
    fun unreadableReplacementKeepsChangedFeedbackAndChooseAnotherAction() {
        show(
            preview(
                format = null,
                digest = emptyList(),
                diagnostics = ImportResult(errors = listOf("Unreadable file")),
            ),
            changed = true,
        )
        compose.onNodeWithText(label(R.string.ui107_importdata_changed)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.import_review_no_content)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.ui107_importdata_issues, 1)).assertExists()
        clickPageAction(R.string.import_review_choose_another)
        compose.onNodeWithText(label(R.string.import_review_import)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, pickCount)
            assertTrue(submissions.isEmpty())
        }
    }

    @Test
    fun malformedConfigurationShowsFeedbackAndStillAllowsConversationSelection() {
        show(
            preview(
                format = ConversationImportFormat.Rikka,
                rows = listOf(row("history", ConversationImportConflict.New)),
                diagnostics = ImportResult(
                    errors = listOf(label(R.string.import_review_malformed_configuration)),
                    rikkaHubConfigurationMalformed = true,
                ),
            ),
        )
        compose.onNodeWithText(label(R.string.import_review_malformed_configuration)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.import_review_no_content)).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.import_review_provider_settings)) and switchRole).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.settings_import_conversations_count, 1)) and switchRole).performClick()
        clickPageAction(R.string.import_review_sessions)
        dialogText(R.string.ui107_importdata_preserved, 1).assertExists()
        dialogText(R.string.import_review_config_conflicts).assertDoesNotExist()
        confirm(R.string.import_review_sessions)
        compose.runOnIdle {
            assertEquals(listOf(Submission(setOf("history"), ConversationImportPolicy.KeepCopy, false)), submissions)
        }
    }

    @Test
    fun sourceMismatchBlocksWritingEvenWhenConfigurationWasRecognized() {
        show(preview(kind = ImportConfigurationKind.Provider), source = ImportSource.ChatGpt)
        compose.onNodeWithText(label(R.string.ui107_importdata_wrong_source)).assertIsDisplayed()
        compose.onNode(hasText(label(R.string.import_review_provider_settings)) and switchRole).assertDoesNotExist()
        clickPageAction(R.string.import_review_choose_another)
        compose.runOnIdle {
            assertEquals(1, pickCount)
            assertTrue(submissions.isEmpty())
        }
    }

    @Test
    fun historyAlreadyImportedStaysDisabledWhileConfigurationCanStillBeConfirmed() {
        show(preview(kind = ImportConfigurationKind.Provider, rows = listOf(row("existing", ConversationImportConflict.AlreadyImported))))
        compose.onNodeWithText(label(R.string.import_review_all_imported)).assertExists()
        clickPageAction(R.string.import_review_session_details)
        val imported = hasText("existing") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(imported)
        compose.onNode(imported).assertIsOn().assertIsNotEnabled()

        val provider = hasText(label(R.string.import_review_provider_settings)) and switchRole
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(provider)
        compose.onNode(provider).performClick()
        clickPageAction(R.string.import_review_configuration)
        confirm(R.string.import_review_configuration)
        compose.runOnIdle {
            assertEquals(listOf(Submission(emptySet(), ConversationImportPolicy.KeepCopy, true)), submissions)
        }
    }

    private fun show(
        preview: ConversationImportPreview,
        source: ImportSource = ImportSource.Auto,
        changed: Boolean = false,
        largeText: Boolean = false,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides if (largeText) Density(density.density, 1.5f) else density) {
                MaterialTheme {
                    ImportPreview(
                        preview,
                        source,
                        changed,
                        onBack = {},
                        onChooseAnotherFile = { pickCount++ },
                        onConfirm = { ids, policy, configuration, _ -> submissions += Submission(ids, policy, configuration) },
                    )
                }
            }
        }
    }

    private fun clickPageAction(id: Int) {
        val action = hasText(label(id)) and hasClickAction()
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(action)
        compose.onNode(action).performClick()
    }

    private fun dialogText(id: Int, vararg args: Int) =
        compose.onNode(hasText(label(id, *args)) and inDialog)

    private fun confirm(id: Int) {
        compose.onNode(hasText(label(id)) and hasClickAction() and inDialog).performClick()
    }

    private fun label(id: Int, vararg args: Int): String {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return if (args.isEmpty()) context.getString(id) else context.getString(id, *args.toTypedArray())
    }

    private fun preview(
        kind: ImportConfigurationKind? = null,
        rows: List<ConversationImportRow> = emptyList(),
        format: ConversationImportFormat? = ConversationImportFormat.Cherry,
        digest: List<Byte> = listOf(1),
        diagnostics: ImportResult = ImportResult(),
    ) = ConversationImportPreview(
        uri = Uri.parse("content://fixture/import"),
        name = "fixture.json",
        size = 128,
        digest = digest,
        generation = 0,
        rows = rows,
        configurationKinds = setOfNotNull(kind),
        diagnostics = diagnostics,
        formats = setOfNotNull(format),
        duplicatesInFile = 0,
    )

    private fun row(title: String, conflict: ConversationImportConflict) = ConversationImportRow(
        conversation = ReviewedConversation(id = title, title = title, assistantId = "default", messageCount = 1),
        assistantName = "Assistant",
        conflict = conflict,
        matchingSessionIds = if (conflict == ConversationImportConflict.SameTitle) setOf("local") else emptySet(),
    )
}
