package io.zer0.muse.ui.artifact

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ArtifactExternalActionsTest {
    @Test
    fun preparingSameNamedArtifactsPreservesBothCopies() = runTest {
        val context = RecordingContext()
        val first = writeArtifactExternalCopy(context, "Same_title.html", "<article>first</article>".encodeToByteArray())
        val second = writeArtifactExternalCopy(context, "Same_title.html", "<article>second</article>".encodeToByteArray())

        assertNotEquals(first, second)
        assertEquals(first.name, second.name)
        assertEquals("<article>first</article>", first.readText())
        assertEquals("<article>second</article>", second.readText())
    }

    @Test
    fun largeMultibyteTextExceedsTheShareFileThreshold() {
        val content = "汉".repeat(34_000)
        assertTrue(ShareIntentHelper.requiresFileForText(content.encodeToByteArray().size))
    }

    @Test
    fun missingLocalImagesDoNotProduceAFileContainingTheirPath() = runTest {
        val context = RecordingContext()
        val image = artifact("image", File(context.cacheDir, "unavailable-artifact-fixture.png").absolutePath)
        val result = runCatching { writeArtifactContent(context, image, ArtifactRenderMode.Image, java.io.ByteArrayOutputStream()) }

        assertTrue(result.exceptionOrNull() is IOException)
        shareArtifact(context, image, ArtifactRenderMode.Image)
        assertNull(context.started)
    }

    private fun artifact(type: String, content: String) = ArtifactEntity("first", "session", "message", "Same title", type, content)

    private class RecordingContext : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        var started: Intent? = null

        override fun startActivity(intent: Intent) {
            started = intent
        }
    }

    @Test
    fun saveCompletionCancellationAndFailureOnlyRemoveTheirOwnCopy() = runTest {
        val context = RecordingContext()
        val share = writeArtifactExternalCopy(context, "image.png", byteArrayOf(7))
        repeat(3) { outcome ->
            val file = writeArtifactExternalCopy(context, "image.png", forSave = true) { it.write(5) }
            val result = runCatching {
                consumeArtifactSave(context, file.absolutePath) {
                    when (outcome) {
                        0 -> Unit
                        1 -> assertEquals(5, it.readBytes().single().toInt())
                        else -> throw IOException("destination closed")
                    }
                }
            }
            assertEquals(outcome == 2, result.isFailure)
            assertTrue(!file.exists() && file.parentFile?.exists() == false)
        }
        assertTrue(runCatching { consumeArtifactSave(context, share.absolutePath) { } }.isFailure)
        assertEquals(7, share.readBytes().single().toInt())
    }

    @Test
    fun partiallyWrittenImagesAreCleanedOnProviderFailure() = runTest {
        val context = RecordingContext()
        val root = File(context.cacheDir, "artifact_open")
        val before = root.list().orEmpty().toSet()
        val result = runCatching {
            writeArtifactExternalCopy(context, "image.png", forSave = true) {
                it.write(5)
                throw SecurityException("read permission revoked")
            }
        }
        assertTrue(result.exceptionOrNull() is SecurityException)
        assertEquals(before, root.list().orEmpty().toSet())
    }
}
