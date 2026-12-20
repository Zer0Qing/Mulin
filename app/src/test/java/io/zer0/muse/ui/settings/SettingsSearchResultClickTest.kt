package io.zer0.muse.ui.settings

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ExperimentsConfig
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.flow.flowOf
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
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w320dp-h680dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsSearchResultClickTest {
    @get:Rule val compose = createComposeRule()

    @Test
    @Config(qualifiers = "en-w320dp-h680dp-xhdpi")
    fun reviewedEnglishQueriesUseTheSameSelectionCallback() = exercise(reviewedQueries)

    @Test
    fun everyBoundaryQueryDispatchesTheFirstRowIncludingItsControlAndParameters() = exercise(boundaryQueries + reviewedQueries)

    private fun exercise(queries: List<ExpectedSetting>) {
        val settings = mockk<SettingsRepository> {
            every { chatPreferencesFlow } returns flowOf(ChatPreferences())
            every { updateCheckEnabledFlow } returns flowOf(true)
            every { piiGuardEnabledFlow } returns flowOf(true)
            every { experimentsFlow } returns flowOf(ExperimentsConfig())
        }
        val services = koinApplication { modules(module { single { settings } }) }
        var phrase by mutableStateOf("")
        var busy by mutableStateOf<SettingsActionId?>(null)
        val selected = mutableListOf<SettingsSearchRecord>()
        compose.setContent {
            KoinIsolatedContext(services) {
                MaterialTheme {
                    val results = rememberMatchingSettings(phrase)
                    key(phrase) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            if (results.isNotEmpty()) {
                                Ui106SettingsSearchResults(results, busy) { selected += it }
                            }
                        }
                    }
                }
            }
        }
        for (expected in queries) {
            compose.runOnIdle {
                phrase = expected.query
                selected.clear()
            }
            val rows = compose.onAllNodesWithTag("ui106-settings-result")
            if (expected.action == null) {
                rows.assertCountEquals(0)
            } else {
                rows[0].assertIsDisplayed().performClick()
                compose.runOnIdle { expected.checkHit(selected.single()) }
            }
        }
        compose.runOnIdle {
            phrase = "分享诊断包"
            busy = SettingsActionId.CHECK_UPDATE
        }
        compose.onAllNodesWithTag("ui106-settings-result")[0].assertIsNotEnabled()
    }
}
