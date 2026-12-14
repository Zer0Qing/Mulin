package io.zer0.muse.ui.settings

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import io.zer0.muse.rag.RagConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class RagSettingsDraftTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun changingProviderOrDraftDetachesLateTestResults() {
        val config = mutableStateOf(RagConfig(embeddingSource = RagConfig.EmbeddingSource.CLOUD, cloudProviderId = "a"))
        lateinit var state: EmbeddingTestState
        compose.setContent { state = rememberEmbeddingTestState(config.value, emptyList(), null) }
        val original = compose.runOnIdle {
            state.running = true
            config.value = config.value.copy(cloudProviderId = "b")
            state
        }
        compose.runOnIdle {
            assertNotSame(original, state)
            original.result = TestResult(true, "late")
            assertNull(state.result)
            assertFalse(state.running)
            state.result = TestResult(false, "old failure")
            config.value = config.value.copy(cloudModel = "new")
        }
        compose.runOnIdle { assertNull(state.result) }
    }

    @Test
    fun leavingBeforeDebounceFlushesOnlyTheLatestDraft() {
        val visible = mutableStateOf(true)
        val writes = mutableListOf<String>()
        lateinit var field: MutableState<String?>
        compose.mainClock.autoAdvance = false
        compose.setContent {
            if (visible.value) field = rememberRagDraft("saved") { writes.add(it) }
        }
        compose.runOnIdle { field.value = "first" }
        compose.mainClock.advanceTimeBy(100)
        compose.runOnIdle {
            field.value = "latest"
            visible.value = false
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals(listOf("latest"), writes) }
    }
}
