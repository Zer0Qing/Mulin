package io.zer0.muse.ui.agentbot

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.computenode.ComputeNodeSnapshot
import io.zer0.muse.computenode.ExecutionTargetSelection
import io.zer0.muse.computenode.NodeHealth
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 执行位置控件向用户展示所选设备的运行环境与固定位置说明。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "w320dp-h700dp-mdpi")
class ExecutionEnvironmentCardTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun selectedComputerShowsRuntimeVersionAndPinNote() {
        val computer = RemoteComputeNodeEntity(
            nodeId = "station",
            name = "Editing station",
            status = ComputeNodeStatus.ONLINE.wireValue,
            encryptedNodeToken = "fixture",
        )
        val snapshot = ComputeNodeSnapshot(
            nodeId = "station",
            status = ComputeNodeStatus.ONLINE,
            health = NodeHealth(nodeVersion = "v22.0.0", pythonVersion = "3.12.0", packs = listOf("core")),
        )
        compose.setContent {
            MuseTheme {
                ExecutionDeviceCard(
                    ExecutionTargetSelection.Explicit(ExecutionPlace.PairedComputer("station")),
                    listOf(computer),
                    mapOf("station" to snapshot),
                    {},
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.execution_environment_pin_note)).assertIsDisplayed()
        compose.onNodeWithText(
            context.getString(R.string.execution_environment_computer_runtime, "v22.0.0", "3.12.0"),
        ).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.execution_environment_packs, "core")).assertIsDisplayed()
    }

    @Test
    fun phoneSelectionShowsSandboxRuntime() {
        compose.setContent {
            MuseTheme {
                ExecutionDeviceCard(
                    ExecutionTargetSelection.Explicit(ExecutionPlace.Phone),
                    emptyList(),
                    emptyMap(),
                    {},
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.execution_environment_phone_runtime)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.execution_environment_pin_note)).assertIsDisplayed()
    }
}
