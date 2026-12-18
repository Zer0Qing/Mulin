package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsFormScaffoldTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun cleanFormReturnsAndDirtyFormCanContinueOrDiscardWithoutSaving() {
        var draft by mutableStateOf("")
        var dismissals = 0
        var saves = 0
        compose.setContent {
            MuseTheme {
                SettingsFormScaffold(
                    title = "Proxy",
                    dirty = draft.isNotEmpty(),
                    onSave = { saves++ },
                    onDismiss = { dismissals++ },
                    body = { MuseTextField(value = draft, onValueChange = { draft = it }, label = { Text("Host") }) },
                )
            }
        }

        systemBack()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, dismissals) }

        compose.onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("draft entry")
        toolbarBack()
        val title = label(R.string.settings_unsaved_changes_title)
        compose.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
        compose.onNode(hasText("Unsaved changes will be lost.") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        dialogButton(R.string.common_cancel).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("draft entry", draft)
            assertEquals(1, dismissals)
        }

        systemBack()
        dialogButton(R.string.settings_unsaved_discard).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(2, dismissals)
            assertEquals(0, saves)
        }
    }

    @Test
    fun savingBlocksBothBackEntrancesUntilTheWriteFinishes() {
        var saving by mutableStateOf(false)
        var dismissals = 0
        compose.setContent {
            MuseTheme {
                SettingsFormScaffold(
                    title = "Search provider",
                    dirty = true,
                    saving = saving,
                    onSave = { saving = true },
                    onDismiss = { dismissals++ },
                )
            }
        }

        compose.onNodeWithText(label(R.string.common_save)).performClick().assertIsNotEnabled()
        toolbarBack()
        systemBack()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, dismissals)
            saving = false
        }

        toolbarBack()
        dialogButton(R.string.settings_unsaved_discard).performClick()
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun customBackHandlerKeepsOwnershipOfTheDirtyDraft() {
        var customRequests = 0
        compose.setContent {
            MuseTheme {
                SettingsFormScaffold(
                    title = "Profile",
                    dirty = true,
                    onSave = {},
                    onDismiss = { error("Custom back handler owns navigation") },
                    onRequestBack = { customRequests++ },
                )
            }
        }

        toolbarBack()
        systemBack()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, customRequests) }
    }

    private fun toolbarBack() = compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()

    private fun systemBack() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun dialogButton(id: Int) = compose.onNode(
        hasText(label(id)) and hasAnyAncestor(isDialog()) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
    )

    private fun label(id: Int) = compose.activity.getString(id)
}

