package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.backup.BackupImportMode
import io.zer0.muse.backup.BackupImportSummary
import io.zer0.muse.backup.BackupRestoreChoice
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.PortableBackupPreview
import io.zer0.muse.backup.PreparedBackupImport
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w320dp-h680dp-mdpi")
class SettingsRestorePreviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    private val service = mockk<BackupService> {
        coEvery { inspectSelectiveRestore(any()) } returns emptyMap()
    }
    private var restored: BackupRestoreChoice? = null
    private var dismissed = false

    private fun open(local: Boolean, legacy: Boolean = false, settingsOnly: Boolean = false, scoped: Boolean = false) {
        val preview = PortableBackupPreview(
            exportedAt = null,
            counts = BackupImportSummary(sessions = if (settingsOnly) 0 else 2),
            isLegacy = legacy,
            hasSettings = settingsOnly,
            settingsOnly = settingsOnly,
            selectiveOnly = scoped,
        )
        val prepared = PreparedBackupImport(temp.newFile(), preview, password = null)
        compose.setContent {
            MuseTheme {
                PreparedRestoreDialog(prepared, service, allowCopyMerge = local, onDismiss = { dismissed = true }) {
                    restored = it
                }
            }
        }
    }

    private fun node(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

    @Test
    fun localFileKeepsMergeAndRequiresASecondExplicitAction() {
        open(local = true)
        node(R.string.ui106_safety_review_restore).assertIsNotEnabled()
        node(R.string.settings_backup_import_mode_merge).performScrollTo().performClick()
        node(R.string.ui106_safety_review_restore).performClick()
        node(R.string.settings_backup_merge_confirm).assertIsDisplayed()
        assertNull(restored)
        node(R.string.settings_backup_merge_confirm_action).performClick()
        assertEquals(BackupImportMode.MERGE, restored?.mode)
    }

    @Test
    fun cloudHasNoWholeFileMergeAndBackingOutDoesNotRestore() {
        open(local = false)
        node(R.string.settings_backup_import_mode_merge).assertDoesNotExist()
        node(R.string.settings_backup_import_mode_overwrite).performScrollTo().performClick()
        node(R.string.ui106_safety_review_restore).performClick()
        node(R.string.settings_backup_overwrite_confirm).performScrollTo().assertIsDisplayed()
        node(R.string.ui106_safety_back_to_scope).performClick()
        node(R.string.common_cancel).performClick()
        assertEquals(true, dismissed)
        assertNull(restored)
    }

    @Test
    fun oldSettingsFileDoesNotClaimAFullDatabaseOverwrite() {
        open(local = true, legacy = true, settingsOnly = true)
        node(R.string.settings_backup_restore_settings_notice).assertIsDisplayed()
        node(R.string.settings_backup_preview_legacy).assertDoesNotExist()
        node(R.string.ui106_safety_review_restore).performClick()
        node(R.string.settings_backup_restore_settings_action).assertIsDisplayed()
        node(R.string.settings_backup_overwrite_confirm).assertDoesNotExist()
        assertNull(restored)
    }

    @Test
    fun emptyScopedFileCannotOfferWholeBackupActions() {
        open(local = true, scoped = true)
        node(R.string.settings_backup_import_mode_overwrite).assertDoesNotExist()
        node(R.string.settings_backup_import_mode_merge).assertDoesNotExist()
        node(R.string.ui106_safety_review_restore).assertIsNotEnabled()
        assertNull(restored)
    }
}
