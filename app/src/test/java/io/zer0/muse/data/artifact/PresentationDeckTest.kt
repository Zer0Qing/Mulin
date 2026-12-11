package io.zer0.muse.data.artifact

import java.io.File
import java.nio.file.Paths
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class PresentationDeckTest {
    @Test
    fun createsOrderedSlidesFromReplyKeepingHeadingOnlySections() {
        val outline = """# 移动工作
            |- 阅读
            |~~~text
            |# Ignore this section
            |~~~
            |## 出门
            |1. 整理清单
            |## 出门
            |## 完成
        """.trimMargin()
        val deck = requireNotNull(PresentationDeck.fromOutline(outline, "Untitled"))

        assertEquals("移动工作", deck.title)
        assertEquals(
            listOf(
                PresentationSlide("移动工作", "• 阅读"),
                PresentationSlide("出门", "• 整理清单"),
                PresentationSlide("出门"),
                PresentationSlide("完成"),
            ),
            deck.slides,
        )
        assertEquals(deck, PresentationDeck.decode(deck.encode()))
    }

    @Test
    fun splitsLongBodyWithoutSplittingEmojiAndRejectsTooManySlides() {
        val body = "甲".repeat(PresentationDeck.BODY_LIMIT - 1) + "📌、结束"
        val deck = requireNotNull(PresentationDeck.fromOutline(body, "标题"))
        assertEquals(2, deck.slides.size)
        assertEquals(body, deck.slides.joinToString("") { it.body })
        assertFalse(deck.slides[0].body.last().isHighSurrogate())
        assertFalse(deck.slides[1].body.first().isLowSurrogate())

        val headings = (0..PresentationDeck.SLIDE_LIMIT).joinToString("\n") { "# Slide $it" }
        assertNull(PresentationDeck.fromOutline(headings, "Title"))
    }

    @Test
    fun keepsIncompleteEditorDraftButRejectsItForExport() {
        val draft = PresentationDeck("", listOf(PresentationSlide("", "Editing")))
        assertEquals(draft, PresentationDeck.decodeDraft(draft.encode()))
        assertNull(PresentationDeck.decode(draft.encode()))
    }

    @Test
    fun preservesLiteralHashInHeadingsAndKeepsLongFencesClosedCorrectly() {
        val outline = "# C#\n~~~~text\n~~~\n# Code heading\n~~~~\n## Takeaways ##\n- Compare the options"
        val deck = requireNotNull(PresentationDeck.fromOutline(outline, "Fallback"))
        assertEquals("C#", deck.title)
        assertEquals(listOf("C#", "Takeaways"), deck.slides.map { it.title })
    }

    @Test
    fun convertsChineseListsAndLeavesVersionNumbersInTheText() {
        val deck = requireNotNull(PresentationDeck.fromOutline("# 更新\n1、安装\n（2）开始体验\n2.7.22 更新", "Fallback"))
        assertEquals("• 安装\n• 开始体验\n2.7.22 更新", deck.slides.single().body)
    }

    @Test
    fun exportsEditableTextAndResolvablePackageRelationships() {
        val bytes = PresentationFile.encode(
            PresentationDeck(
                "Muse <计划> & 📌",
                listOf(PresentationSlide("第一页", "内容 <&>\u0001\n📌"), PresentationSlide("第二页")),
            ),
        )
        val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        val parts = ZipInputStream(bytes.inputStream()).use { zip ->
            buildMap {
                var entry = zip.nextEntry
                while (entry != null) {
                    put(entry.name, parser.parse(zip.readBytes().inputStream()))
                    entry = zip.nextEntry
                }
            }
        }
        for ((name, relationships) in parts.filterKeys { it.endsWith(".rels") }) {
            val parent = name.substringBefore("_rels/")
            val nodes = relationships.documentElement.getElementsByTagNameNS("*", "Relationship")
            for (index in 0 until nodes.length) {
                val target = requireNotNull(nodes.item(index) as? Element).getAttribute("Target")
                val resolved = Paths.get(parent, target).normalize().toString().replace('\\', '/')
                assertTrue("$name references missing $resolved", resolved in parts)
            }
        }

        val properties = parts.getValue("docProps/core.xml")
        assertEquals("Muse <计划> & 📌", properties.getElementsByTagNameNS("*", "title").item(0).textContent)
        val slide = parts.getValue("ppt/slides/slide1.xml")
        assertEquals(2, slide.getElementsByTagNameNS("*", "txBody").length)
        val text = slide.getElementsByTagNameNS("*", "t")
        assertEquals(listOf("第一页", "内容 <&>�", "📌"), (0 until text.length).map { text.item(it).textContent })
        System.getenv("MUSE_PRESENTATION_FIXTURE")?.let { File(it).writeBytes(bytes) }
    }
}
