package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.ExperimentsConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp-mdpi")
class SettingsExperimentSafetyTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = mockk<SettingsRepository>()
    private val config = MutableStateFlow(ExperimentsConfig(longMemoryCompression = false))
    private val services = koinApplication { modules(module { single { settings } }) }

    @After
    fun cleanup() {
        services.close()
        MuseToast.clear()
    }

    @Test
    fun compressionExplainsTheChangeBeforeSavingAndCanBeTurnedOffImmediately() {
        coEvery { settings.updateExperiments(any()) } answers {
            config.value = firstArg<(ExperimentsConfig) -> ExperimentsConfig>()(config.value)
        }
        start()

        val compression = row(R.string.settings_experiments_long_memory_compression)
        val consequence = node(R.string.ui106_settings_memory_effect)
        node(R.string.settings_experiments_warning).assertDoesNotExist()
        compression.assertIsOff().performClick()
        consequence.assertIsDisplayed()
        coVerify(exactly = 0) { settings.updateExperiments(any()) }
        node(R.string.common_cancel).performClick()
        consequence.assertDoesNotExist()
        compression.assertIsOff().performClick()
        consequence.assertIsDisplayed()
        node(R.string.common_enable).performClick()
        compression.assertIsOn().performClick()
        compression.assertIsOff()
        consequence.assertDoesNotExist()
        coVerify(exactly = 2) { settings.updateExperiments(any()) }
    }

    @Test
    fun pendingExperimentWriteCannotBeRepeatedAndFailureLeavesTheToggleOff() {
        val firstWrite = CompletableDeferred<Unit>()
        coEvery { settings.updateExperiments(any()) } coAnswers {
            val update = firstArg<(ExperimentsConfig) -> ExperimentsConfig>()
            firstWrite.await()
            config.value = update(config.value)
        }
        start()

        val reflection = row(R.string.settings_experiments_self_reflection_choice)
        reflection.assertIsOff().performClick().assertIsNotEnabled()
        coVerify(exactly = 1) { settings.updateExperiments(any()) }
        compose.runOnIdle { firstWrite.completeExceptionally(IOException("fixture")) }
        reflection.assertIsEnabled().assertIsOff()
        compose.runOnIdle { assertEquals(text(R.string.settings_fix_save_failed), MuseToast.message.value?.text) }

        coEvery { settings.updateExperiments(any()) } answers {
            config.value = firstArg<(ExperimentsConfig) -> ExperimentsConfig>()(config.value)
        }
        reflection.performClick().assertIsOn()
    }

    @Test
    fun consequencesAreVisibleBeforeWritingTheParallelAndMoodSwitches() {
        config.value = config.value.copy(parallelReadOnlyTools = false)
        coEvery { settings.updateExperiments(any()) } answers {
            config.value = firstArg<(ExperimentsConfig) -> ExperimentsConfig>()(config.value)
        }
        start()

        val parallel = consequenceRow("may finish in a different order")
        val mood = consequenceRow("may use more tokens")
        parallel.assertIsDisplayed().assertIsOff()
        mood.assertIsDisplayed().assertIsOff()
        consequenceRow("may take longer").assertIsDisplayed().assertIsOff()
        consequenceRow("Record more diagnostics").assertIsDisplayed().assertIsOff()
        coVerify(exactly = 0) { settings.updateExperiments(any()) }

        parallel.performClick().assertIsOn()
        mood.assertIsOff().performClick().assertIsOn()
        compose.runOnIdle {
            assertEquals(
                ExperimentsConfig(longMemoryCompression = false, parallelReadOnlyTools = true, forceMoodBlock = true),
                config.value,
            )
        }
        coVerify(exactly = 2) { settings.updateExperiments(any()) }
    }

    private fun start() {
        every { settings.experimentsFlow } returns config
        compose.setContent {
            KoinIsolatedContext(services) {
                MuseTheme { Ui106ExperimentsContent(onBack = {}) }
            }
        }
    }

    private fun consequenceRow(consequence: String) =
        compose.onNode(hasText(consequence, substring = true) and hasClickAction())

    private fun row(label: Int) = compose.onNode(hasText(text(label)) and hasClickAction())
    private fun node(label: Int) = compose.onNodeWithText(text(label))
    private fun text(label: Int) = context.getString(label)
}
