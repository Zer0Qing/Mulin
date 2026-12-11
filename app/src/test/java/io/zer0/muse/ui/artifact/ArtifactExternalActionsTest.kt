package io.zer0.muse.ui.artifact

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.util.ShareIntentHelper
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
        val result = runCatching { resolveArtifactBytes(context, image, ArtifactRenderMode.Image) }

        assertTrue(result.exceptionOrNull() is IOException)
        shareArtifact(context, image, ArtifactRenderMode.Image)
        assertNull(context.started)
    }

    private fun artifact(type: String, content: String) =
        ArtifactEntity("first", "session", "message", "Same title", type, content)

    private class RecordingContext : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        var started: Intent? = null

        override fun startActivity(intent: Intent) {
            started = intent
        }

    }
}
