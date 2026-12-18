package io.zer0.muse.ui.settings

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.update.UpdateChecker
import io.zer0.muse.update.UpdateNotifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdateDownloadSourceDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun sourceMatchesTheOfficialIntentAndACancelOrFailedLaunchIsRecoverable() {
        val version = UpdateChecker.ReleaseInfo("v99.1", "", "", "", 0, emptyList())
        val officialPage = Uri.parse(UpdateNotifier.OFFICIAL_DOWNLOAD_PAGE)
        val source = compose.activity.getString(
            R.string.ux91_identity_update_download_source,
            version.tagName,
            requireNotNull(officialPage.host),
        )
        val confirm = compose.activity.getString(R.string.ux91_identity_open_download_page)
        val launches = mutableListOf<Intent>()
        var fail = true
        val context = object : ContextWrapper(compose.activity) {
            override fun startActivity(intent: Intent) {
                launches += Intent(intent)
                if (fail) throw ActivityNotFoundException("Browser unavailable for fixture")
            }
        }
        val show = mutableStateOf(true)
        try {
            compose.setContent {
                MuseTheme {
                    CompositionLocalProvider(LocalContext provides context) {
                        if (show.value) UpdateDownloadDialog(version) { show.value = false }
                    }
                }
            }
            compose.onNodeWithText(source).assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.common_cancel)).performClick()
            compose.runOnIdle {
                assertFalse(show.value)
                assertEquals(0, launches.size)
                show.value = true
            }

            compose.onNodeWithText(confirm).performClick()
            compose.onNodeWithText(source).assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(1, launches.size)
                assertEquals(
                    compose.activity.getString(R.string.settings_fix_browser_failed),
                    MuseToast.message.value?.text,
                )
                fail = false
            }
            compose.onNodeWithText(confirm).performClick()
            compose.runOnIdle {
                assertFalse(show.value)
                assertEquals(listOf(officialPage, officialPage), launches.map { it.data })
                assertEquals(listOf(Intent.ACTION_VIEW, Intent.ACTION_VIEW), launches.map { it.action })
            }
        } finally {
            compose.runOnIdle { MuseToast.clear() }
        }
    }
}
