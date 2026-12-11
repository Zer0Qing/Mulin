package io.zer0.muse.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.mockk.verify
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoAttachmentHandlerTest {
    @Test
    fun previewRecyclesTheDecodedFrameWhenJpegEncodingFails() = runBlocking {
        val frame = mockk<Bitmap>(relaxed = true)
        every { frame.compress(Bitmap.CompressFormat.JPEG, 80, any()) } returns false
        val context = mockk<Context>(relaxed = true)
        val uri = mockk<Uri>(relaxed = true)

        withFrames { frame }.use {
            assertNull(VideoAttachmentHandler().getVideoThumbnail(uri, context))
            verify(exactly = 1) { frame.recycle() }
            verify(exactly = 1) { anyConstructed<MediaMetadataRetriever>().release() }
        }
    }

    @Test
    fun keyFrameExtractionRecyclesEveryFrameAndKeepsSuccessfulJpegs() = runBlocking {
        val first = mockk<Bitmap>(relaxed = true)
        val middle = mockk<Bitmap>(relaxed = true)
        val last = mockk<Bitmap>(relaxed = true)
        for (bitmap in listOf(first, last)) {
            every { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, any()) } answers {
                thirdArg<OutputStream>().write(byteArrayOf(1, 2, 3))
                true
            }
        }
        every { middle.compress(Bitmap.CompressFormat.JPEG, 80, any()) } returns false
        val context = mockk<Context>(relaxed = true)
        val uri = mockk<Uri>(relaxed = true)

        withFrames { timeUs ->
            when (timeUs) {
                0L -> first
                1_000_000L -> middle
                else -> last
            }
        }.use {
            assertEquals(listOf("AQID", "AQID"), VideoAttachmentHandler().extractKeyFrames(uri, context))
            for (bitmap in listOf(first, middle, last)) {
                verify(exactly = 1) { bitmap.recycle() }
            }
            verify(exactly = 1) { anyConstructed<MediaMetadataRetriever>().release() }
        }
    }

    private fun withFrames(frameAt: (Long) -> Bitmap): AutoCloseable {
        mockkConstructor(MediaMetadataRetriever::class)
        every { anyConstructed<MediaMetadataRetriever>().setDataSource(any<Context>(), any<Uri>()) } returns Unit
        every { anyConstructed<MediaMetadataRetriever>().release() } returns Unit
        every { anyConstructed<MediaMetadataRetriever>().extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION) } returns "2000"
        every { anyConstructed<MediaMetadataRetriever>().extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) } returns "640"
        every { anyConstructed<MediaMetadataRetriever>().extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) } returns "480"
        val option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        every { anyConstructed<MediaMetadataRetriever>().getScaledFrameAtTime(any(), option, 720, 720) } answers {
            frameAt(firstArg())
        }
        every { anyConstructed<MediaMetadataRetriever>().getFrameAtTime(any(), option) } answers { frameAt(firstArg()) }
        return AutoCloseable { unmockkConstructor(MediaMetadataRetriever::class) }
    }
}
