package io.zer0.muse.ui.assistant

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.data.preset.PresetProviders
import io.zer0.muse.ui.model.ChatModelApplyResult
import io.zer0.muse.ui.model.ChatModelScope
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConversationModelVisionComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun plainConversationKeepsTheFilterAndOnlyAnIncompatibleDraftShowsTheShortcut() {
        var draftImages by mutableStateOf(false)
        var current by mutableStateOf(textReference)
        setModelPickerContent {
            Ui106ModelPicker(
                providers = listOf(provider),
                title = "Models",
                selection = selection(current),
                onPick = { _, _ -> },
                onDismiss = {},
                sessionScope = true,
                hasDraftImages = draftImages,
            )
        }

        val shortcut = compose.onNode(hasText(label(R.string.settings_session_vision_show_models)) and role(Role.Button))
        val filter = compose.onNode(hasText(label(R.string.ui106_models_image_input)) and role(Role.Checkbox))
        shortcut.assertDoesNotExist()
        compose.onNodeWithText(label(R.string.ui106_models_filters)).performClick()
        filter.assertIsOff()
        compose.onNodeWithText(label(R.string.ui106_models_filters)).performClick()
        filter.assertDoesNotExist()

        compose.runOnIdle {
            current = visionReference
            draftImages = true
        }
        shortcut.assertDoesNotExist()

        compose.runOnIdle { current = textReference }
        shortcut.assertIsDisplayed().performClick()
        filter.assertIsOn()
        model(textModel).assertDoesNotExist()
        model(visionModel).assertIsDisplayed()
    }

    @Test
    fun explicitVisionRejectionFiltersModelsAndWiderScopeStillRequiresConfirmation() {
        val applications = mutableListOf<Pair<ChatModelScope, ModelReference>>()
        setModelPickerContent {
            Ui106ModelPicker(
                providers = listOf(provider),
                title = "Models",
                selection = selection(textReference),
                onDismiss = {},
                sessionScope = true,
                scopedActions = ChatModelScopeActions(
                    assistantName = null,
                    scopes = listOf(ChatModelScope.SESSION, ChatModelScope.GLOBAL),
                    onApply = { scope, model ->
                        applications += scope to model
                        if (model == textReference) ChatModelApplyResult.DRAFT_REQUIRES_VISION
                        else ChatModelApplyResult.FAILED
                    },
                    onOpenLocalModels = null,
                    onOpenProviders = null,
                ),
            )
        }

        model(textModel).performClick()
        compose.onNode(hasText(label(R.string.settings_session_vision_draft_preserved)) and role(Role.Button)).assertIsDisplayed()
        compose.onNode(hasText(label(R.string.ui106_models_image_input)) and role(Role.Checkbox)).assertIsOn()
        model(visionModel).performClick()
        compose.runOnIdle {
            assertEquals(listOf(ChatModelScope.SESSION to textReference, ChatModelScope.SESSION to visionReference), applications)
        }

        compose.onNode(hasText(label(R.string.model_switch_global_default)) and hasClickAction()).performClick()
        model(visionModel).performClick()
        compose.runOnIdle { assertTrue(applications.none { it.first == ChatModelScope.GLOBAL }) }
        compose.onNode(hasText(label(R.string.common_confirm)) and role(Role.Button)).performClick()
        compose.runOnIdle { assertEquals(ChatModelScope.GLOBAL to visionReference, applications.last()) }
    }

    private fun setModelPickerContent(content: @Composable () -> Unit) {
        val context = compose.activity.applicationContext
        val services = koinApplication {
            modules(module { single { PresetProviders(context) } })
        }
        compose.setContent {
            KoinIsolatedContext(services) {
                MuseTheme { content() }
            }
        }
    }

    private val textModel = Model(id = "text-only", name = "Text model", providerId = "fixture")
    private val visionModel = Model(
        id = "image-reader",
        name = "Image reader",
        providerId = "fixture",
        inputModalities = setOf("text", "image"),
    )
    private val textReference = ModelReference("fixture", textModel.id)
    private val visionReference = ModelReference("fixture", visionModel.id)
    private val provider = ProviderConfig(
        id = "fixture",
        displayName = "Fixture models",
        allowMissingApiKey = true,
        models = listOf(textModel, visionModel),
    )

    private fun selection(current: ModelReference) =
        ChatModelPickerSelection(globalDefault = textReference, current = current, hasSessionOverride = false)

    private fun label(id: Int) = compose.activity.getString(id)

    private fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun model(model: Model) = compose.onNode(hasText(model.name) and role(Role.RadioButton))
}
