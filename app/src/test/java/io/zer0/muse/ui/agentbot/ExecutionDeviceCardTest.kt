package io.zer0.muse.ui.agentbot

import android.app.Application
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.computenode.ExecutionTargetSelection
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "w320dp-h700dp-mdpi")
class ExecutionDeviceCardTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun automaticChoiceHasOneLabelAndNoWarningOrSecondTitle() {
        compose.setContent {
            MuseTheme {
                ExecutionDeviceCard(ExecutionTargetSelection.Auto, emptyList(), emptyMap(), {})
            }
        }
        compose.onNodeWithText(context.getString(R.string.hana_location_select_label), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.hana_location_auto), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.hana_location_scope_note)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.hana_location_title)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.hana_location_auto_hint)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.hana_location_auto_status), substring = true).assertDoesNotExist()
    }

    @Test
    fun longDisconnectedDeviceKeepsNameAndStateInTheSelectorOnly() {
        val computer = RemoteComputeNodeEntity(
            nodeId = "station",
            name = "Studio editing station 2026",
            status = ComputeNodeStatus.OFFLINE.wireValue,
            encryptedNodeToken = "fixture",
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                MuseTheme {
                    ExecutionDeviceCard(
                        ExecutionTargetSelection.Explicit(ExecutionPlace.PairedComputer(computer.nodeId)),
                        listOf(computer),
                        emptyMap(),
                        {},
                    )
                }
            }
        }
        compose.onNodeWithText(computer.name, substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.hana_location_offline_hint)).assertIsDisplayed()
    }
}
