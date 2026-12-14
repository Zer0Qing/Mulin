package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.image.ImageService
import io.zer0.ai.video.VideoProviderRegistry
import io.zer0.muse.R
import io.zer0.muse.data.ImageGenConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.VideoGenConfig
import io.zer0.muse.data.preset.PresetProviders
import io.zer0.muse.ui.theme.MuseTheme
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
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
class MediaGenerationModelRecoveryComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun bothEmptySheetsOpenTheProviderSettingsAndImageKeepsServiceDefault() {
        val fixture = MediaSettingsFixture()
        val provider = ProviderConfig(id = "fixture", displayName = "Fixture provider", type = ProviderType.OPENAI, apiKey = "fixture")
        var providerOpens = 0
        showSettings(fixture) { ++providerOpens }

        val configure = sheetAction(R.string.settings_media_gen_configure_providers, Role.Button)
        row(R.string.settings_image_gen_select_model).performClick()
        sheetAction(R.string.media_creation_follow_active, Role.RadioButton).assertIsSelected()
        configure.performScrollTo().assertIsDisplayed().performClick()
        configure.assertDoesNotExist()

        compose.runOnIdle { fixture.providers.value = listOf(provider) }
        row(R.string.settings_video_gen_select_model).performScrollTo().performClick()
        sheetAction(R.string.media_creation_auto_video, Role.RadioButton).assertIsSelected()
        compose.onNodeWithText(label(R.string.settings_video_gen_no_provider)).assertIsDisplayed()
        configure.performScrollTo().performClick()
        configure.assertDoesNotExist()

        compose.runOnIdle {
            assertEquals(2, providerOpens)
            fixture.video.value = VideoGenConfig(providerId = provider.id, modelId = "removed-video")
        }
        row(R.string.settings_video_gen_select_model).performScrollTo().performClick()
        compose.onNode(hasText(label(R.string.settings_video_gen_no_model)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        configure.performScrollTo().performClick()

        row(imageServiceDefault).performScrollTo().performClick()
        configure.assertDoesNotExist()
        sheetAction(R.string.media_creation_service_default, Role.RadioButton).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(3, providerOpens)
            assertEquals(provider.id, fixture.image.value.providerId)
            assertEquals("", fixture.image.value.modelId)
            assertEquals("removed-video", fixture.video.value.modelId)
        }
        row(imageServiceDefault).performScrollTo().performClick()
        sheetAction(R.string.media_creation_service_default, Role.RadioButton).assertIsSelected()
    }

    @Test
    fun automaticVideoSelectionKeepsTheDialogAndOldChoiceOnSaveFailure() {
        val fixture = MediaSettingsFixture()
        val model = Model(id = "video-fixture", name = "Fixture video model", providerId = "fixture", supportsVideo = true)
        val provider = ProviderConfig(id = "fixture", displayName = "Video provider", apiKey = "fixture", models = listOf(model))
        fixture.providers.value = listOf(provider)
        fixture.video.value = VideoGenConfig(providerId = provider.id, modelId = "unavailable-video")
        var writes = 0
        coEvery { fixture.settings.saveVideoGenConfig(any()) } coAnswers {
            if (++writes == 1) throw IOException("fixture write failure")
            fixture.video.value = firstArg()
        }
        showSettings(fixture) {}

        row(R.string.settings_video_gen_select_model).assert(hasText(label(R.string.settings_video_gen_no_model))).performClick()
        val automatic = sheetAction(R.string.media_creation_auto_video, Role.RadioButton).assertIsNotSelected()
        automatic.performClick()
        automatic.assertIsDisplayed().assertIsNotSelected()
        compose.runOnIdle {
            assertEquals(1, writes)
            assertEquals("unavailable-video", fixture.video.value.modelId)
        }

        automatic.performClick()
        automatic.assertDoesNotExist()
        row(model.name).performScrollTo().performClick()
        automatic.assertIsSelected()
        compose.runOnIdle {
            assertEquals(2, writes)
            assertEquals("", fixture.video.value.providerId)
            assertEquals("", fixture.video.value.modelId)
            assertEquals("", fixture.image.value.providerId)
        }
    }

    private fun showSettings(fixture: MediaSettingsFixture, onOpenProviders: () -> Unit) {
        val context = compose.activity.applicationContext
        val app = koinApplication {
            modules(
                module {
                    single { fixture.settings }
                    single { PresetProviders(context) }
                    single {
                        mockk<ImageService>().also { service -> every { service.defaultModelFor(any()) } returns imageServiceDefault }
                    }
                    single { mockk<VideoProviderRegistry>(relaxed = true) }
                },
            )
        }
        compose.setContent {
            KoinIsolatedContext(app) {
                MuseTheme { SettingsMediaGenPage(onBack = {}, onOpenProviders = onOpenProviders) }
            }
        }
    }

    private val imageServiceDefault = "gpt-image-1"

    private fun label(id: Int) = compose.activity.getString(id)

    private fun row(id: Int) = row(label(id))

    private fun row(label: String) = compose.onNode(hasText(label) and hasClickAction())

    private fun sheetAction(id: Int, role: Role) = compose.onNode(
        hasText(label(id)) and hasAnyAncestor(isDialog()) and SemanticsMatcher.expectValue(SemanticsProperties.Role, role),
    )

    private class MediaSettingsFixture {
        val providers = MutableStateFlow<List<ProviderConfig>>(emptyList())
        val image = MutableStateFlow(ImageGenConfig())
        val video = MutableStateFlow(VideoGenConfig())
        val settings = mockk<SettingsRepository>().also { repository ->
            every { repository.providersFlow } returns providers
            every { repository.activeProviderIdFlow } returns MutableStateFlow<String?>(null)
            every { repository.imageGenConfigFlow } returns image
            every { repository.videoGenConfigFlow } returns video
            coEvery { repository.saveImageGenConfig(any()) } coAnswers { image.value = firstArg() }
        }
    }
}
