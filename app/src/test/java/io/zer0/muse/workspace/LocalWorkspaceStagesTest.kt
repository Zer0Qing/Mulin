package io.zer0.muse.workspace

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.UserDefinedFileAttributeView
import java.util.concurrent.ConcurrentHashMap

class LocalWorkspaceStagesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun store(records: File): LocalWorkspaceStages = LocalWorkspaceStages(records, ConcurrentHashMap.newKeySet())

    private fun writePartial(stage: LocalWorkspaceStages.Stage): Path {
        val path = stage.content.resolve("partial.txt")
        store(requireNotNull(stage.record.parentFile)).inventory(stage).file(path) {
            it.write(java.nio.ByteBuffer.wrap("partial".toByteArray()))
        }
        return path
    }

    @Test
    fun `first workspace listing after a restart reclaims a recorded stage`() = runTest {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val running = store(records)
        val stage = running.begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val partial = writePartial(stage)
        val userFolder = Files.createDirectory(root.resolve(".muse-copy-ordinary"))

        assertEquals(listOf(userFolder.fileName.toString()), LocalWorkspaceFs(root.toFile(), running).list("").map { it.name })
        assertTrue(Files.exists(partial))

        val reopened = LocalWorkspaceFs(root.toFile(), store(records))
        assertEquals(listOf(userFolder.fileName.toString()), reopened.list("").map { it.name })
        assertFalse(Files.exists(stage.directory))
        assertFalse(stage.record.exists())
    }

    @Test
    fun `recovery after publication keeps published files`() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val content = writePartial(stage).parent
        val published = Files.move(content, root.resolve("published"))

        store(records).recover(root) {}

        assertEquals("partial", published.resolve("partial.txt").toFile().readText())
        assertFalse(Files.exists(stage.directory))
        assertFalse(stage.record.exists())
    }

    @Test
    fun `recovery drops an interrupted file write and preserves its destination`() = runTest {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val original = root.resolve("report.txt").toFile().apply { writeText("previous") }
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        stage.content.toFile().writeText("partial")
        val reopened = LocalWorkspaceFs(root.toFile(), store(records))

        assertEquals(listOf("report.txt"), reopened.list("").map { it.name })
        assertEquals("previous", original.readText())
        assertFalse(Files.exists(stage.directory))
        assertFalse(stage.record.exists())

        assertEquals(5L, reopened.writeStream("report.txt", "retry".byteInputStream(), maxBytes = 100))
        assertEquals("retry", original.readText())
        assertTrue(records.list().orEmpty().isEmpty())
    }

    @Test
    fun `unverified owner and other roots keep their files and records`() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val other = temporary.newFolder("other").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val partial = writePartial(stage)
        val restarted = store(records)

        restarted.recover(other) {}
        assertTrue(Files.exists(partial))
        stage.directory.resolve(".owner").toFile().writeText("different marker")
        restarted.recover(root) {}

        assertTrue(Files.exists(partial))
        assertTrue(stage.record.exists())
    }

    @Test
    fun `an empty original stage is reclaimed after its marker was removed`() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        assumeTrue(
            stage.fileKey != null || Files.getFileStore(stage.directory)
                .supportsFileAttributeView(UserDefinedFileAttributeView::class.java),
        )
        if (stage.type == LocalWorkspaceStages.ContentType.FILE) requireNotNull(stage.proof).removeFile(stage.content)
        else Files.delete(stage.content)
        Files.delete(stage.directory.resolve(".owner"))

        store(records).recover(root) {}

        assertFalse(Files.exists(stage.directory))
        assertFalse(stage.record.exists())
    }

    @Test
    fun `long parent paths preserve ownership after marker deletion`() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        // Include the generated stage name in the path budget of the underlying attribute stream.
        val padding = (245 - root.toString().length - "/.muse-copy-/".length - 36).coerceAtLeast(1)
        val parent = Files.createDirectory(root.resolve("p".repeat(padding)))
        val stage = store(records).begin(root, parent, LocalWorkspaceStages.ContentType.FILE)
        assumeTrue(stage.fileKey != null || Files.getFileStore(stage.directory)
            .supportsFileAttributeView(UserDefinedFileAttributeView::class.java))
        if (stage.type == LocalWorkspaceStages.ContentType.FILE) requireNotNull(stage.proof).removeFile(stage.content)
        else Files.delete(stage.content)
        Files.delete(stage.directory.resolve(".owner"))

        store(records).recover(root) {}

        assertFalse(Files.exists(stage.directory))
        assertFalse(stage.record.exists())
        assertTrue(Files.isDirectory(parent))
    }

    @Test
    fun `existing owner attributes remain usable and conflicting proofs are refused`() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView(UserDefinedFileAttributeView::class.java))
        val stages = store(records)
        val stage = stages.begin(root, root, LocalWorkspaceStages.ContentType.FILE).copy(fileKey = null)
        val attributes = Files.getFileAttributeView(stage.directory, UserDefinedFileAttributeView::class.java)
        if (stage.type == LocalWorkspaceStages.ContentType.FILE) requireNotNull(stage.proof).removeFile(stage.content)
        else Files.delete(stage.content)
        Files.delete(stage.directory.resolve(".owner"))
        attributes.write("muse.workspace-stage-owner", java.nio.ByteBuffer.wrap(stage.owner.toByteArray()))
        attributes.write("museOwner", java.nio.ByteBuffer.wrap("wrong".toByteArray()))

        stages.complete(stage)
        assertTrue(Files.isDirectory(stage.directory))
        assertTrue(stage.record.exists())

        attributes.delete("museOwner")
        stages.complete(stage)
        assertFalse(Files.exists(stage.directory))
        assertFalse(stage.record.exists())
    }

    @Test
    fun `an empty replacement stage is retained when it has no owner proof`() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val original = Files.move(stage.directory, root.resolve("original-stage"))
        Files.createDirectory(stage.directory)

        store(records).recover(root) {}

        assertTrue(Files.isDirectory(stage.directory))
        assertTrue(Files.exists(original.resolve(".owner")))
        assertTrue(stage.record.exists())
    }

    @Test
    fun registeredReplacementCannotBePublishedOverPrevious() {
        replacedBeforePublication(registered = true, existing = true)
    }

    @Test
    fun registeredReplacementCannotBePublishedAsNew() {
        replacedBeforePublication(registered = true, existing = false)
    }

    @Test
    fun unregisteredReplacementCannotBePublishedOrCleaned() {
        replacedBeforePublication(registered = false, existing = true)
    }

    private fun replacedBeforePublication(registered: Boolean, existing: Boolean) {
        val root = temporary.newFolder("workspace")
        val records = temporary.newFolder("records")
        val fs = if (registered) LocalWorkspaceFs(root, store(records)) else LocalWorkspaceFs(root)
        val target = File(root, "report")
        if (existing) target.writeText("previous")
        lateinit var replacement: File
        val failure = runCatching {
            fs.writeConfirmedText(target.name, "pending".toByteArray(), existing, {}) {
                val entry = root.listFiles().orEmpty().single { it.name.startsWith(".muse-") }
                replacement = if (registered) File(entry, "content") else entry
                Files.move(replacement.toPath(), root.resolve("detached").toPath())
                replacement.writeText("foreign")
            }
        }.exceptionOrNull()
        assertTrue(failure is WorkspaceIoException)
        if (existing) assertEquals("previous", target.readText()) else assertFalse(target.exists())
        assertEquals("pending", File(root, "detached").readText())
        assertEquals("foreign", replacement.readText())
        if (registered) {
            assertEquals(1, records.list().orEmpty().size)
            store(records).recover(root.toPath()) {}
            assertEquals("foreign", replacement.readText())
        }
    }

    @Test
    fun completedStageNeverDeletesAnIdenticalReplacement() {
        swappedContent(restart = false)
    }

    @Test
    fun recoveryNeverDeletesAnIdenticalReplacement() {
        swappedContent(restart = true)
    }

    private fun swappedContent(restart: Boolean) {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val running = store(records)
        val stage = running.begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        stage.content.toFile().writeText("identical")
        Files.move(stage.content, root.resolve("detached"))
        stage.content.toFile().writeText("identical")
        if (restart) store(records).recover(root) {} else running.complete(stage)
        assertTrue(Files.isRegularFile(stage.content))
        assertEquals("identical", stage.content.toFile().readText())
        assertTrue(Files.exists(stage.directory.resolve(".owner")))
        assertTrue(stage.record.exists())
    }

    @Test
    fun cancellationCannotDeleteAReplacedContentPath() = runTest {
        val root = temporary.newFolder("workspace")
        val records = temporary.newFolder("records")
        val fs = LocalWorkspaceFs(root, store(records))
        val target = File(root, "report").apply { writeText("previous") }
        lateinit var replacement: File
        val input = object : java.io.ByteArrayInputStream(byteArrayOf(7)) {
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (available() > 0) return super.read(bytes, offset, length)
                replacement = File(root.listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }, "content")
                Files.move(replacement.toPath(), root.resolve("detached").toPath())
                replacement.writeText("foreign")
                throw CancellationException("cancel")
            }
        }
        val failure = runCatching { fs.writeStream(target.name, input, 10) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals("previous", target.readText())
        assertTrue(replacement.isFile)
        assertEquals("foreign", replacement.readText())
        assertEquals(1, records.list().orEmpty().size)
    }

    @Test
    fun recoveryDoesNotWalkAReplacedContentDirectory() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        writePartial(stage)
        Files.move(stage.content, root.resolve("detached"))
        val foreign = Files.createDirectory(stage.content).resolve("user.txt").toFile().apply { writeText("foreign") }
        store(records).recover(root) {}
        assertTrue(foreign.isFile)
        assertEquals("foreign", foreign.readText())
        assertTrue(stage.record.exists())
    }

    @Test
    fun directoryPublicationRejectsReplacementAtTheFinalCheck() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val source = Files.createDirectory(root.resolve("source"))
        source.resolve("inside").toFile().writeText("pending")
        val target = root.resolve("target")
        var replaced: File? = null
        var completeChecks = 0
        val failure = runCatching {
            copyLocalWorkspaceDirectory(source, target, store(records), root) {
                val stage = root.toFile().listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }
                val content = stage.resolve("content")
                // The first check at full length precedes EOF, the next one follows stream closure.
                if (content.resolve("inside").length() == 7L && ++completeChecks == 2) {
                    Files.move(content.toPath(), root.resolve("detached"))
                    replaced = Files.createDirectory(content.toPath()).resolve("foreign").toFile().apply { writeText("foreign") }
                }
            }
        }.exceptionOrNull()
        assertTrue(replaced?.isFile == true || Files.exists(target.resolve("foreign")))
        assertTrue("failure=$failure", failure is WorkspaceIoException)
        assertFalse(Files.exists(target))
        assertEquals("foreign", requireNotNull(replaced).readText())
        assertEquals("pending", source.resolve("inside").toFile().readText())
    }

    @Test
    fun recoveryRejectsCopiedAttributesAndKeepsTheRecord() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        stage.content.toFile().writeText("same")
        val original = Files.move(stage.content, root.resolve("detached"))
        Files.copy(original, stage.content, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
        assertFalse(Files.isSameFile(original, stage.content))
        store(records).recover(root) {}
        assertTrue(Files.isRegularFile(stage.content))
        assertTrue(stage.record.exists())
    }

    @Test
    fun recoveryDoesNotDeleteLegacyUnboundContent() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        stage.content.toFile().writeText("unverified")
        val json = kotlinx.serialization.json.Json.parseToJsonElement(stage.record.readText())
        val fields = requireNotNull(json as? kotlinx.serialization.json.JsonObject)
        stage.record.writeText(kotlinx.serialization.json.JsonObject(fields - "proof").toString())
        store(records).recover(root) {}
        assertTrue(Files.isRegularFile(stage.content))
        assertTrue(stage.record.exists())
    }

    @Test
    fun publicationRejectsAChangedOwnerEvenWithTheOriginalContent() {
        val root = temporary.newFolder("workspace")
        val records = temporary.newFolder("records")
        val target = File(root, "report").apply { writeText("previous") }
        val fs = LocalWorkspaceFs(root, store(records))
        val failure = runCatching {
            fs.writeConfirmedText(target.name, "pending".toByteArray(), true, {}) {
                val stage = root.listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }
                File(stage, ".owner").writeText("foreign")
            }
        }.exceptionOrNull()
        assertTrue(failure is WorkspaceIoException)
        assertEquals("previous", target.readText())
        assertEquals(1, records.list().orEmpty().size)
    }

    @Test
    fun publicationCannotReplaceTheTargetWithADirectory() {
        val root = temporary.newFolder("workspace")
        val records = temporary.newFolder("records")
        val fs = LocalWorkspaceFs(root, store(records))
        val target = File(root, "new-file")
        lateinit var foreign: File
        val failure = runCatching {
            fs.writeConfirmedText(target.name, "pending".toByteArray(), false, {}) {
                val stage = root.listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }
                val content = stage.toPath().resolve("content")
                Files.move(content, root.toPath().resolve("detached"))
                foreign = Files.createDirectory(content).resolve("foreign").toFile().apply { writeText("kept") }
            }
        }.exceptionOrNull()
        assertTrue(failure is WorkspaceIoException)
        assertFalse(target.exists())
        assertEquals("kept", foreign.readText())
        assertEquals(1, records.list().orEmpty().size)
    }

    @Test
    fun recoveryRechecksContentAfterTheLastCancellationCallback() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        stage.content.toFile().writeText("owned")
        var checks = 0
        store(records).recover(root) {
            if (++checks == 4) {
                Files.delete(stage.content)
                Files.write(stage.content, "foreign".toByteArray())
            }
        }
        assertTrue(checks >= 4)
        assertTrue(Files.isRegularFile(stage.content))
        assertEquals("foreign", stage.content.toFile().readText())
        assertTrue(stage.record.exists())
    }

    @Test
    fun missingOrReplacedWitnessDoesNotProveOwnership() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        val witness = stage.proof?.witness(stage.content)
        if (witness != null) {
            Files.move(witness, root.resolve("detached-link"))
            Files.write(witness, byteArrayOf(9))
        } else {
            Files.move(stage.content, root.resolve("detached"))
            Files.createFile(stage.content)
        }
        store(records).recover(root) {}
        assertTrue(Files.isRegularFile(stage.content))
        if (witness != null) assertArrayEquals(byteArrayOf(9), Files.readAllBytes(witness))
        assertTrue(stage.record.exists())
    }

    @Test
    fun directoryCopyRefusesPreexistingChildAndLeavesItUntouched() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val source = Files.createDirectory(root.resolve("src"))
        Files.write(source.resolve("item"), byteArrayOf(1))
        val records = temporary.newFolder("records")
        var foreign: Path? = null
        val failure = runCatching {
            copyLocalWorkspaceDirectory(source, root.resolve("out"), store(records), root) {
                if (foreign == null) {
                    val stage = root.toFile().listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }
                    foreign = Files.write(stage.toPath().resolve("content/item"), byteArrayOf(9))
                }
            }
        }.exceptionOrNull()
        assertTrue(failure != null)
        assertFalse(Files.exists(root.resolve("out")))
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(requireNotNull(foreign)))
        assertEquals(1, records.listFiles().orEmpty().count { it.name.endsWith(".json") })
        store(records).recover(root) {}
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(requireNotNull(foreign)))
    }

    @Test fun unknownChildCannotBePublished() = mutateBeforeFinalCheck("extra")
    @Test fun sameNameReplacementCannotBePublished() = mutateBeforeFinalCheck("swap")
    @Test fun replacedParentCannotBePublished() = mutateBeforeFinalCheck("parent")
    @Test fun cancellationCannotRemoveForeignChild() = mutateBeforeFinalCheck("cancel")
    @Test fun independentCopyCannotPublishUnknownChild() = mutateBeforeFinalCheck("extra", false)

    private fun mutateBeforeFinalCheck(change: String, registered: Boolean = true) {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val source = Files.createDirectories(root.resolve("src/sub")).parent
        Files.write(source.resolve("sub/item"), byteArrayOf(5))
        var end = 0
        var foreign: Path? = null
        val error = runCatching {
            copyLocalWorkspaceDirectory(source, root.resolve("out"), if (registered) store(records) else null, root) {
                val stage = root.toFile().listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }
                val sub = stage.toPath().resolve("content/sub")
                val item = sub.resolve("item")
                if (item.toFile().length() == 1L && ++end == 2) {
                    foreign = when (change) {
                        "extra", "cancel" -> Files.write(sub.resolve("other"), byteArrayOf(9))
                        "swap" -> {
                            Files.move(item, root.resolve("original"))
                            Files.write(item, byteArrayOf(9))
                        }
                        "parent" -> {
                            Files.move(sub, root.resolve("original"))
                            Files.createDirectory(sub)
                            Files.write(item, byteArrayOf(9))
                        }
                        else -> error("Unexpected test input")
                    }
                    if (change == "cancel") throw CancellationException("cancel staged copy")
                }
            }
        }.exceptionOrNull()
        assertTrue(foreign != null)
        if (change == "cancel") assertTrue(error is CancellationException) else assertTrue(error != null)
        assertFalse(Files.exists(root.resolve("out")))
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(requireNotNull(foreign)))
        if (registered) {
            store(records).recover(root) {}
            assertArrayEquals(byteArrayOf(9), Files.readAllBytes(requireNotNull(foreign)))
        }
    }

    @Test
    fun recoveryRefusesUnknownChildrenEvenWithAValidRoot() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val foreign = Files.write(stage.content.resolve("foreign"), byteArrayOf(9))
        store(records).recover(root) {}
        assertTrue(Files.isRegularFile(foreign))
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(foreign))
        assertTrue(stage.record.exists())
    }

    @Test
    fun replacingBothPublicNamesCannotAuthorizeDeletion() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        val ref = stage.proof?.witness(stage.content)
        Files.move(stage.content, root.resolve("original"))
        Files.write(stage.content, byteArrayOf(9))
        if (ref != null && ref.parent == stage.directory) {
            Files.delete(ref)
            Files.createLink(ref, stage.content)
        }
        store(records).recover(root) {}
        assertTrue(Files.isRegularFile(stage.content))
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(stage.content))
        assertTrue(stage.record.exists())
    }

    @Test
    fun injectedChildLinkCannotRedirectAWritingCopy() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val source = Files.createDirectory(root.resolve("src"))
        Files.write(source.resolve("item"), byteArrayOf(1))
        val victim = Files.write(root.resolve("private-victim"), byteArrayOf(9))
        val records = temporary.newFolder("records")
        var link: Path? = null
        val failure = runCatching {
            copyLocalWorkspaceDirectory(source, root.resolve("out"), store(records), root) {
                if (link == null) {
                    val stage = root.toFile().listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }
                    link = Files.createLink(stage.toPath().resolve("content/item"), victim)
                }
            }
        }.exceptionOrNull()
        assertTrue(link != null)
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(victim))
        assertTrue(failure != null)
        assertTrue(Files.isSameFile(victim, requireNotNull(link)))
        assertFalse(Files.exists(root.resolve("out")))
    }

    @Test
    fun restartRechecksTheSameNamedChildAgainstThePrivateJournal() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stages = store(records)
        val stage = stages.begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val manifest = stages.inventory(stage)
        val child = stage.content.resolve("item")
        manifest.file(child) { it.write(java.nio.ByteBuffer.wrap(byteArrayOf(1))) }
        Files.move(child, root.resolve("saved-original"))
        Files.write(child, byteArrayOf(1))
        store(records).recover(root) {}
        assertArrayEquals(byteArrayOf(1), Files.readAllBytes(child))
        assertTrue(stage.record.exists())
        assertTrue(Files.isRegularFile(stage.directory.resolve(".owner")))
    }

    @Test
    fun recoveryWithInterruptedJournalKeepsTheEntireTree() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stages = store(records)
        val stage = stages.begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val child = writePartial(stage)
        val journal = requireNotNull(records.parentFile).resolve("workspace-stage-proof").resolve(stage.record.name + ".entries")
        assertTrue(journal.isFile)
        journal.appendText("{")
        store(records).recover(root) {}
        assertEquals("partial", child.toFile().readText())
        assertTrue(stage.record.exists())
        assertTrue(journal.exists())
    }

    @Test
    fun restartingAfterPartialCleanupReclaimsOnlyProvenEntries() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stages = store(records)
        val stage = stages.begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val manifest = stages.inventory(stage)
        val parent = stage.content.resolve("nested")
        manifest.directory(parent)
        manifest.file(parent.resolve("first")) { it.write(java.nio.ByteBuffer.wrap(byteArrayOf(1))) }
        manifest.file(parent.resolve("second")) { it.write(java.nio.ByteBuffer.wrap(byteArrayOf(2))) }
        Files.delete(parent.resolve("second"))
        store(records).recover(root) {}
        assertFalse(Files.exists(stage.directory))
        assertFalse(stage.record.exists())
    }

    @Test
    fun recoveryDoesNotDeleteAnyKnownSiblingWhenOneChildIsForeign() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stages = store(records)
        val stage = stages.begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val child = writePartial(stage)
        val other = Files.write(stage.content.resolve("other"), byteArrayOf(8))
        store(records).recover(root) {}
        assertEquals("partial", child.toFile().readText())
        assertArrayEquals(byteArrayOf(8), Files.readAllBytes(other))
        assertTrue(stage.record.exists())
    }

    @Test
    fun recoveryRechecksParentIdentityAfterTheCallback() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stages = store(records)
        val stage = stages.begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val manifest = stages.inventory(stage)
        val dir = stage.content.resolve("sub")
        val item = dir.resolve("item")
        manifest.directory(dir)
        manifest.file(item) { it.write(java.nio.ByteBuffer.wrap(byteArrayOf(5))) }
        var step = 0
        store(records).recover(root) {
            if (++step == 6) {
                Files.move(dir, root.resolve("detached"))
                Files.createDirectory(dir)
                Files.write(item, byteArrayOf(9))
            }
        }
        assertTrue(step >= 6)
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(item))
        assertTrue(stage.record.exists())
    }

    @Test
    fun replacingAParentBeforeCreatingTheFirstChildCannotRedirectOutput() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val src = Files.createDirectories(root.resolve("src/sub")).parent
        Files.write(src.resolve("sub/item"), byteArrayOf(7))
        var foreign: Path? = null
        val failure = runCatching {
            copyLocalWorkspaceDirectory(src, root.resolve("out"), store(records), root) {
                val stage = root.toFile().listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }
                val sub = stage.toPath().resolve("content/sub")
                if (foreign == null && Files.isDirectory(sub)) {
                    Files.move(sub, root.resolve("detached"))
                    foreign = Files.createDirectory(sub)
                }
            }
        }.exceptionOrNull()
        assertTrue(failure != null)
        assertTrue(Files.isDirectory(requireNotNull(foreign)))
        assertFalse(Files.exists(requireNotNull(foreign).resolve("item")))
        assertFalse(Files.exists(root.resolve("out")))
    }

    @Test
    fun deniedPrivateAnchorCannotBeReplacedByTwoLocalAliases() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stages = store(records)
        val stage = stages.begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        val ref = requireNotNull(stage.proof).witness(stage.content)
        if (ref != null) {
            assertFalse(ref.startsWith(root))
            Files.delete(ref)
        }
        Files.move(stage.content, root.resolve("detached"))
        Files.write(stage.content, byteArrayOf(7))
        val local = Files.createLink(stage.directory.resolve(".ref-fake"), stage.content)
        store(records).recover(root) {}
        assertArrayEquals(byteArrayOf(7), Files.readAllBytes(stage.content))
        assertTrue(Files.isSameFile(local, stage.content))
        assertTrue(stage.record.exists())
    }

    @Test
    fun nestedSuccessPublishesOnlyTheSourceNames() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val source = Files.createDirectories(root.resolve("source/one/two")).parent.parent
        repeat(64) { index -> Files.write(source.resolve("one/two/item-$index"), byteArrayOf(index.toByte())) }
        Files.createDirectory(source.resolve("empty"))
        copyLocalWorkspaceDirectory(source, root.resolve("result"), store(records), root) {}
        val nested = root.resolve("result/one/two")
        assertEquals(64, nested.toFile().list().orEmpty().size)
        repeat(64) { index -> assertArrayEquals(byteArrayOf(index.toByte()), Files.readAllBytes(nested.resolve("item-$index"))) }
        assertTrue(Files.isDirectory(root.resolve("result/empty")))
        assertTrue(records.list().orEmpty().isEmpty())
        assertTrue(requireNotNull(records.parentFile).resolve("workspace-stage-proof").list().orEmpty().isEmpty())
    }

    @Test
    fun changedJournalBeforePublicationCannotAuthorizeAMove() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val source = Files.createDirectory(root.resolve("src"))
        Files.write(source.resolve("item"), byteArrayOf(1))
        var changed = false
        val error = runCatching {
            copyLocalWorkspaceDirectory(source, root.resolve("out"), store(records), root) {
                val journal = requireNotNull(records.parentFile).resolve("workspace-stage-proof").listFiles()
                    .orEmpty().singleOrNull { it.name.endsWith(".entries") }
                if (!changed && journal != null) {
                    changed = true
                    journal.appendText("{")
                }
            }
        }.exceptionOrNull()
        assertTrue(changed)
        assertTrue(error != null)
        assertFalse(Files.exists(root.resolve("out")))
        assertEquals(1, records.list().orEmpty().size)
        assertArrayEquals(byteArrayOf(1), Files.readAllBytes(source.resolve("item")))
    }

    @Test
    fun privateAnchorIsNotInTheMutableWorkspace() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stages = store(records)
        val stage = stages.begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        val proof = requireNotNull(stage.proof)
        val ref = requireNotNull(proof.witness(stage.content))
        assertFalse(ref.startsWith(root))
        assertTrue(Files.isSameFile(ref, stage.content))
        val fake = Files.createLink(stage.directory.resolve(".ref-user"), stage.content)
        stages.complete(stage)
        assertTrue(Files.exists(fake))
        assertTrue(Files.exists(stage.content))
        assertTrue(stage.record.exists())
    }

    @Test
    fun absentFileStageReleasesOnlyItsOwnPrivateAnchor() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val running = store(records)
        val stage = running.begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        val ref = requireNotNull(stage.proof?.witness(stage.content))
        val other = Files.write(ref.resolveSibling(java.util.UUID.randomUUID().toString()), byteArrayOf(9))
        Files.move(stage.directory, root.resolve("detached"))
        running.complete(stage)
        assertFalse(Files.exists(ref))
        assertFalse(stage.record.exists())
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(other))
        assertTrue(Files.isRegularFile(root.resolve("detached/content")))
    }

    @Test
    fun absentStageParentReleasesAllRegisteredAnchorsAndTheJournal() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val parent = Files.createDirectory(root.resolve("parent"))
        val running = store(records)
        val stage = running.begin(root, parent, LocalWorkspaceStages.ContentType.DIRECTORY)
        val manifest = running.inventory(stage)
        repeat(3) { n -> manifest.file(stage.content.resolve("item-$n")) { it.write(java.nio.ByteBuffer.wrap(byteArrayOf(7))) } }
        val privateDir = requireNotNull(records.parentFile).resolve("workspace-stage-proof")
        assertEquals(4, privateDir.list().orEmpty().size)
        val unrelated = privateDir.resolve("unrelated.entries").apply { writeText("keep") }
        Files.move(parent, root.resolve("detached"))
        store(records).recover(root) {}
        store(records).recover(root) {}
        assertEquals(listOf(unrelated.name), privateDir.list().orEmpty().toList())
        assertEquals("keep", unrelated.readText())
        assertFalse(stage.record.exists())
        assertTrue(Files.isRegularFile(root.resolve("detached").resolve(stage.directory.fileName).resolve("content/item-2")))
    }

    @Test
    fun absentStageCleanupRetainsTheRecordUntilTheAnchorCanBeVerified() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        val ref = requireNotNull(stage.proof?.witness(stage.content))
        val held = Files.move(ref, ref.resolveSibling("held"))
        Files.createDirectory(ref)
        Files.move(stage.directory, root.resolve("detached"))
        store(records).recover(root) {}
        assertTrue(stage.record.exists())
        assertTrue(Files.isDirectory(ref))
        Files.delete(ref)
        Files.move(held, ref)
        store(records).recover(root) {}
        assertFalse(Files.exists(ref))
        assertFalse(stage.record.exists())
    }

    @Test
    fun absentTreeRetriesAnInterruptedPrivateCleanup() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val running = store(records)
        val stage = running.begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val inventory = running.inventory(stage)
        val first = stage.content.resolve("one")
        val second = stage.content.resolve("two")
        inventory.file(first) { it.write(java.nio.ByteBuffer.wrap(byteArrayOf(1))) }
        inventory.file(second) { it.write(java.nio.ByteBuffer.wrap(byteArrayOf(2))) }
        val vault = requireNotNull(records.parentFile).resolve("workspace-stage-proof")
        val blocked = vault.listFiles().orEmpty().single { Files.isSameFile(second, it.toPath()) }
        val saved = Files.move(blocked.toPath(), vault.toPath().resolve("saved"))
        Files.createDirectory(blocked.toPath())
        Files.move(stage.directory, root.resolve("detached"))
        store(records).recover(root) {}
        assertTrue(stage.record.exists())
        assertTrue(vault.resolve(stage.record.name + ".entries").isFile)
        assertTrue(blocked.isDirectory)
        Files.delete(blocked.toPath())
        Files.move(saved, blocked.toPath())
        store(records).recover(root) {}
        assertFalse(stage.record.exists())
        assertTrue(vault.list().orEmpty().isEmpty())
    }

    @Test
    fun missingWorkspaceRootReleasesOnlyTheRegisteredPrivateLink() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        val ref = requireNotNull(stage.proof?.witness(stage.content))
        val detached = Files.move(root, root.resolveSibling("detached"))
        store(records).recover(root) {}
        assertFalse(Files.exists(ref))
        assertFalse(stage.record.exists())
        assertTrue(Files.isRegularFile(detached.resolve(stage.directory.fileName).resolve("content")))
    }

    @Test
    fun privateCleanupAfterMarkerLossStillReleasesItsManifest() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val stage = store(records).begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        writePartial(stage)
        val moved = Files.move(stage.content, root.resolve("published"))
        Files.delete(stage.directory.resolve(".owner"))
        store(records).recover(root) {}
        assertFalse(stage.record.exists())
        assertFalse(Files.exists(stage.directory))
        assertTrue(requireNotNull(records.parentFile).resolve("workspace-stage-proof").list().orEmpty().isEmpty())
        assertEquals("partial", moved.resolve("partial.txt").toFile().readText())
    }

    @Test
    fun privateCleanupCanResumeAfterCancellationBetweenAnchors() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val running = store(records)
        val stage = running.begin(root, root, LocalWorkspaceStages.ContentType.DIRECTORY)
        val manifest = running.inventory(stage)
        repeat(3) { manifest.file(stage.content.resolve("item-$it")) {} }
        val vault = requireNotNull(records.parentFile).resolve("workspace-stage-proof")
        Files.move(stage.directory, root.resolve("detached"))
        val failure = runCatching {
            store(records).recover(root) {
                if (vault.list().orEmpty().size == 3) throw CancellationException("interrupt cleanup")
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertTrue(stage.record.exists())
        assertTrue(vault.resolve(stage.record.name + ".entries").isFile)
        store(records).recover(root) {}
        assertTrue(vault.list().orEmpty().isEmpty())
        assertFalse(stage.record.exists())
    }

    @Test
    fun finalMoveRejectsStageReplacementAfterVerification() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val records = temporary.newFolder("records")
        val source = Files.createDirectory(root.resolve("source"))
        val out = root.resolve("out")
        var verified = false
        var foreign: Path? = null
        val failure = runCatching {
            copyLocalWorkspaceDirectory(source, out, store(records), root) {
                val verifying = Throwable().stackTrace.any {
                    it.className.endsWith("WorkspaceCopyManifest") && it.methodName == "verify"
                }
                if (verified && !verifying && foreign == null) {
                    val stage = root.toFile().listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }
                    val content = stage.toPath().resolve("content")
                    Files.move(content, root.resolve("saved"))
                    foreign = Files.createDirectory(content).resolve("item")
                    Files.write(requireNotNull(foreign), byteArrayOf(7))
                }
                verified = verified || verifying
            }
        }.exceptionOrNull()
        assertTrue(verified)
        assertTrue(failure is WorkspaceIoException)
        assertFalse(Files.exists(out))
        assertArrayEquals(byteArrayOf(7), Files.readAllBytes(requireNotNull(foreign)))
    }

    @Test
    fun fullManifestVerificationCanBeCancelledBeforePublication() {
        val root = temporary.newFolder("workspace").toPath().toRealPath()
        val source = Files.createDirectory(root.resolve("source"))
        repeat(40) { Files.write(source.resolve("item-$it"), byteArrayOf(1)) }
        val records = temporary.newFolder("records")
        var duringVerify = 0
        val failure = runCatching {
            copyLocalWorkspaceDirectory(source, root.resolve("target"), store(records), root) {
                if (Throwable().stackTrace.any { it.className.endsWith("WorkspaceCopyManifest") && it.methodName == "verify" }) {
                    if (++duringVerify == 10) throw CancellationException("cancel verification")
                }
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(10, duringVerify)
        assertFalse(Files.exists(root.resolve("target")))
        assertEquals(40, source.toFile().list().orEmpty().size)
        assertEquals(listOf("source"), root.toFile().list().orEmpty().toList())
        assertTrue(records.list().orEmpty().isEmpty())
    }
}
