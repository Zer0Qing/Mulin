package io.zer0.muse.ui.settings

import io.zer0.muse.backup.CloudBackupConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ux89CloudBackupPolicyTest {
    private val webdav = CloudBackupConfig(
        type = "webdav",
        webdavUrl = "https://dav.example.test",
        webdavUsername = "demo-user",
    )

    @Test
    fun unconfiguredAndUnknownModesNeverLookUnencrypted() {
        assertEquals(Ux89CloudBackupFile.NOT_CONFIGURED, ux89CloudBackupFile(CloudBackupConfig(), false, false))
        assertEquals(Ux89CloudBackupFile.MODE_UNAVAILABLE, ux89CloudBackupFile(webdav, null, false))
    }

    @Test
    fun ordinaryManualAndAutomaticBackupsCanBeUnencrypted() {
        assertEquals(Ux89CloudBackupFile.UNENCRYPTED, ux89CloudBackupFile(webdav, false, false))
        assertEquals(Ux89CloudBackupFile.UNENCRYPTED, ux89CloudBackupFile(webdav.copy(autoSync = true), false, false))
        assertEquals(Ux89CloudBackupFile.UNENCRYPTED, ux89CloudBackupFile(webdav.copy(backupPassword = " "), false, false))
    }

    @Test
    fun existingPasswordEncryptsEvenWithLegacyMissingFlag() {
        val configured = webdav.copy(backupPassword = "test password")
        assertEquals(Ux89CloudBackupFile.ENCRYPTED, ux89CloudBackupFile(configured, false, false))
        assertEquals(Ux89CloudBackupFile.ENCRYPTED, ux89CloudBackupFile(configured, false, true))
    }

    @Test
    fun unavailableSavedPasswordBlocksWithOrWithoutProviderKeys() {
        val unavailable = webdav.copy(backupPasswordSet = true)
        assertEquals(Ux89CloudBackupFile.PASSWORD_UNAVAILABLE, ux89CloudBackupFile(unavailable, false, false))
        assertEquals(Ux89CloudBackupFile.PASSWORD_UNAVAILABLE, ux89CloudBackupFile(unavailable, false, true))
        assertEquals(Ux89CloudBackupFile.PASSWORD_UNAVAILABLE, ux89CloudBackupFile(unavailable.copy(backupPassword = " "), false, false))
    }

    @Test
    fun providerKeyExportCannotTakeOrdinaryUnencryptedPath() {
        assertEquals(Ux89CloudBackupFile.CREDENTIALS_REQUIRE_PASSWORD, ux89CloudBackupFile(webdav, false, true))
        assertEquals(Ux89CloudBackupFile.UNENCRYPTED, ux89CloudBackupFile(webdav, false, false))
    }

    @Test
    fun deviceVaultModeUsesItsOwnEncryptionForBothEntryPoints() {
        assertEquals(Ux89CloudBackupFile.DEVICE_ENCRYPTED, ux89CloudBackupFile(webdav, true, false))
        assertEquals(
            Ux89CloudBackupFile.DEVICE_ENCRYPTED,
            ux89CloudBackupFile(webdav.copy(backupPasswordSet = true), true, true),
        )
    }

    @Test
    fun draftPasswordHasNoEffectUntilSaved() {
        val draft = webdav.copy(backupPassword = "test password")
        assertTrue(ux89CloudDraftDirty(draft, webdav, true))
        assertEquals(Ux89CloudBackupFile.UNENCRYPTED, ux89CloudBackupFile(webdav, false, false))
        val saved = draft.ux89CloudDraftForSave(passwordEdited = true)
        assertTrue(saved.backupPasswordSet)
        assertEquals(Ux89CloudBackupFile.ENCRYPTED, ux89CloudBackupFile(saved, false, false))
    }

    @Test
    fun explicitlyClearingAFormIsDirtyAndOnlyClearingWithSaveResetsTheFlag() {
        val unavailable = webdav.copy(backupPasswordSet = true)
        assertFalse(ux89CloudDraftDirty(unavailable, unavailable, false))
        assertTrue(ux89CloudDraftDirty(unavailable, unavailable.copy(lastSyncAt = 12), true))
        assertTrue(unavailable.ux89CloudDraftForSave(passwordEdited = false).backupPasswordSet)
        val cleared = unavailable.ux89CloudDraftForSave(passwordEdited = true)
        assertFalse(cleared.backupPasswordSet)
        assertEquals(Ux89CloudBackupFile.UNENCRYPTED, ux89CloudBackupFile(cleared, false, false))
    }

    @Test
    fun backgroundScheduleAndReceiptWritesDoNotMakeTheFormDirty() {
        val background = webdav.copy(autoSync = true, autoSyncIntervalHours = 48, lastSyncAt = 123)
        assertFalse(ux89CloudDraftDirty(webdav, background, false))
        assertTrue(ux89CloudDraftDirty(webdav.copy(webdavPath = "/different/"), background, false))
    }

    @Test
    fun savedChangesThatArmAutomaticPlaintextNeedConsent() {
        val auto = webdav.copy(autoSync = true)
        val encrypted = auto.copy(backupPassword = "test password", backupPasswordSet = true)
        assertTrue(ux89CloudSaveNeedsAutoConsent(encrypted, auto, false))
        assertTrue(ux89CloudSaveNeedsAutoConsent(auto.copy(backupPasswordSet = true), auto, false))
        assertTrue(ux89CloudSaveNeedsAutoConsent(auto, auto.copy(webdavUrl = "https://new.example.test"), false))
        assertTrue(ux89CloudSaveNeedsAutoConsent(CloudBackupConfig(autoSync = true), auto, false))
    }

    @Test
    fun unrelatedEditsAndPausedScheduleDoNotNeedAnAutomaticPlaintextConfirmation() {
        val auto = webdav.copy(autoSync = true)
        val encrypted = auto.copy(backupPassword = "test password", backupPasswordSet = true)
        assertFalse(ux89CloudSaveNeedsAutoConsent(encrypted, auto, true))
        assertFalse(ux89CloudSaveNeedsAutoConsent(encrypted.copy(autoSync = false), auto, false))
        assertFalse(ux89CloudSaveNeedsAutoConsent(auto, auto.copy(webdavPassword = "new login password"), false))
        assertFalse(ux89CloudSaveNeedsAutoConsent(auto, encrypted, false))
        assertFalse(ux89CloudSaveNeedsAutoConsent(auto, auto.copy(type = "none"), false))
        assertFalse(ux89CloudSaveNeedsAutoConsent(encrypted, auto.copy(backupPasswordSet = true), false))
    }

    @Test
    fun webdavLabelShowsServiceHostAndPortWithoutCredentialMaterial() {
        val config = webdav.copy(
            webdavUrl = "https://user:password@dav.example.test:8443/token?key=value#secret",
            webdavPath = "/opaque-token/",
            webdavPassword = "test password",
        )
        assertEquals("WebDAV · dav.example.test:8443", config.ux89CloudTargetLabel("WebDAV"))
        assertEquals("WebDAV", config.copy(webdavUrl = "invalid token").ux89CloudTargetLabel("WebDAV"))
    }

    @Test
    fun s3LabelShowsBucketAndIpv6HostWithoutKeys() {
        val config = CloudBackupConfig(
            type = "s3",
            s3Endpoint = "https://[2001:db8::10]",
            s3Bucket = "demo-backups",
            s3AccessKey = "test access key",
            s3SecretKey = "test secret key",
        )
        assertEquals("S3 · [2001:db8::10] · demo-backups", config.ux89CloudTargetLabel("S3"))
        assertEquals("S3 · [2001:db8::10]", config.copy(s3Bucket = "path?query").ux89CloudTargetLabel("S3"))
    }
}
