package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.R
import io.zer0.muse.data.proactive.OutcomeState
import io.zer0.muse.data.proactive.ProactiveIntensity
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w420dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProactiveLedgerRetryComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val reads = mutableListOf<String>()
    private val stateRegion = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    @Test
    fun failedReadCanBeRetriedInHistoryAndOnlyReadsTheSameAssistant() {
        val initial = CompletableDeferred<ProactiveLedgerSnapshot>()
        val retry = CompletableDeferred<ProactiveLedgerSnapshot>()
        render(mutableStateOf("ivy")) { assistant, includeDeliveries ->
            assertTrue(includeDeliveries)
            reads += assistant
            if (reads.size == 1) initial.await() else retry.await()
        }

        status(R.string.settings_agent_loading).assertIsDisplayed()
        assertEmptyStatesAbsent()
        compose.runOnIdle { initial.completeExceptionally(IllegalStateException("read failed")) }
        status(R.string.common_load_failed).assertIsDisplayed()
        assertEmptyStatesAbsent()
        historyTab(0).performClick().assertIsSelected()

        retryButton().assertIsDisplayed().performClick()
        status(R.string.settings_agent_loading).assertIsDisplayed()
        retryButton().assertDoesNotExist()
        assertEmptyStatesAbsent()
        historyTab(0).assertIsSelected()
        compose.runOnIdle { retry.complete(delivered("ivy", "Reminder from Ivy")) }

        historyTab(1).assertIsSelected()
        compose.onNodeWithText("Reminder from Ivy").assertIsDisplayed()
        status(R.string.common_load_failed).assertDoesNotExist()
        retryButton().assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("ivy", "ivy"), reads) }
    }

    @Test
    fun lateResultFromPreviousAssistantDoesNotReplaceCurrentDeliveries() {
        val owner = mutableStateOf("ivy")
        val delayed = CompletableDeferred<ProactiveLedgerSnapshot>()
        var deliveredLate = false
        render(owner) { assistant, includeDeliveries ->
            assertTrue(includeDeliveries)
            reads += assistant
            when (reads.size) {
                1 -> throw IllegalStateException("read failed")
                2 -> withContext(NonCancellable) {
                    delayed.await().also { deliveredLate = true }
                }
                else -> delivered(assistant, "Reminder from Rowan")
            }
        }
        val lateSnapshot = delivered("ivy", "Late reminder from Ivy")
        try {
            retryButton().assertIsDisplayed().performClick()
            status(R.string.settings_agent_loading).assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(listOf("ivy", "ivy"), reads)
                owner.value = "rowan"
            }

            historyTab(1).performClick().assertIsSelected()
            compose.onNodeWithText("Reminder from Rowan").assertIsDisplayed()
            compose.runOnIdle { delayed.complete(lateSnapshot) }

            compose.onNodeWithText("Reminder from Rowan").assertIsDisplayed()
            compose.onNodeWithText("Late reminder from Ivy").assertDoesNotExist()
            compose.runOnIdle {
                assertTrue(deliveredLate)
                assertEquals(listOf("ivy", "ivy", "rowan"), reads)
            }
        } finally {
            delayed.complete(lateSnapshot)
        }
    }

    @Test
    fun successfulEmptyReadShowsOnlyTheSelectedTabsEmptyState() {
        render(mutableStateOf("")) { assistant, includeDeliveries ->
            assertTrue(includeDeliveries)
            reads += assistant
            ProactiveLedgerSnapshot()
        }

        compose.onNodeWithText(label(R.string.settings_proactive_v2_empty)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.proactive_ledger_history_empty)).assertDoesNotExist()
        historyTab(0).performClick().assertIsSelected()
        compose.onNodeWithText(label(R.string.proactive_ledger_history_empty)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.settings_proactive_v2_empty)).assertDoesNotExist()
        retryButton().assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("default"), reads) }
    }

    private fun render(
        owner: State<String>,
        read: suspend (String, Boolean) -> ProactiveLedgerSnapshot,
    ) {
        compose.setContent {
            MuseTheme {
                MuseMotion.WithAnimatorScale(0f) {
                    val readState = rememberProactiveLedgerRead(owner.value, true, true, read)
                    key(owner.value) {
                        ProactiveLedgerSheet(
                            state = LedgerUiState(
                                thoughts = readState.snapshot.thoughts,
                                intensity = ProactiveIntensity.DEFAULT,
                                remainingBudget = 0f,
                                cooldownUntil = 0L,
                                now = 0L,
                                historyThoughts = readState.snapshot.history,
                                deliveries = readState.snapshot.deliveries,
                                loading = readState.loading,
                                readFailed = readState.failed,
                            ),
                            onIntensityChange = { error("Retry must only read") },
                            onResetIntensity = { error("Retry must only read") },
                            onCooldown = { error("Retry must only read") },
                            onClearCooldown = { error("Retry must only read") },
                            onCompleteThought = { error("Retry must only read") },
                            onDropThought = { error("Retry must only read") },
                            onAddThought = { _, _, _ -> error("Retry must only read") },
                            onEditThought = { _, _, _, _ -> error("Retry must only read") },
                            onDismiss = { error("Retry must keep the ledger open") },
                            onRetry = readState.reload,
                        )
                    }
                }
            }
        }
    }

    private fun delivered(id: String, text: String) =
        ProactiveLedgerSnapshot(deliveries = listOf(LedgerDeliveryRecord(id, text, 0L, OutcomeState.PENDING)))

    private fun assertEmptyStatesAbsent() {
        compose.onNodeWithText(label(R.string.settings_proactive_v2_empty)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.proactive_ledger_history_empty)).assertDoesNotExist()
    }

    private fun historyTab(count: Int) = compose.onNode(
        hasText(compose.activity.getString(R.string.proactive_ledger_tab_history, count)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab),
    )

    private fun retryButton() = compose.onNode(
        hasText(label(R.string.common_retry)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and hasClickAction(),
    )

    private fun status(resId: Int) = compose.onNode(hasText(label(resId)) and stateRegion)

    private fun label(resId: Int) = compose.activity.getString(resId)
}
