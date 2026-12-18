package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.backup.BackupExportEstimate
import io.zer0.muse.backup.BackupService
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackupScopeCopyComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun chatsAndImagesDisclosesWhichFavoritesNeedAFullBackup() {
        val service = mockk<BackupService> {
            coEvery { estimateBackup(any()) } returns BackupExportEstimate(bytes = 1024, sessions = 1, messages = 2, notes = 0)
        }
        compose.setContent {
            MuseTheme(fontSizeScale = "large") {
                BackupExportScopeDialog(service, includeSecrets = false, localFile = true, onDismiss = {}, onConfirm = {})
            }
        }

        val scope = compose.onNodeWithText("会话和图片")
        val description = compose.onNodeWithText(
            "仅备份默认助手的普通会话，以及这些会话中符合条件的收藏和小尺寸本机图片。其他收藏、文件、语音和视频需完整备份。",
        )
        description.performScrollTo().assertIsDisplayed()
        scope.performClick().assertIsOn()
        compose.onNodeWithText(compose.activity.getString(R.string.ui107_backup_review_export)).performClick()
        scope.assertIsDisplayed()
        description.assertDoesNotExist()
    }
}
