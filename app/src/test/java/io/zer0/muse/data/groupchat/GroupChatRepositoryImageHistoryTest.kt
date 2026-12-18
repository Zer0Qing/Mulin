package io.zer0.muse.data.groupchat

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.chat.readImageContentBase64
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupChatRepositoryImageHistoryTest {
    @get:Rule val directory = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: MuseDb
    private lateinit var imageDirectory: File
    private val imageList = ListSerializer(String.serializer())
    private val group = GroupChatEntity("group", "Image history", memberIdsJson = "[]")

    @Before
    fun openDatabase() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        imageDirectory = directory.newFolder("images")
        database.groupChatDao().upsert(group)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun fiveImportedPngsRoundTripThroughJpegSidecarsAndGroupHistory() = runBlocking {
        val encoded = (1..5).map { index ->
            val source = writeFixturePng(index)
            readImageContentBase64(Uri.fromFile(source), context)
        }
        assertEquals(5, encoded.distinct().size)
        assertTrue(encoded.all { it.startsWith("/9j/") && it.length > 1024 })
        val images = encoded.map { "data:image/jpeg;base64,$it" }
        val repository = newRepository()
        val messageId = repository.sendMessage(
            chatId = group.id,
            senderType = "user",
            senderId = "local_user",
            senderName = "Me",
            body = "Photos",
            imageBase64Json = AppJson.encodeToString(imageList, images),
            messageId = "photos",
        )
        assertEquals("photos", messageId)
        val persisted = checkNotNull(repository.readMessageInGroup(group.id, "photos"))
        val fileReferences = AppJson.decodeFromString(imageList, persisted.imageBase64Json)
        assertEquals(5, fileReferences.size)
        assertTrue(fileReferences.all { it.startsWith("file://") })
        assertEquals(encoded, fileReferences.map { repository.readImageForPrompt(it, 2 * 1024 * 1024) })

        val visible = repository.getPagedMessages(group.id).first().single()
        assertEquals(images, AppJson.decodeFromString(imageList, visible.imageBase64Json))
        val reopened = newRepository().getRecentMessagesPaged(group.id).single()
        assertEquals(images, AppJson.decodeFromString(imageList, reopened.imageBase64Json))
    }

    @Test
    fun legacyInlineJpegAndStoredPathsKeepTheirDisplayForms() = runBlocking {
        val jpeg = readImageContentBase64(Uri.fromFile(writeFixturePng(6)), context)
        assertTrue(jpeg.startsWith("/9j/"))
        val path = "/storage/emulated/0/Pictures/history.jpg"
        val remote = "https://example.test/image.jpg"
        val raw = listOf(jpeg, path, remote)
        database.groupChatMessageDao().upsert(
            GroupChatMessageEntity(
                id = "legacy",
                chatId = group.id,
                senderType = "user",
                senderId = "local_user",
                senderName = "Me",
                body = "Legacy",
                imageBase64Json = AppJson.encodeToString(imageList, raw),
            ),
        )

        val loaded = newRepository().getRecentMessagesPaged(group.id).single()
        val images = AppJson.decodeFromString(imageList, loaded.imageBase64Json)
        assertEquals(listOf("data:image/jpeg;base64,$jpeg", path, remote), images)
    }

    private fun newRepository() = GroupChatRepository(
        database, database.groupChatDao(), database.groupChatMessageDao(), mockk(), MessageImageStore(imageDirectory), context, mockk(),
    )

    private fun writeFixturePng(seed: Int): File {
        val width = 96
        val random = Random(seed)
        val pixels = IntArray(width * width) { random.nextInt() or (0xff shl 24) }
        val bitmap = Bitmap.createBitmap(pixels, width, width, Bitmap.Config.ARGB_8888)
        val target = directory.newFile("source-$seed.png")
        try {
            target.outputStream().use { output -> assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) }
        } finally {
            bitmap.recycle()
        }
        return target
    }
}
