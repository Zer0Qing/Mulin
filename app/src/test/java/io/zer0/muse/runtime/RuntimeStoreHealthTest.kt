package io.zer0.muse.runtime

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class RuntimeStoreHealthTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `health requires rootfs node npm and all proot libraries`() {
        val rootfs = temporaryFolder.newFolder("rootfs")
        val native = temporaryFolder.newFolder("native")
        createRequiredRootfs(rootfs)
        createRequiredNative(native)

        val ready = RuntimeStore.inspectHealth(rootfs, native, "r1")
        assertTrue(ready is RuntimeHealth.Ready)

        File(native, "libandroid-shmem.so").delete()
        val broken = RuntimeStore.inspectHealth(rootfs, native, "r1")
        when (broken) {
            is RuntimeHealth.Ready -> throw AssertionError("Expected a missing native library")
            is RuntimeHealth.Broken -> assertEquals(listOf("native/libandroid-shmem.so"), broken.missingPaths)
        }
    }

    @Test
    fun `health rejects missing node and unsafe revision components`() {
        val rootfs = temporaryFolder.newFolder("missing-rootfs")
        val native = temporaryFolder.newFolder("complete-native")
        createRequiredNative(native)

        val health = RuntimeStore.inspectHealth(rootfs, native, "r2")

        when (health) {
            is RuntimeHealth.Ready -> throw AssertionError("Expected missing rootfs paths")
            is RuntimeHealth.Broken -> assertTrue(health.missingPaths.contains("rootfs/usr/local/bin/node"))
        }
        assertTrue(RuntimeStore.isSafeRevision("r2.1"))
        assertTrue(!RuntimeStore.isSafeRevision("../r2"))
        assertTrue(!RuntimeStore.isSafeRevision("r2/other"))
    }

    @Test
    fun `abandoned generation leaves current intact and same revision replacement permits rollback`() = runBlocking {
        val native = temporaryFolder.newFolder("generation-native")
        createRequiredNative(native)
        val store = RuntimeStore(temporaryFolder.newFolder("generation-files")) { native }
        val id = RuntimeId.UBUNTU_NODE
        val old = File(store.dirFor(id), "r1")
        createRequiredRootfs(old)
        store.markReady(id, "r1", 1)
        val generation = "generation-${UUID.randomUUID()}"
        val staging = File(store.dirFor(id), generation).apply { mkdirs() }
        File(staging, "unpacked-part").writeText("incomplete")

        store.cleanupGeneration(id, generation)

        assertFalse(staging.exists())
        assertEquals(old, store.installDir(id, "r1"))
        assertTrue(store.state(id) is RuntimeState.Ready)

        createRequiredRootfs(staging)
        store.markReady(id, "r1", 2, generation)
        store.cleanupGeneration(id, generation)
        store.pruneOld(id, "r1")
        assertEquals(staging, store.installDir(id, "r1"))
        assertTrue(store.rollback(id).isSuccess)
        assertEquals(old, store.installDir(id, "r1"))
    }

    @Test
    fun failedProbePreservesPointerHomeAndAllPublishedVersions() = runBlocking {
        val native = temporaryFolder.newFolder("libraries")
        createRequiredNative(native)
        val store = RuntimeStore(temporaryFolder.newFolder("files")) { native }
        val id = RuntimeId.UBUNTU_NODE
        val directories = (1..4).map { revision ->
            val folder = File(store.dirFor(id), "generation-" + UUID.randomUUID())
            createRequiredRootfs(folder)
            if (revision == 1) File(folder, "root").mkdir()
            if (revision == 4) File(folder, "usr/bin/python3").writeText("fixture")
            store.markReady(id, "r$revision", 42, folder.name)
            folder
        }
        val original = store.pointerFile(id).readText()
        assertTrue((store.state(id) as? RuntimeState.Ready)?.hasPython == true)
        assertTrue(store.rollback(id) { _, _ -> false }.isFailure)
        assertEquals(original, store.pointerFile(id).readText())
        store.pruneOld(id, "r4")
        directories.forEach { store.cleanupGeneration(id, it.name) }
        assertTrue(directories.all(File::isDirectory))
        assertEquals(24L, store.retainedBytes(id))
        assertTrue(store.rollback(id) { target, version -> target == directories[2] && version == "r3" }.isSuccess)
        assertTrue((store.state(id) as? RuntimeState.Ready)?.hasPython == false)
        assertEquals(File(directories.first(), "root"), store.guestHome(id))
    }

    @Test
    fun importCleanupKeepsTheResumableCopyAndUnrelatedFiles() = runBlocking {
        val files = temporaryFolder.newFolder("imports-files")
        val store = RuntimeStore(files) { files }
        val id = RuntimeId.UBUNTU_NODE
        val imports = File(store.rootDir(), "imports").apply { mkdirs() }
        val unrelated = File(imports, "personal.tar.gz").apply { writeText("keep") }
        val external = File(files, "import-r1-11.tar.gz").apply { writeText("keep") }
        val copy = File(imports, "import-r1-11.tar.gz").apply { writeText("bad") }
        val retry = RuntimeInstallOperation(
            "fixture",
            id.manifestKey,
            "x86_64",
            "r1",
            RuntimeInstallPhase.FAILED_RETRYABLE,
            archivePath = copy.absolutePath,
            kind = RuntimeInstallKind.LOCAL_ARCHIVE,
            updatedAt = 0,
        )
        assertTrue(store.hasInstallFiles(id))
        store.releaseImport(copy.absolutePath, retry)
        assertTrue(copy.isFile)
        store.releaseImport(copy.absolutePath, retry.copy(phase = RuntimeInstallPhase.CANCELLED))
        assertTrue(copy.isFile)
        store.releaseImport(copy.absolutePath, retry.copy(phase = RuntimeInstallPhase.FAILED_PERMANENT))
        assertFalse(copy.exists())
        assertFalse(store.hasInstallFiles(id))
        copy.writeText("bad")
        store.releaseImport(external.absolutePath, null)
        store.uninstall(id)
        assertFalse(copy.exists())
        assertTrue(unrelated.isFile && external.isFile)
    }

    private fun createRequiredRootfs(root: File) {
        listOf(
            "usr/local/bin/node",
            "usr/local/lib/node_modules/npm/bin/npm-cli.js",
            "usr/bin/.keep",
            "tmp/.keep",
        ).forEach { path ->
            File(root, path).apply {
                parentFile?.mkdirs()
                writeText("ok")
            }
        }
    }

    private fun createRequiredNative(root: File) {
        listOf("libmuse_proot.so", "libmuse_proot_loader.so", "libtalloc.so", "libandroid-shmem.so")
            .forEach { File(root, it).writeText("bin") }
    }
}
