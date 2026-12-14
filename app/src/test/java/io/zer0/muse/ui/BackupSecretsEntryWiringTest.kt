package io.zer0.muse.ui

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
        assertTrue(cloudPage.contains("exportToCloud(includeSecrets = includeSecrets, expected = current)"))
        val upload = cloudPage.substringBefore("val outcome = if (categories.isEmpty())")
            .substringAfterLast("val current = resultOf {")
        assertTrue(upload.contains("val saved = settings.cloudBackupConfigFlow.first()"))
        assertTrue(upload.contains("saved.operationConfig() != target"))
        assertTrue(upload.contains("if (current == null)"))
        assertTrue(upload.contains("return@launch"))
        assertFalse(cloudPage.contains("cloud_backup_include_secrets"))
        assertTrue(destinations.contains("data class SettingsCloudBackupRoute(val includeSecrets: Boolean = false)"))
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
