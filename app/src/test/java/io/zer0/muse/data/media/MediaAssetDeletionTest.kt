package io.zer0.muse.data.media

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaAssetDeletionTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var database: MuseDb
    private lateinit var context: Context
    private lateinit var root: File
    private lateinit var pending: File
    private lateinit var store: MediaAssetDeletionStore

    @Before
    fun setUp() {
        val files = temporary.newFolder("files")
        val noBackup = temporary.newFolder("no-backup")
        context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getFilesDir(): File = files
            override fun getNoBackupFilesDir(): File = noBackup
        }
        root = File(files, MediaAssetStorage.ROOT_FOLDER)
        pending = File(noBackup, "media-asset-deletions")
        store = MediaAssetDeletionStore(root, pending)
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun aDatabaseFailureRestoresTheFilesBeforeReturningFailure() = runTest {
        val local = file("videos/a.mp4", "video")
        val thumb = file("thumbs/a.jpg", "thumb")
        val asset = asset("a", local, thumb)
        val dao = database.mediaGenDao()
        dao.insertAssets(listOf(asset))
        var attemptedDelete = false
        val failingDao = object : MediaGenDao by dao {
            override suspend fun deleteAsset(id: String, localPath: String, thumbnailPath: String?, createdAt: Long): Int {
                assertFalse(local.exists())
                assertFalse(thumb.exists())
                attemptedDelete = true
                throw IOException("Simulated record failure")
            }
        }

        assertEquals(MediaAssetDeleteResult.FAILED, manager(failingDao).deleteAsset(asset.id))
        assertTrue("The delete attempt must reach the database", attemptedDelete)
        assertEquals(asset, dao.getAssetById(asset.id))
        assertEquals("video", local.readText())
        assertEquals("thumb", thumb.readText())
        assertFalse("The restored files must leave no deletion journal", store.isPending(asset.id))
    }

    @Test
    fun anUnmovableFileLeavesTheRecordAndTheOtherFileInPlace() = runTest {
        val local = file("videos/a.mp4", "video")
        val blockedThumb = File(root, "thumbs/a.jpg").apply { check(mkdirs()) }
        val asset = asset("a", local, blockedThumb)
        val dao = database.mediaGenDao()
        dao.insertAssets(listOf(asset))

        assertEquals(MediaAssetDeleteResult.FAILED, manager().deleteAsset(asset.id))
        assertEquals(asset, dao.getAssetById(asset.id))
        assertEquals("video", local.readText())
        assertTrue(blockedThumb.isDirectory)
    }

    @Test
    fun reopeningRestoresAnInterruptedDeletionBeforeTheListIsShown() = runTest {
        val local = file("videos/a.mp4", "video")
        val asset = asset("a", local)
        val dao = database.mediaGenDao()
        dao.insertAssets(listOf(asset))
        store.stage(requireNotNull(store.prepare(asset.id, listOf(asset.localPath))))
        assertFalse(local.exists())

        assertEquals(listOf(asset), manager().observeAssets().first())
        assertEquals("video", local.readText())
        assertFalse(store.isPending(asset.id))
    }

    @Test
    fun reopeningFinishesCleanupWhenTheRecordWasAlreadyRemoved() = runTest {
        val local = file("videos/a.mp4", "video")
        val asset = asset("a", local)
        val dao = database.mediaGenDao()
        dao.insertAssets(listOf(asset))
        store.stage(requireNotNull(store.prepare(asset.id, listOf(asset.localPath))))
        assertEquals(1, dao.deleteAsset(asset.id, asset.localPath, null, asset.createdAt))

        assertTrue(manager().observeAssets().first().isEmpty())
        assertFalse(local.exists())
        assertFalse(store.isPending(asset.id))
    }

    @Test
    fun aReplacementAtTheOriginalPathDoesNotDiscardTheStagedFileOrTheRecord() = runTest {
        val local = file("videos/a.mp4", "original")
        val asset = asset("a", local)
        val dao = database.mediaGenDao()
        dao.insertAssets(listOf(asset))
        val deletion = requireNotNull(store.prepare(asset.id, listOf(asset.localPath)))
        store.stage(deletion)
        local.writeText("replacement")

        assertEquals(MediaAssetDeleteResult.FAILED, manager().deleteAsset(asset.id))
        assertEquals(asset, dao.getAssetById(asset.id))
        assertEquals("replacement", local.readText())
        assertEquals("original", deletion.directory.resolve("media-0").toFile().readText())
    }

    @Test
    fun deletionPreservesFilesStillReferencedByAnotherCreationOrTask() = runTest {
        val local = file("videos/a.mp4", "shared")
        val asset = asset("a", local)
        val other = asset("b", local)
        val dao = database.mediaGenDao()
        dao.insertAssets(listOf(asset, other))
        val manager = manager()

        assertEquals(MediaAssetDeleteResult.DELETED, manager.deleteAsset(asset.id))
        assertNull(dao.getAssetById(asset.id))
        assertEquals(other, dao.getAssetById(other.id))
        assertEquals("shared", local.readText())

        dao.upsertTask(
            MediaGenTaskEntity(
                id = "reference-user", kind = "VIDEO", status = "FAILED", prompt = "uses stored file",
                providerId = "fixture", modelId = "fixture", referenceImagePath = local.absolutePath,
                createdAt = 3, updatedAt = 3,
            ),
        )
        assertEquals(MediaAssetDeleteResult.DELETED, manager.deleteAsset(other.id))
        assertNull(dao.getAssetById(other.id))
        assertEquals("shared", local.readText())
    }

    @Test
    fun deletingCreationsPreservesImagesAndVideosStillInChat() = runTest {
        val image = file("images/shared.png", "picture")
        val video = file("videos/shared.mp4", "movie")
        val imageAsset = asset("image", image).copy(kind = "IMAGE", mimeType = "image/png")
        val videoAsset = asset("video", video)
        val dao = database.mediaGenDao()
        dao.insertAssets(listOf(imageAsset, videoAsset))
        database.sessionDao().insert(SessionEntity("chat", "Chat history", 1L, 1L))
        database.messageDao().upsert(
            MessageEntity(
                id = "message",
                sessionId = "chat",
                role = "ASSISTANT",
                content = "",
                createdAt = 1L,
                imageUrlsJson = AppJson.encodeToString(ListSerializer(String.serializer()), listOf("file://${image.absolutePath}")),
                videoFileUri = "file://${video.absolutePath}",
            ),
        )

        val manager = manager()
        assertEquals(MediaAssetDeleteResult.DELETED, manager.deleteAsset(imageAsset.id))
        assertEquals(MediaAssetDeleteResult.DELETED, manager.deleteAsset(videoAsset.id))
        assertTrue(dao.getAllAssets().isEmpty())
        assertEquals("picture", image.readText())
        assertEquals("movie", video.readText())
    }

    @Test
    fun cancellingExternalRegistrationDiscardsAllUncommittedFiles() = runTest {
        val dao = database.mediaGenDao()
        val storage = mockk<MediaAssetStorage>()
        val uncommitted = mutableListOf<File>()
        coEvery { storage.persistImage(any(), any()) } coAnswers {
            val source = firstArg<String>()
            val stored = file("images/${secondArg<String>()}.png", source)
            uncommitted += stored
            if (source == "second") throw CancellationException("registration interrupted after write")
            StoredMediaFile(stored.absolutePath, mimeType = "image/png")
        }
        val manager = MediaGenerationManager(context, dao, storage, mockk(), mockk(), mockk())

        val failure = runCatching { manager.recordExternalImageResult("prompt", "provider", "model", listOf("first", "second")) }
        assertTrue(failure.exceptionOrNull() is CancellationException)
        assertEquals(MediaGenTaskEntity.STATUS_CANCELLED, dao.getAllTasks().single().status)
        assertTrue(dao.getAllAssets().isEmpty())
        assertEquals(2, uncommitted.size)
        assertTrue(uncommitted.none(File::exists))
    }

    private fun file(path: String, contents: String): File = File(root, path).apply {
        parentFile?.mkdirs()
        writeText(contents)
    }

    private fun asset(id: String, file: File, thumbnail: File? = null): MediaGenAssetEntity = MediaGenAssetEntity(
        id = id,
        taskId = "task-$id",
        kind = "VIDEO",
        localPath = file.absolutePath,
        thumbnailPath = thumbnail?.absolutePath,
        mimeType = "video/mp4",
        prompt = "Fixture",
        modelId = "fixture",
        providerId = "fixture",
        createdAt = 1,
    )

    private fun manager(dao: MediaGenDao = database.mediaGenDao()) =
        MediaGenerationManager(context, dao, mockk(relaxed = true), mockk(), mockk(), mockk())
}
