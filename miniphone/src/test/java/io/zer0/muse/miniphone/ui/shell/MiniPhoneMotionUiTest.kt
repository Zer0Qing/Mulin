package io.zer0.muse.miniphone.ui.shell

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import io.zer0.muse.miniphone.ui.theme.miniPhoneMotionEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MiniPhoneMotionUiTest {

    private val scale = TestMotionScale()

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(effectContext = scale)

    @Test
    fun predictiveBackReversesInPlaceAndReturnsToLauncherOnlyOnCommit() {
        render()
        select(MiniPhoneTab.MESSAGES)
        val title = compose.onNodeWithTag(MiniPhoneTags.PAGE_TITLE)
        val restingLeft = title.getBoundsInRoot().left
        val dispatcher = compose.activity.onBackPressedDispatcher

        compose.runOnIdle { dispatcher.dispatchOnBackStarted(backEvent(0f)) }
        compose.runOnIdle { dispatcher.dispatchOnBackProgressed(backEvent(0.75f)) }
        val furthestLeft = title.getBoundsInRoot().left
        assertTrue(furthestLeft > restingLeft)
        compose.runOnIdle { dispatcher.dispatchOnBackProgressed(backEvent(0.25f)) }
        val reversedLeft = title.getBoundsInRoot().left
        assertTrue(reversedLeft < furthestLeft && reversedLeft > restingLeft)

        compose.runOnIdle { dispatcher.dispatchOnBackCancelled() }
        assertEquals(restingLeft, title.getBoundsInRoot().left)
        compose.onNodeWithTag(MiniPhoneTags.EMPTY_THREADS).assertExists()

        compose.runOnIdle { dispatcher.onBackPressed() }
        title.assertDoesNotExist()
        compose.onNodeWithTag(MiniPhoneTags.launcher(MiniPhoneApps.launcher.first())).assertExists()
    }

    @Test
    fun zeroScaleRapidTabChangesShowOnlyTheTargetAtItsFinalPosition() {
        scale.scaleFactor = 0f
        render()
        select(MiniPhoneTab.MESSAGES)
        val title = compose.onNodeWithTag(MiniPhoneTags.PAGE_TITLE)
        val restingLeft = title.getBoundsInRoot().left

        compose.mainClock.autoAdvance = false
        repeat(3) {
            MiniPhoneTab.entries.forEach { tab ->
                val target = compose.onNodeWithTag(MiniPhoneTags.tab(tab))
                clickOnPausedClock(target)
                target.assertIsSelected()
                assertEquals(restingLeft, title.getBoundsInRoot().left)
                if (tab == MiniPhoneTab.MESSAGES) {
                    compose.onNodeWithTag(MiniPhoneTags.EMPTY_THREADS).assertExists()
                } else {
                    compose.onNodeWithTag(MiniPhoneTags.EMPTY_THREADS).assertDoesNotExist()
                }
            }
        }
    }

    @Test
    fun rapidRoleSelectionUpdatesSemanticsWithoutMovingTheRow() {
        render(ShellUiState(contactSections = contactSectionsOf(listOf(MpCharacter(id = "role", name = "A")))))
        select(MiniPhoneTab.MESSAGES)
        compose.onNodeWithTag(MiniPhoneTags.GROUP_CREATE_ENTRY).performClick()
        val role = compose.onNodeWithTag(MiniPhoneTags.groupPick("role"))
        val bounds = role.getBoundsInRoot()

        compose.mainClock.autoAdvance = false
        clickOnPausedClock(role)
        role.assertIsOn()
        clickOnPausedClock(role)
        role.assertIsOff()
        assertEquals(bounds, role.getBoundsInRoot())
    }

    private fun clickOnPausedClock(node: SemanticsNodeInteraction) {
        node.performClick()
        // 暂停帧时钟时先发布点击写入的状态，再让下一帧重组。
        compose.runOnIdle { Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun render(state: ShellUiState = ShellUiState()) {
        var motionEnabled: Boolean? = null
        compose.setContent {
            MiniPhoneTheme(darkTheme = false) {
                val enabled = miniPhoneMotionEnabled()
                SideEffect { motionEnabled = enabled }
                MiniPhoneShell(state = state)
            }
        }
        compose.runOnIdle { assertEquals(scale.scaleFactor > 0f, motionEnabled) }
    }

    private fun select(tab: MiniPhoneTab) {
        compose.onNodeWithTag(MiniPhoneTags.tab(tab)).performClick()
    }

    private fun backEvent(progress: Float): BackEventCompat = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)

    private class TestMotionScale : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
}
