package io.zer0.muse.ui.memory

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Ux89MemorySpaceMergeDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val events = mutableListOf<String>()
    private val source = "Reading"
    private val destination = "Renamed destination"

    @Test
    fun confirmationIdentifiesSpacesAndDisclosesConsequencesBeforeMerging() {
        showDialog()

        composeRule.onNodeWithText(
            context.getString(R.string.ux89_memory_space_merge_destination, source, destination),
        ).assertIsDisplayed()
        val consequence = context.getString(R.string.audit_memory_space_delete_consequence)
        composeRule.onNodeWithText(consequence).assertIsDisplayed()
        assertEquals(2, consequence.lines().size)
        composeRule.runOnIdle { assertEquals(emptyList<String>(), events) }

        composeRule.onNodeWithText(context.getString(R.string.ux89_memory_space_merge_action)).performClick()
        composeRule.runOnIdle { assertEquals(listOf("merge"), events) }
    }

    @Test
    fun cancellingDoesNotMergeOrNavigate() {
        showDialog()

        composeRule.onNodeWithText(context.getString(R.string.common_cancel)).performClick()

        composeRule.runOnIdle { assertEquals(listOf("dismiss"), events) }
        composeRule.onNodeWithText(context.getString(R.string.ux89_memory_space_merge_title)).assertDoesNotExist()
    }

    @Test
    fun openingMemoryManagementClosesConfirmationWithoutMerging() {
        showDialog()

        composeRule.onNodeWithText(context.getString(R.string.ux89_memory_open_manager)).performClick()

        composeRule.runOnIdle { assertEquals(listOf("dismiss", "memory"), events) }
        composeRule.onNodeWithText(context.getString(R.string.ux89_memory_space_merge_title)).assertDoesNotExist()
    }

    private fun showDialog() {
        composeRule.setContent {
            MaterialTheme {
                var show by remember { mutableStateOf(true) }
                if (show) {
                    Ux89MemorySpaceMergeDialog(
                        sourceName = source,
                        destinationName = destination,
                        consequence = stringResource(R.string.audit_memory_space_delete_consequence),
                        onConfirm = {
                            events += "merge"
                            show = false
                        },
                        onDismiss = {
                            events += "dismiss"
                            show = false
                        },
                        onOpenMemory = { events += "memory" },
                    )
                }
            }
        }
    }
}
