package io.zer0.muse.doc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** H59 实验：预览按内容选动作，首屏标已加载范围，半份文档不装成完整。 */
class PreviewActionChoiceTest {

    @Test
    fun `half loaded document is marked partial with its loaded range`() {
        val choice = PreviewActionChoice.choose(
            PreviewContent(
                name = "报告.pdf",
                mimeType = "application/pdf",
                sizeBytes = 4_000L,
                loadedBytes = 1_500L,
            ),
        )

        assertTrue(PreviewAction.PDF in choice.actions)
        assertTrue(choice.partial)
        assertEquals("1500 / 4000", choice.loadedRange)
        assertFalse(choice.handOffToComputer)
    }

    @Test
    fun `fully loaded image and video choose their own actions`() {
        val image = PreviewActionChoice.choose(PreviewContent("a.png", sizeBytes = 100L, loadedBytes = 100L))
        assertEquals(listOf(PreviewAction.SYSTEM_OPEN, PreviewAction.IMAGE), image.actions)
        assertFalse(image.partial)
        assertNull(image.loadedRange)

        val video = PreviewActionChoice.choose(PreviewContent("a.mp4", sizeBytes = 100L, loadedBytes = 100L))
        assertTrue(PreviewAction.VIDEO in video.actions)

        val text = PreviewActionChoice.choose(PreviewContent("notes.md", sizeBytes = 10L, loadedBytes = 10L))
        assertTrue(PreviewAction.SEGMENTED_TEXT in text.actions)
    }

    @Test
    fun `big or model files hand off to the computer and still share the original`() {
        val big = PreviewActionChoice.choose(
            PreviewContent(
                name = "bundle.pdf",
                mimeType = "application/pdf",
                sizeBytes = PreviewActionChoice.PHONE_PREVIEW_LIMIT_BYTES + 1L,
                loadedBytes = 1024L,
            ),
        )
        assertTrue(big.handOffToComputer)
        assertTrue(PreviewAction.COMPUTER_HANDOFF in big.actions)
        assertTrue("大文件仍可安全分享原件", big.shareOriginal)
        assertTrue(PreviewAction.SYSTEM_OPEN in big.actions)
        assertFalse("超限时不在手机端装成能预览", PreviewAction.PDF in big.actions)

        val model = PreviewActionChoice.choose(
            PreviewContent(name = "scene.glb", sizeBytes = 2048L, loadedBytes = 2048L, isModelFile = true),
        )
        assertTrue(PreviewAction.COMPUTER_HANDOFF in model.actions)
        assertTrue(model.shareOriginal)
    }
}
