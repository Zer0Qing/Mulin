package io.zer0.muse.backup

import io.zer0.common.Hashing
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DeviceBackupPublicationTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun s3SignsConditionalWritesAndRetryReusesTheVerifiedSnapshot() = runBlocking {
        val objects = BackupServer()
        MockWebServer().use { server ->
            server.dispatcher = objects
            val publication = publication(server, "s3")
            val (blob, local) = encrypted("s3 fixture")
            val head = pointer(blob)
            val published = publication.publish(blob, local, BackupObjectRevision.Absent, head)
            assertTrue(published is DeviceBackupPublishResult.Published)
            assertTrue(publication.publish(blob, local, BackupObjectRevision.Absent, head) is DeviceBackupPublishResult.Published)
            assertArrayEquals(head, objects.contents("/backup/private/${DeviceBackupPublication.HEAD_NAME}"))
            assertArrayEquals(head, publication.readManifest(Hashing.sha256Hex(head)))

            val upload = objects.recorded.single { it.method == "PUT" && it.path?.endsWith(blob.name) == true }
            assertEquals("*", upload.getHeader("If-None-Match"))
            assertEquals(blob.sha256, upload.getHeader("x-amz-content-sha256"))
            assertTrue(upload.getHeader("Authorization").orEmpty().contains(";if-none-match;"))
            val headWrites = objects.recorded.filter { it.method == "PUT" && it.path?.endsWith(DeviceBackupPublication.HEAD_NAME) == true }
            assertEquals(1, headWrites.size)
            assertEquals("*", headWrites.single().getHeader("If-None-Match"))
        }
    }

    @Test
    fun aCorruptArchivedManifestKeepsTheHeadUnpublished() = runBlocking {
        val objects = BackupServer()
        MockWebServer().use { server ->
            server.dispatcher = objects
            val publication = publication(server, "webdav")
            val (blob, file) = encrypted("manifest fixture")
            val head = pointer(blob)
            val digest = Hashing.sha256Hex(head)
            val name = DeviceBackupPublication.manifestName(digest)
            objects.seed("/dav/private/$name", "{\"tampered\":true}".encodeToByteArray())
            assertEquals(
                DeviceBackupPublishResult.ManifestNotVerified,
                publication.publish(blob, file, BackupObjectRevision.Absent, head),
            )
            assertEquals(BackupHeadRead.Absent, publication.readHead())
            assertEquals(null, publication.readManifest(digest))
        }
    }

    @Test
    fun webdavAllowsOnlyOneOfTwoConcurrentUpdatesAgainstTheSameHead() = runBlocking {
        val objects = BackupServer()
        MockWebServer().use { server ->
            server.dispatcher = objects
            val firstDevice = publication(server, "webdav")
            val secondDevice = publication(server, "webdav")
            val (firstBlob, firstFile) = encrypted("initial backup")
            val published = firstDevice.publish(firstBlob, firstFile, BackupObjectRevision.Absent, pointer(firstBlob))
            val baseline = requireNotNull(published as? DeviceBackupPublishResult.Published).head.revision
            assertEquals(baseline, (secondDevice.readHead() as? BackupHeadRead.Stored)?.revision)

            val (leftBlob, leftFile) = encrypted("left")
            val (rightBlob, rightFile) = encrypted("right")
            objects.headRace = CountDownLatch(2)
            val left = async { firstDevice.publish(leftBlob, leftFile, baseline, pointer(leftBlob)) }
            val right = async { secondDevice.publish(rightBlob, rightFile, baseline, pointer(rightBlob)) }
            val outcomes = listOf(left.await(), right.await())
            assertEquals(1, outcomes.count { it is DeviceBackupPublishResult.Published })
            assertEquals(1, outcomes.count { it == DeviceBackupPublishResult.Conflicted })
            assertEquals(2, objects.recorded.count { it.getHeader("If-Match") == baseline.etag })
            val final = requireNotNull(firstDevice.readHead() as? BackupHeadRead.Stored)
            val winner = outcomes.filterIsInstance<DeviceBackupPublishResult.Published>().single()
            assertArrayEquals(winner.head.bytes, final.bytes)
        }
    }

    @Test
    fun ignoredPreconditionsAndWeakEtagsNeverAllowTheRealHeadToBeOverwritten() = runBlocking {
        val objects = BackupServer(ignoreConditions = true)
        MockWebServer().use { server ->
            server.dispatcher = objects
            val publication = publication(server, "webdav")
            val (blob, local) = encrypted("unsupported provider")
            assertEquals(
                DeviceBackupPublishResult.ConditionalWriteUnavailable,
                publication.publish(blob, local, BackupObjectRevision.Absent, pointer(blob)),
            )
            assertEquals(BackupHeadRead.Absent, publication.readHead())
            assertFalse(objects.recorded.any { it.path?.endsWith(blob.name) == true })
            objects.seed("/dav/private/${DeviceBackupPublication.HEAD_NAME}", pointer(blob))
            objects.weakEtag = true
            assertEquals(BackupHeadRead.Unavailable, publication.readHead())
            assertEquals(
                DeviceBackupPublishResult.HeadNotVerified,
                publication.publish(blob, local, BackupObjectRevision.Absent, pointer(blob)),
            )
        }
    }

    @Test
    fun corruptSnapshotReadBackCannotAdvanceHeadOrReplaceGoodLocalDownload() = runBlocking {
        val objects = BackupServer()
        MockWebServer().use { server ->
            server.dispatcher = objects
            val publication = publication(server, "s3")
            val (blob, local) = encrypted("encrypted backup")
            objects.corruptReads = true
            assertEquals(
                DeviceBackupPublishResult.SnapshotNotVerified,
                publication.publish(blob, local, BackupObjectRevision.Absent, pointer(blob)),
            )
            assertEquals(BackupHeadRead.Absent, publication.readHead())
            val target = files.newFile().apply { writeText("existing") }
            assertFalse(publication.downloadVerified(blob, target))
            assertEquals("existing", target.readText())

            objects.corruptReads = false
            assertTrue(publication.publish(blob, local, BackupObjectRevision.Absent, pointer(blob)) is DeviceBackupPublishResult.Published)
            assertTrue(publication.downloadVerified(blob, target))
            assertArrayEquals(local.readBytes(), target.readBytes())
            assertEquals(2, objects.recorded.count { it.method == "PUT" && it.path?.endsWith(blob.name) == true })
        }
    }

    @Test
    fun unboundedHeadAndAmbiguousUploadDoNotReportFalseSuccess() = runBlocking {
        val objects = BackupServer()
        MockWebServer().use { server ->
            server.dispatcher = objects
            val publication = publication(server, "webdav")
            val (blob, local) = encrypted("next")
            val path = "/dav/private/${DeviceBackupPublication.HEAD_NAME}"
            objects.seed(path, ByteArray(DEVICE_BACKUP_HEAD_LIMIT + 1))
            assertEquals(BackupHeadRead.Unavailable, publication.readHead())
            objects.remove(path)
            objects.ambiguousHeadResponse = true
            val recovered = publication.publish(blob, local, BackupObjectRevision.Absent, pointer(blob))
            assertTrue(recovered is DeviceBackupPublishResult.Published)
            assertArrayEquals(pointer(blob), (publication.readHead() as? BackupHeadRead.Stored)?.bytes)
        }
    }

    @Test
    fun rejectsPlaintextAndDoesNotFollowRedirectsWithBackupCredentials() = runBlocking {
        MockWebServer().use { server ->
            MockWebServer().use { other ->
                val publication = publication(server, "webdav")
                val plaintext = files.newFile().apply { writeText("unencrypted local archive") }
                val blob = DeviceBackupBlob.inspect(UUID.randomUUID(), plaintext)
                val rejected = runCatching { publication.publish(blob, plaintext, BackupObjectRevision.Absent, pointer(blob)) }
                assertTrue(rejected.exceptionOrNull() is IllegalStateException)
                assertEquals(0, server.requestCount)

                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/different")))
                assertEquals(BackupHeadRead.Unavailable, publication.readHead())
                assertEquals(0, other.requestCount)
            }
        }
    }

    private fun encrypted(text: String): Pair<DeviceBackupBlob, File> {
        val local = files.newFile()
        FramedBackupCrypto.encryptingStream(local.outputStream(), "test-vault-archive-secret").use { it.write(text.encodeToByteArray()) }
        return DeviceBackupBlob.inspect(UUID.randomUUID(), local) to local
    }

    private fun pointer(blob: DeviceBackupBlob) = "{\"snapshot\":\"${blob.id}\",\"sha256\":\"${blob.sha256}\"}".encodeToByteArray()

    private fun publication(server: MockWebServer, type: String): DeviceBackupPublication = requireNotNull(
        CloudBackupService(OkHttpClient()).deviceBackupPublication(
            CloudBackupConfig(
                type = type,
                s3Endpoint = server.url("/").toString(),
                s3Bucket = "backup",
                s3Region = "fixture-region",
                s3AccessKey = "fixture-key",
                s3SecretKey = "fixture-secret",
                s3KeyPrefix = "private",
                webdavUrl = server.url("/dav").toString(),
                webdavUsername = "fixture-user",
                webdavPassword = "fixture-pass",
                webdavPath = "/private/",
            ),
        ),
    )

    private class BackupServer(private val ignoreConditions: Boolean = false) : Dispatcher() {
        private val storage = mutableMapOf<String, ByteArray>()
        val recorded = java.util.concurrent.CopyOnWriteArrayList<RecordedRequest>()

        @Volatile var headRace: CountDownLatch? = null

        @Volatile var corruptReads = false

        @Volatile var weakEtag = false

        @Volatile var ambiguousHeadResponse = false

        fun seed(name: String, bytes: ByteArray) = synchronized(storage) { storage[name] = bytes }
        fun remove(name: String) = synchronized(storage) { storage.remove(name) }
        fun contents(name: String) = synchronized(storage) { storage[name] }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = requireNotNull(request.path)
            recorded += request
            if (request.method == "PUT" && path.endsWith(DeviceBackupPublication.HEAD_NAME)) {
                headRace?.let { latch ->
                    latch.countDown()
                    check(latch.await(10, TimeUnit.SECONDS))
                }
            }
            return synchronized(storage) {
                when (request.method) {
                    "MKCOL" -> MockResponse().setResponseCode(405)
                    "DELETE" -> MockResponse().setResponseCode(if (storage.remove(path) != null) 204 else 404)
                    "GET" -> read(path)
                    "PUT" -> put(path, request)
                    else -> MockResponse().setResponseCode(405)
                }
            }
        }

        private fun read(path: String): MockResponse {
            val original = storage[path] ?: return MockResponse().setResponseCode(404)
            val content = if (corruptReads && path.endsWith(".menc")) original.copyOf().also { it[0] = 0 } else original
            val tag = if (weakEtag) "W/${etag(original)}" else etag(original)
            return MockResponse().setHeader("ETag", tag).setChunkedBody(Buffer().write(content), 2048)
        }

        private fun put(path: String, request: RecordedRequest): MockResponse {
            val current = storage[path]
            val match = request.getHeader("If-Match")
            if (!ignoreConditions && request.getHeader("If-None-Match") == "*" && current != null) {
                return MockResponse().setResponseCode(412)
            }
            if (!ignoreConditions && match != null && (current == null || match != etag(current))) {
                return MockResponse().setResponseCode(412)
            }
            storage[path] = request.body.clone().readByteArray()
            return MockResponse().setResponseCode(
                if (ambiguousHeadResponse && path.endsWith(DeviceBackupPublication.HEAD_NAME)) 503 else 201,
            )
        }

        private fun etag(bytes: ByteArray) = "\"${Hashing.sha256Hex(bytes).take(16)}\""
    }
}
