package io.zer0.muse.data.sticker

import org.junit.Assert.assertEquals
import org.junit.Test

class StickerEmotionTaggerTest {
    @Test
    fun `labels survive when the content digest still matches`() {
        val tags = listOf("joyful")
        assertEquals(
            tags,
            StickerEmotionTagger.emotionsOf("a.png", null, null, tags, contentSha256 = "aaa", emotionsSha256 = "aaa"),
        )
    }

    @Test
    fun `same name with new content drops the stale labels`() {
        val tags = listOf("joyful")
        assertEquals(
            StickerEmotionTagger.tagOf("生气猫.png", category = "怼人专用"),
            StickerEmotionTagger.emotionsOf("生气猫.png", null, "怼人专用", tags, contentSha256 = "bbb", emotionsSha256 = "aaa"),
        )
    }

    @Test
    fun `legacy items without digests keep their labels`() {
        val tags = listOf("sad")
        assertEquals(
            tags,
            StickerEmotionTagger.emotionsOf("a.png", null, null, tags, contentSha256 = "", emotionsSha256 = ""),
        )
    }
}
