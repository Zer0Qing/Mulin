package io.zer0.muse.data

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DailyBriefingImagesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun sameMessageAndSlotCopyCanBeReadUntilItChangesOrIsDeleted() {
        val directory = folder.newFolder()
        val messageId = Uuid.random().toString()
        val file = File(directory, "${messageId}_0_abcd1234.bin")
        writeImage(file, 8)
        val store = DailyBriefingImages(directory)
        val attached = """["file://${file.invariantSeparatorsPath}"]"""
        val identity = requireNotNull(store.first(messageId, attached))
        assertEquals(0, identity.slot)
        assertNotNull(store.load(messageId, attached, identity))
        assertNull(store.load(messageId, "[]", identity))
        writeImage(file, 12)
        assertNull(store.load(messageId, attached, identity))
        check(file.delete())
        assertNull(store.first(messageId, attached))
    }

    @Test
    fun remoteUnownedAndWrongSlotReferencesAreRejected() {
        val directory = folder.newFolder()
        val outside = folder.newFolder()
        val messageId = Uuid.random().toString()
        val file = File(directory, "${messageId}_0_abcd1234.bin").apply { writeText("fixture") }
        val external = File(outside, file.name).apply { writeText("fixture") }
        assertNull(ownedBriefingImage(directory, messageId, 0, "https://invalid.test/image.jpg"))
        assertNull(ownedBriefingImage(directory, messageId, 0, "content://fixture/image"))
        assertNull(ownedBriefingImage(directory, messageId, 0, "file://${external.path}"))
        assertNull(ownedBriefingImage(directory, messageId, 1, "file://${file.path}"))
        assertNull(ownedBriefingImage(directory, Uuid.random().toString(), 0, "file://${file.path}"))
        assertEquals(file.canonicalFile, ownedBriefingImage(directory, messageId, 0, "file://${file.path}"))
    }

    private fun writeImage(file: File, width: Int) {
        val image = Bitmap.createBitmap(width, 8, Bitmap.Config.ARGB_8888)
        file.outputStream().use { stream -> check(image.compress(Bitmap.CompressFormat.PNG, 100, stream)) }
        image.recycle()
    }
}
