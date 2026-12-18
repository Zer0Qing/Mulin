package io.zer0.muse.data.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class VideoThumbnailBudgetTest {
    @Test
    @Config(sdk = [33])
    fun modernAndroidRequestsOnlyATargetSizeFrame() {
        val retriever = mockk<MediaMetadataRetriever>()
        val frame = mockk<Bitmap>()
        val option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        every { retriever.getScaledFrameAtTime(0, option, 640, 640) } returns frame

        assertSame(frame, retriever.readBoundedVideoFrame(0, option, 640))
        verify(exactly = 0) { retriever.getFrameAtTime(any(), any()) }
    }

    @Test
    @Config(sdk = [26])
    fun legacyAndroidSkipsAnOversizedSource() {
        val retriever = mockk<MediaMetadataRetriever>()
        every { retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) } returns "3840"
        every { retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) } returns "2160"

        assertNull(retriever.readBoundedVideoFrame(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640))
        verify(exactly = 0) { retriever.getFrameAtTime(any(), any()) }
    }
}
