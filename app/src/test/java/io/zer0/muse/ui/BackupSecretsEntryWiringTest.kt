package io.zer0.muse.ui

import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.CloudBackupConfig
import io.zer0.muse.ui.navigation.SettingsCloudBackupRoute
import io.zer0.muse.ui.settings.BackupAction
import io.zer0.muse.ui.settings.BackupOperations
import io.zer0.muse.ui.settings.uploadIfVerified
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BackupSecretsEntryWiringTest {
    @Test
    fun manualCloudBackupUsesOuterChoiceAndDirectEntryDefaultsOff() {
        val backupSection = source("ui/settings/BackupSection.kt")
        val cloudPage = source("ui/settings/CloudBackupPage.kt")
        val destinations = source("ui/navigation/MuseDestinations.kt")

        assertTrue(backupSection.contains("var includeSecrets by rememberSaveable { mutableStateOf(false) }"))
        assertTrue(backupSection.contains("onOpenCloudBackup(includeSecrets)"))
        val navigation = source("ui/navigation/SettingsNavGraph.kt")
        assertTrue(navigation.contains("SettingsCloudBackupRoute(includeSecrets)"))
        assertTrue(navigation.contains("includeSecrets = route.includeSecrets"))
        assertTrue(cloudPage.contains("uploadIfVerified(current, includeSecrets) { verifiedTarget, selectedSecrets ->"))
        assertTrue(cloudPage.contains("exportToCloud(includeSecrets = selectedSecrets, expected = verifiedTarget)"))
        val upload = cloudPage.substringBefore("val outcome = uploadIfVerified(current, includeSecrets)")
            .substringAfterLast("val current = resultOf {")
        assertTrue(upload.contains("val saved = settings.cloudBackupConfigFlow.first()"))
        assertTrue(upload.contains("saved.operationConfig() != target"))
        val guard = cloudPage.substringAfter("internal suspend fun BackupRun.uploadIfVerified(")
        assertTrue(guard.indexOf("if (current == null) return null") in 0 until guard.indexOf("beginTransfer()"))
        val refusal = cloudPage.substringAfter("if (current == null || outcome == null) {", "").substringBefore("}")
        assertTrue(refusal.contains("ux89_cloud_config_changed"))
        val password = cloudPage.substringAfter("BackupService.CloudBackupOutcome.PASSWORD_UNAVAILABLE ->", "")
            .substringBefore("BackupService.CloudBackupOutcome.NOT_CONFIGURED")
        assertTrue(password.contains("if (includeSecrets && !current.backupPasswordSet)"))
        assertTrue(password.contains("cloud_backup_provider_secrets_require_password"))
        assertTrue(password.contains("settings_backup_password_unavailable"))
        assertTrue(refusal.contains("return@start"))
        assertFalse(cloudPage.contains("cloud_backup_include_secrets"))
        assertTrue(destinations.contains("data class SettingsCloudBackupRoute(val includeSecrets: Boolean = false)"))
    }

    @Test
    fun rejectedPreflightDoesNotStartTransferAndVerifiedEntryKeepsTheRouteChoice() = runTest {
        val host = BackupOperations(this)
        val config = CloudBackupConfig()
        val choices = mutableListOf<Boolean>()
        val transfer: suspend (CloudBackupConfig, Boolean) -> BackupService.CloudBackupOutcome = { verified, choice ->
            assertSame(config, verified)
            choices += choice
            BackupService.CloudBackupOutcome.SUCCESS
        }
        host.start(BackupAction.CLOUD_BACKUP, "fixture") {
            assertNull(uploadIfVerified(null, true, transfer))
            assertTrue(checking)
        }
        assertTrue(choices.isEmpty())
        for (route in listOf(SettingsCloudBackupRoute(true), SettingsCloudBackupRoute(false), SettingsCloudBackupRoute())) {
            host.start(BackupAction.CLOUD_BACKUP, "fixture") {
                assertEquals(BackupService.CloudBackupOutcome.SUCCESS, uploadIfVerified(config, route.includeSecrets, transfer))
                assertFalse(checking)
            }
        }
        assertEquals(listOf(true, false, false), choices)
    }

    @Test
    fun localExportConfirmsBeforeCreateDocumentAndRequiresEncryptionForSecrets() {
        val section = source("ui/settings/BackupSection.kt")
        val dialog = source("ui/settings/BackupScopeDialog.kt")
        val service = source("backup/BackupService.kt")
        val confirmed = section.substringAfter("if (exportScopeVisible)")
            .substringBefore("pendingImportUri?.let")
        assertTrue(confirmed.indexOf("pendingExport = request") in 0 until confirmed.indexOf("launchExport()"))
        assertTrue(dialog.contains("settings_backup_plaintext_export_message"))
        assertTrue(dialog.contains("password.length >= 8"))
        assertTrue(section.contains("startExport(uri, request, pendingExportSecrets)"))
        assertTrue(service.contains("require(!includeSecrets || (categories.isEmpty() && password.length >= 8))"))
    }

    private fun source(relative: String): String = File("src/main/java/io/zer0/muse/$relative").readText()
}
