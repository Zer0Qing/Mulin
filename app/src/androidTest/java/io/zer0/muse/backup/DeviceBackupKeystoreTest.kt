package io.zer0.muse.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.Hashing
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceBackupKeystoreTest {
    @Test
    fun keystoreIdentityReopensAndUnwrapsTheSameArchiveKey() {
        val device = AndroidDeviceBackupIdentity.open()
        val recovery = DeviceBackupIdentity.generateRecovery()
        val vault = UUID.randomUUID()
        val archive = DeviceBackupBlob(UUID.randomUUID(), 100, "1".repeat(64))
        DeviceBackupDataKey.create().use { original ->
            val manifest = DeviceBackupVerifiedHead.create(vault, null, archive, device, listOf(device.public), recovery.public, original)
            val head = DeviceBackupVerifiedHead.anchor(manifest, vault, Hashing.sha256Hex(manifest))
            val reopened = AndroidDeviceBackupIdentity.open()
            assertEquals(device.public.fingerprint, reopened.public.fingerprint)
            head.openArchiveKey(reopened).use { assertEquals(original.password(), it.password()) }
            head.openArchiveKey(recovery).use { assertEquals(original.password(), it.password()) }
            assertTrue(runCatching { reopened.exportRecoveryKeys() }.isFailure)
        }
    }
}
