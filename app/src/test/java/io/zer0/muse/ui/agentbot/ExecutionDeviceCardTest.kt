package io.zer0.muse.ui.agentbot

import android.app.Application
import android.content.Context
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import io.zer0.material3.LocalMuseDropdownWindowEffect
import io.zer0.muse.R
import io.zer0.muse.computenode.ExecutionTargetSelection
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    @Config(qualifiers = "zh-rCN-w600dp-h800dp-mdpi")
    fun deviceSelectorTracksEachPressAndForgetsItForSemanticExpansionAfterCancel() {
        var popup: View? = null
        val automatic = context.getString(R.string.hana_location_auto)
        val label = context.getString(R.string.hana_location_select_label)
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(
                    LocalMuseDropdownWindowEffect provides {
                        val parent = LocalView.current.parent
                        SideEffect { popup = parent as? View }
                    },
                ) {
                    ExecutionDeviceCard(ExecutionTargetSelection.Auto, emptyList(), emptyMap(), {})
                }
            }
        }
        val trigger = compose.onNodeWithContentDescription(label)
        val current = compose.onNode(hasText(automatic) and hasAnyAncestor(isPopup()))
        fun selectedPopupX(): Int {
            current.assertIsDisplayed().assertIsSelected()
            return compose.runOnIdle { checkNotNull(popup?.layoutParams as? WindowManager.LayoutParams).x }
        }

        trigger.performTouchInput { click(Offset(left + 8f, centerY)) }
        val leftX = selectedPopupX()
        current.performClick()
        compose.onNode(isPopup()).assertDoesNotExist()
        trigger.performTouchInput { click(Offset(right - 8f, centerY)) }
        assertTrue(selectedPopupX() > leftX)
        current.performClick()
        compose.onNode(isPopup()).assertDoesNotExist()

        trigger.performTouchInput {
            down(Offset(right - 8f, centerY))
            cancel()
        }
        compose.onNode(isPopup()).assertDoesNotExist()
        trigger.performSemanticsAction(SemanticsActions.Expand)
        assertEquals(leftX, selectedPopupX())
    }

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
