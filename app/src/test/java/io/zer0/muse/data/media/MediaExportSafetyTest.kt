package io.zer0.muse.data.media

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.ui.artifact.verifyPresentationSize
import io.zer0.muse.ui.markdown.buildPlantUmlUrl
import io.zer0.muse.ui.media.cleanReferenceDrafts
import io.zer0.muse.ui.screen.publishDownload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MediaExportSafetyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun legacyDownloadNeverOverwritesAndFailedCopiesAreRemoved() {
        val first = folder.newFile("chart.svg").apply { writeText("original") }
        val saved = writeNewMediaFile(folder.root, first.name) { it.write("copy".encodeToByteArray()) }
        assertEquals("original", first.readText())
        assertEquals("copy", saved.readText())
        assertEquals("chart (1).svg", saved.name)
        assertTrue(
            runCatching {
                writeNewMediaFile(folder.root, first.name) {
                    it.write(1)
                    error("full")
                }
            }.isFailure,
        )
        assertEquals(2, folder.root.listFiles().orEmpty().size)
    }

    @Test
    fun pendingDownloadIsRemovedOnWriteOrPublicationFailureOnly() {
        var removed = 0
        assertTrue(runCatching { publishDownload({ error("write") }, { 1 }, { ++removed }) }.isFailure)
        assertEquals(1, removed)
        assertTrue(
            runCatching {
                publishDownload({}, { 0 }, {
                    removed++
                    1
                })
            }.isFailure,
        )
        assertEquals(2, removed)
        publishDownload({}, { 1 }, {
            removed++
            1
        })
        assertEquals(2, removed)
    }

    @Test
    fun presentationChecksKnownSizesButAcceptsStreamingProviders() {
        verifyPresentationSize(512, 512L)
        verifyPresentationSize(512, -1L)
        assertTrue(runCatching { verifyPresentationSize(512, 511L) }.isFailure)
        assertTrue(runCatching { verifyPresentationSize(512, 0L) }.isFailure)
    }

    @Test
    fun releasedOnlyDeletesStagedImagesAndSweepRetainsRecentDrafts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "media-reference-drafts").apply { mkdirs() }
        fun staged() = File(root, UUID.randomUUID().toString() + ".jpg").apply { writeText("draft") }
        val old = staged().apply { setLastModified(1L) }
        val recent = staged()
        val retained = staged().apply { setLastModified(1L) }
        val external = folder.newFile(UUID.randomUUID().toString() + ".jpg")
        cleanReferenceDrafts(context, retained = setOf(Uri.fromFile(retained).toString()))
        assertTrue(retained.exists())
        assertFalse(old.exists())
        assertTrue(recent.exists())
        cleanReferenceDrafts(context, Uri.fromFile(external).toString())
        assertTrue(external.exists())
        cleanReferenceDrafts(context, Uri.fromFile(recent).toString())
        assertFalse(recent.exists())
    }

    @Test
    fun chartOpenActionNamesTheDataBeingSent() {
        assertEquals(io.zer0.muse.R.string.media_open_chart_data, io.zer0.muse.ui.screen.previewOpenLabel("chart"))
        assertEquals(io.zer0.muse.R.string.html_preview_open_in_browser_cd, io.zer0.muse.ui.screen.previewOpenLabel("html"))
    }

    @Test
    fun diagramLengthUsesEncodedSource() {
        assertTrue(buildPlantUmlUrl("A -> B").isNotEmpty())
        assertTrue(buildPlantUmlUrl("文".repeat(500)).isEmpty())
    }
}
