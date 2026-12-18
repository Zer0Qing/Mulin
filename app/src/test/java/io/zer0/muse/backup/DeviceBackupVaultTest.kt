package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataInputStream
import java.io.File

class DeviceBackupVaultTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun onlyArchivedVersionsCanBeDeleted() {
        assertTrue(CloudBackupService.isArchiveName("muse-backup-20261212-010203.json"))
        assertFalse(CloudBackupService.isArchiveName("muse-backup-latest.json"))
        assertFalse(CloudBackupService.isArchiveName("muse-backup-sub/other.json"))
        assertFalse(CloudBackupService.isArchiveName("muse-device-backup-head.json"))
        val s3 = CloudBackupConfig(type = "s3", s3Bucket = "a", s3KeyPrefix = "versions")
        assertTrue(s3.destinationId() != s3.copy(s3Bucket = "b").destinationId())
        assertTrue(s3.destinationId() != s3.copy(s3AccessKey = "other").destinationId())
    }

    @Test
    fun recoveryPreviewDoesNotEnrollAndInvitationStillWorksAfterRestart() = runBlocking {
        val storage = Store()
        val owner = vault(storage, files.newFolder(), DeviceBackupIdentity.generateRecovery())
        val guest = DeviceBackupIdentity.generateRecovery()
        val directory = files.newFolder()
        val kit = owner.newRecoveryKit()
        val first = owner.prepareNewVault(kit) { it.write("preview".encodeToByteArray()) }
        assertTrue(owner.pendingCollectionTime(first) > 0L)
        assertTrue(owner.publishPending(first) is DeviceBackupPublishResult.Published)
        assertEquals("preview", restore(vault(storage, directory, guest), kit))
        val restarted = vault(storage, directory, guest)
        assertNull(restarted.localView().manifest)
        val change = DeviceBackupAccessChange.Authorize(guest.public, guest.public.fingerprint)
        val grant = owner.prepareChange(change) { error("unexpected collection") }
        assertEquals(0L, owner.pendingCollectionTime(grant))
        assertTrue(owner.publishPending(grant) is DeviceBackupPublishResult.Published)
        val invite = owner.createInvitation(guest.public.fingerprint)
        restarted.acceptInvitation(invite, invite.manifestSha256)
        assertEquals("preview", restore(restarted))
    }

    @Test
    fun legacyDeviceStateIsBoundOnlyToOriginalDestination() {
        val root = files.newFolder()
        val legacy = File(root, "device-cloud-backup").apply { mkdirs() }
        val first = CloudBackupConfig(type = "webdav", webdavUsername = "fixture", webdavUrl = "fixture")
        assertEquals(legacy, deviceStateDirectory(root, first))
        assertTrue(legacy != deviceStateDirectory(root, first.copy(webdavPath = "/other")))
        assertTrue(legacy != deviceStateDirectory(root, first.copy(webdavUsername = "other")))
        assertEquals(legacy, deviceStateDirectory(root, first.copy(autoSync = true)))
    }

    @Test
    fun grantAndRevokeRotateTheArchiveKeyAndRejectReplayedHeadsAfterRestart() = runBlocking {
        val store = Store()
        val ownerKeys = DeviceBackupIdentity.generateRecovery()
        val otherKeys = DeviceBackupIdentity.generateRecovery()
        val ownerDirectory = files.newFolder()
        val otherDirectory = files.newFolder()
        val owner = vault(store, ownerDirectory, ownerKeys)
        val other = vault(store, otherDirectory, otherKeys)
        val kit = owner.newRecoveryKit()
        val initial = owner.prepareNewVault(kit) { it.write("initial".encodeToByteArray()) }
        val restartedOwner = vault(store, ownerDirectory, ownerKeys)
        assertEquals(initial, restartedOwner.pendingDigest())
        assertTrue(restartedOwner.publishPending(initial) is DeviceBackupPublishResult.Published)
        assertNull(restartedOwner.pendingDigest())

        val grant = DeviceBackupAccessChange.Authorize(otherKeys.public, otherKeys.public.fingerprint)
        val grantDigest = owner.prepareChange(grant) { error("Grant must preserve the cloud archive") }
        assertTrue(owner.publishPending(grantDigest) is DeviceBackupPublishResult.Published)
        val invitation = owner.createInvitation(otherKeys.public.fingerprint)
        val otherHead = other.acceptInvitation(invitation, invitation.manifestSha256)
        assertEquals(2, otherHead.manifest.devices.size)
        assertEquals("initial", restore(other))
        val oldHead = store.head()
        val oldSecret = otherHead.openArchiveKey(otherKeys).use(DeviceBackupDataKey::password)

        val revoke = owner.prepareChange(DeviceBackupAccessChange.Revoke(otherKeys.public.fingerprint)) {
            error("Revoke must preserve the cloud archive")
        }
        assertTrue(owner.publishPending(revoke) is DeviceBackupPublishResult.Published)
        val newHead = owner.refresh()
        assertEquals(listOf(ownerKeys.public), newHead.manifest.devices.map { it.identity })
        assertEquals("initial", restore(owner))
        assertTrue(runCatching { restore(other) }.isFailure)
        assertTrue(runCatching { decrypt(store, newHead, oldSecret) }.isFailure)
        assertEquals("initial", decrypt(store, otherHead, oldSecret))

        val forgedManifest = newHead.manifest.copy(
            generation = newHead.manifest.generation + 1,
            previous = newHead.digest,
            archive = otherHead.manifest.archive,
            devices = otherHead.manifest.devices,
            author = otherKeys.public.fingerprint,
        )
        val payload = AppJson.encodeToString(forgedManifest).encodeToByteArray()
        val signed = otherKeys.sign("muse-device-backup-access-v1\n".encodeToByteArray() + payload)
        val unauthorizedHead = buildJsonObject {
            put("payload", encodeBackupBase64(payload))
            put("signature", encodeBackupBase64(signed))
        }.toString().encodeToByteArray()
        store.replay(unauthorizedHead)
        assertEquals("Backup signing device was revoked", runCatching { owner.refresh() }.exceptionOrNull()?.message)

        store.replay(oldHead)
        val restartedOther = vault(store, otherDirectory, otherKeys)
        assertTrue(runCatching { restartedOther.refresh() }.isFailure)
        assertTrue(runCatching { owner.refresh() }.isFailure)
    }

    @Test
    fun independentRecoveryKitStreamsOldSnapshotIntoAnArchiveForTheReplacementOnly() = runBlocking {
        val store = Store()
        val oldIdentity = DeviceBackupIdentity.generateRecovery()
        val newIdentity = DeviceBackupIdentity.generateRecovery()
        val source = vault(store, files.newFolder(), oldIdentity)
        val replacement = vault(store, files.newFolder(), newIdentity)
        val kit = DeviceBackupRecoveryKit.decode(source.newRecoveryKit().encode())
        val initial = source.prepareNewVault(kit) { it.write("irreplaceable archive".encodeToByteArray()) }
        assertTrue(source.publishPending(initial) is DeviceBackupPublishResult.Published)
        val otherKit = DeviceBackupRecoveryKit.create(oldIdentity.public)
        assertTrue(runCatching { restore(replacement, otherKit) }.isFailure)
        assertEquals("irreplaceable archive", restore(replacement, kit))

        val recovery = replacement.prepareRecovery(kit)
        assertTrue(replacement.publishPending(recovery) is DeviceBackupPublishResult.Published)
        assertEquals(listOf(newIdentity.public), replacement.refresh().manifest.devices.map { it.identity })
        assertEquals("irreplaceable archive", restore(replacement))
        assertTrue(runCatching { restore(source) }.isFailure)
    }

    @Test
    fun lostPublicationReceiptSurvivesProcessRestartAndAnotherAuthorizedDeviceAdvancingTheHead() = runBlocking {
        val store = Store()
        val ownerKey = DeviceBackupIdentity.generateRecovery()
        val otherKey = DeviceBackupIdentity.generateRecovery()
        val ownerFiles = files.newFolder()
        val owner = vault(store, ownerFiles, ownerKey)
        val other = vault(store, files.newFolder(), otherKey)
        val initial = owner.prepareNewVault(owner.newRecoveryKit()) { it.write(1) }
        assertTrue(owner.publishPending(initial) is DeviceBackupPublishResult.Published)
        val granted = owner.prepareChange(DeviceBackupAccessChange.Authorize(otherKey.public, otherKey.public.fingerprint)) { it.write(2) }
        assertTrue(owner.publishPending(granted) is DeviceBackupPublishResult.Published)
        val invitation = owner.createInvitation(otherKey.public.fingerprint)
        assertTrue(runCatching { other.acceptInvitation(invitation, "0".repeat(64)) }.isFailure)
        other.acceptInvitation(invitation, invitation.manifestSha256)

        val pending = owner.prepareChange(DeviceBackupAccessChange.Refresh) { it.write(3) }
        store.loseNextHeadReadAfterWrite = true
        assertEquals(DeviceBackupPublishResult.HeadNotVerified, owner.publishPending(pending))
        assertEquals(pending, owner.pendingDigest())
        val advanced = other.prepareChange(DeviceBackupAccessChange.Refresh) { it.write(4) }
        assertTrue(other.publishPending(advanced) is DeviceBackupPublishResult.Published)

        val restarted = vault(store, ownerFiles, ownerKey)
        assertTrue(restarted.publishPending(pending) is DeviceBackupPublishResult.Published)
        assertNull(restarted.pendingDigest())
        assertEquals("\u0004", restore(restarted))
        assertEquals(4, store.snapshotWrites)
    }

    @Test
    fun invalidSignaturesAndARevokedDeviceCannotExtendTheVerifiedChain() = runBlocking {
        val store = Store()
        val founder = DeviceBackupIdentity.generateRecovery()
        val outsider = DeviceBackupIdentity.generateRecovery()
        val vault = vault(store, files.newFolder(), founder)
        val kit = vault.newRecoveryKit()
        val initial = vault.prepareNewVault(kit) { it.write(1) }
        assertTrue(vault.publishPending(initial) is DeviceBackupPublishResult.Published)
        val checkpoint = vault.refresh()
        val initialBytes = store.head()
        store.replay(
            initialBytes.copyOf().apply {
                this[size - 4] = if (this[size - 4] == 'A'.code.toByte()) 'B'.code.toByte() else 'A'.code.toByte()
            },
        )
        assertTrue(runCatching { vault.refresh() }.isFailure)
        store.replay(initialBytes)
        val wrong = DeviceBackupAccessChange.Authorize(outsider.public, "0".repeat(64))
        assertTrue(runCatching { vault.prepareChange(wrong) { error("unauthorized writer ran") } }.isFailure)
        assertNull(vault.pendingDigest())
        val forged = DeviceBackupBlob(java.util.UUID.randomUUID(), 100, "0".repeat(64))
        val rejected = DeviceBackupDataKey.create().use { key ->
            runCatching {
                DeviceBackupVerifiedHead.create(
                    canonicalBackupUuid(kit.vaultId),
                    checkpoint,
                    forged,
                    outsider,
                    listOf(outsider.public),
                    kit.keys.public,
                    key,
                )
            }.isFailure
        }
        assertTrue(rejected)
        assertFalse(founder.public.fingerprint == outsider.public.fingerprint)
    }

    @Test
    fun malformedRecoveryFilesDoNotEchoPrivateInputInErrors() {
        val sample = "{\"keys\":{\"recipientPrivateKey\":\"fixture-private-input\""
        val error = runCatching { DeviceBackupRecoveryKit.decode(sample.encodeToByteArray()) }.exceptionOrNull()
        assertEquals("Invalid backup recovery key file", error?.message)
        assertNull(error?.cause)
    }

    @Test
    fun scheduledRefreshResumesItsOwnPublicationAndLeavesManualAccessChangesForConfirmation() = runBlocking {
        val store = Store()
        val owner = DeviceBackupIdentity.generateRecovery()
        val guest = DeviceBackupIdentity.generateRecovery()
        val directory = files.newFolder()
        val vault = vault(store, directory, owner)
        val initial = vault.prepareNewVault(vault.newRecoveryKit()) { it.write(1) }
        assertTrue(vault.publishPending(initial) is DeviceBackupPublishResult.Published)

        val manual = vault.prepareChange(DeviceBackupAccessChange.Authorize(guest.public, guest.public.fingerprint)) { it.write(2) }
        assertNull(vault.prepareScheduledRefresh { error("Manual authorization must stay pending") })
        assertEquals(manual, vault.localView().pendingDigest)
        vault.discardPending(manual)
        assertNull(vault.pendingDigest())

        val automatic = requireNotNull(vault.prepareScheduledRefresh { it.write(3) })
        store.loseNextHeadReadAfterWrite = true
        assertEquals(DeviceBackupPublishResult.HeadNotVerified, vault.publishPending(automatic))
        val restarted = vault(store, directory, owner)
        assertTrue(runCatching { restarted.discardPending(automatic) }.isFailure)
        assertEquals(automatic, restarted.prepareScheduledRefresh { error("Scheduled archive should be reused") })
        assertTrue(restarted.publishPending(automatic) is DeviceBackupPublishResult.Published)
        assertEquals(2, store.snapshotWrites)
        assertEquals(listOf(owner.public), restarted.refresh().manifest.devices.map { it.identity })
    }

    private fun vault(store: Store, path: File, keys: DeviceBackupIdentity) = DeviceBackupVault(
        path,
        DeviceBackupPublication(store),
    ) { keys }

    private suspend fun restore(vault: DeviceBackupVault, kit: DeviceBackupRecoveryKit? = null): String {
        val destination = files.newFile()
        val password = vault.downloadForRestore(destination, kit)
        return destination.inputStream().use { decrypt(it, password) }
    }

    private fun decrypt(store: Store, head: DeviceBackupVerifiedHead, password: String): String =
        store.snapshot(head.manifest.archive.blob()).inputStream().use { decrypt(it, password) }

    private fun decrypt(encrypted: java.io.InputStream, password: String): String {
        DataInputStream(encrypted).readFully(ByteArray(5))
        return FramedBackupCrypto.decryptingStream(encrypted, password).use { it.readBytes().decodeToString() }
    }

    private class Store : DeviceBackupObjectStore {
        private val files = mutableMapOf<String, ByteArray>()
        var loseNextHeadReadAfterWrite = false
        var snapshotWrites = 0
            private set
        private var failHeadRead = false

        fun head(): ByteArray = requireNotNull(files[DeviceBackupPublication.HEAD_NAME]).copyOf()
        fun replay(bytes: ByteArray) {
            files[DeviceBackupPublication.HEAD_NAME] = bytes.copyOf()
        }
        fun snapshot(blob: DeviceBackupBlob) = requireNotNull(files[blob.name]).copyOf()

        override suspend fun readHead(name: String): BackupHeadRead {
            if (name == DeviceBackupPublication.HEAD_NAME && failHeadRead) {
                failHeadRead = false
                return BackupHeadRead.Unavailable
            }
            val bytes = files[name] ?: return BackupHeadRead.Absent
            return BackupHeadRead.Stored(bytes.copyOf(), revision(bytes))
        }

        override suspend fun writeHead(name: String, body: ByteArray, expected: BackupObjectRevision): BackupObjectWrite {
            val previous = files[name]?.let(::revision) ?: BackupObjectRevision.Absent
            if (previous != expected) return BackupObjectWrite.Conflict
            files[name] = body.copyOf()
            if (name == DeviceBackupPublication.HEAD_NAME && loseNextHeadReadAfterWrite) {
                loseNextHeadReadAfterWrite = false
                failHeadRead = true
            }
            return BackupObjectWrite.Written
        }

        override suspend fun writeSnapshot(snapshot: DeviceBackupBlob, file: File): BackupObjectWrite {
            if (snapshot.name in files) return BackupObjectWrite.Conflict
            files[snapshot.name] = file.readBytes()
            snapshotWrites++
            return BackupObjectWrite.Written
        }

        override suspend fun readSnapshot(snapshot: DeviceBackupBlob, target: File?): Boolean {
            val bytes = files[snapshot.name] ?: return false
            if (bytes.size.toLong() != snapshot.bytes || Hashing.sha256Hex(bytes) != snapshot.sha256) return false
            target?.writeBytes(bytes)
            return true
        }

        override suspend fun deleteProbe(name: String): Boolean = files.remove(name) != null

        private fun revision(bytes: ByteArray) = BackupObjectRevision.Stored("\"${Hashing.sha256Hex(bytes)}\"")
    }
}
