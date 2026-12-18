package io.zer0.muse.ui.screen

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.FileSizeFormatter
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StorageCacheControlTest {
    @get:Rule val compose = createComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun cacheCleanupRequiresACompletedPositiveMeasurement() {
        var bytes by mutableStateOf<Long?>(null)
        var measuring by mutableStateOf(true)
        var busy by mutableStateOf(false)
        var clicks = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    Ui106StorageUsage(
                        database = 100L.takeUnless { measuring },
                        cache = bytes.takeUnless { measuring },
                        measuring = measuring,
                    )
                    ClearCacheCard(bytes, measuring, canRun = !busy) { clicks++ }
                }
            }
        }

        val action = compose.onNodeWithText(context.getString(R.string.data_management_clear_cache))
        action.assertIsNotEnabled().assert(!hasClickAction())
        val reading = compose.onNodeWithText(context.getString(R.string.ui106_safety_reading_storage))
        reading.assertIsDisplayed()

        compose.runOnIdle { measuring = false }
        action.assertIsNotEnabled().assert(!hasClickAction())
        reading.assertDoesNotExist()

        compose.runOnIdle { bytes = 0L }
        action.assertIsNotEnabled().assert(!hasClickAction())
        compose.onNodeWithText(FileSizeFormatter.format(0L)).assertIsDisplayed()

        compose.runOnIdle { bytes = 300L }
        action.assertIsEnabled().assert(hasClickAction()).performClick()
        compose.runOnIdle {
            assertEquals(1, clicks)
            busy = true
        }
        action.assertIsNotEnabled().assert(!hasClickAction())

        compose.runOnIdle {
            busy = false
            measuring = true
        }
        action.assertIsNotEnabled().assert(!hasClickAction())
        reading.assertIsDisplayed()
    }
}
