package io.zer0.muse.doc

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PdfSourcePagesTest {
    @get:Rule val temp = TemporaryFolder()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun excerptsTrackOriginalPagesAndExportKeepsOnlyTheChosenRange() {
        PDFBoxResourceLoader.init(context)
        val original = temp.newFile("source.pdf")
        val exported = temp.newFile("selection.pdf")
        PDDocument().use { pdf ->
            for (content in listOf("First source", "", "Third source")) {
                val page = PDPage()
                pdf.addPage(page)
                if (content.isNotEmpty()) {
                    PDPageContentStream(pdf, page).use { stream ->
                        stream.beginText()
                        stream.setFont(PDType1Font.HELVETICA, 12f)
                        stream.newLineAtOffset(72f, 680f)
                        stream.showText(content)
                        stream.endText()
                    }
                }
            }
            pdf.save(original)
        }

        val parser = DocumentParser()
        val sources = parser.parsePdfExcerpt(original, context, 1000) {}.getOrThrow()
        assertEquals(3, sources.pageCount)
        assertEquals(
            listOf(DocumentSourceLocation.PdfPage(1), DocumentSourceLocation.PdfPage(3)),
            sources.pages.map(DocumentSourceExcerpt::location),
        )
        assertTrue(sources.pages.last().text.contains("Third source"))

        parser.writePdfPages(original, exported, 2, 3, context) {}
        val subset = parser.parsePdfExcerpt(exported, context, 1000) {}.getOrThrow()
        assertEquals(2, subset.pageCount)
        assertEquals(DocumentSourceLocation.PdfPage(2), subset.pages.single().location)
        assertTrue(subset.text.contains("Third source"))
        assertTrue(!subset.text.contains("First source"))
        assertEquals(3, parser.parsePdfExcerpt(original, context, 1000) {}.getOrThrow().pageCount)
        assertThrows(IllegalArgumentException::class.java) { parser.writePdfPages(original, exported, 2, 4, context) {} }
    }
    @Test
    fun knowledgeImportKeepsOriginalPageNumbers() {
        PDFBoxResourceLoader.init(context)
        val file = temp.newFile("knowledge.pdf")
        PDDocument().use { pdf ->
            for (text in listOf("North exhibit", "", "South exhibit")) {
                val page = PDPage()
                pdf.addPage(page)
                if (text.isBlank()) continue
                PDPageContentStream(pdf, page).use { stream ->
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 12f)
                    stream.newLineAtOffset(72f, 680f)
                    stream.showText(text)
                    stream.endText()
                }
            }
            pdf.save(file)
        }

        val outcome = io.zer0.muse.knowledge.ingest.DocumentParserAdapter(DocumentParser())
            .parseToOutcome(android.net.Uri.fromFile(file), context, "knowledge.pdf")
        assertEquals(io.zer0.muse.knowledge.ingest.ParseCoverage.COMPLETE, outcome.coverage)
        assertEquals(listOf(1, 3), outcome.blocks.map { it.page })
    }

    @Test
    fun failedPageMarksTheImportPartialWithoutRenumberingUsablePages() {
        val outcome = io.zer0.muse.knowledge.ingest.DocumentParserAdapter(DocumentParser()).pdfOutcome(
            DocumentParser.PdfImportText(
                pages = listOf(DocumentParser.PdfImportPage(3, "Third page text")),
                failedPages = listOf(2),
                pageCount = 3,
                truncatedByLimit = false,
                metadata = "",
            ),
        )
        assertEquals(io.zer0.muse.knowledge.ingest.ParseCoverage.PARTIAL, outcome.coverage)
        assertEquals(listOf(3), outcome.blocks.map { it.page })
        assertTrue(outcome.coverageNote.contains("2"))
    }

}
