package io.zer0.muse.doc

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OfficePreviewArchiveTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val parser = DocumentParser()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun officePreviewExtractsWordSheetAndSlideTextFromLocalFiles() {
        val word = archive("word/document.xml" to "<document><body><p><t>Release notes</t></p></body></document>")
        val sheet = archive(
            "xl/sharedStrings.xml" to "<sst><si><t>January</t></si></sst>",
            "xl/worksheets/sheet1.xml" to "<worksheet><sheetData><row><c t=\"s\"><v>0</v></c></row></sheetData></worksheet>",
        )
        val slides = archive(
            "ppt/slides/slide2.xml" to "<sld><p><t>Agenda</t></p></sld>",
            "ppt/slides/slide10.xml" to "<sld><p><t>Summary</t></p></sld>",
        )

        assertEquals("Release notes", preview(word, OfficePreviewFormat.WORD).getOrNull())
        assertTrue(preview(sheet, OfficePreviewFormat.SHEET).getOrNull().orEmpty().contains("January"))
        val slideText = preview(slides, OfficePreviewFormat.SLIDES).getOrNull().orEmpty()
        assertTrue(slideText.contains("Agenda") && slideText.indexOf("Summary") > slideText.indexOf("Agenda"))
    }

    @Test
    fun archiveWithoutTheRequestedDocumentPartFails() {
        val file = archive("notes.txt" to "Unrelated file")
        assertTrue(preview(file, OfficePreviewFormat.WORD) is Result.Error)
    }

    @Test
    fun officePreviewRejectsDocumentTypeDeclarationsInSelectedParts() {
        val file = archive(
            "word/document.xml" to """<!DOCTYPE document [<!ENTITY embedded "unexpected">]>
                <document><body><p><t>&embedded;</t></p></body></document>
            """.trimIndent(),
        )
        assertTrue(preview(file, OfficePreviewFormat.WORD) is Result.Error)
    }

    @Test
    fun selectedPartsShareOneByteBudgetAndUnusedPartsDoNotConsumeIt() {
        val file = archive("media/picture.bin" to "unused", "document.xml" to "one", "sheet.xml" to "two")
        ZipFile(file).use { zip ->
            val parts = OfficePreviewArchive(zip, checkActive = {}, bytesLeft = 5)
            assertEquals("one", parts.read("document.xml"))
            assertThrows(IOException::class.java) { parts.read("sheet.xml") }
        }
    }

    @Test
    fun sourceExcerptsKeepWorkbookOrderAndAddressesAcrossEmptyColumns() {
        val workbook = archive(
            "xl/workbook.xml" to """<workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                <sheets><sheet name="Plan" r:id="rFirst"/><sheet name="Archived" state="hidden" r:id="rHidden"/>
                <sheet name="Budget" r:id="rLast"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships>
                <Relationship Id="rFirst" Type="https://example.org/worksheet" Target="worksheets/custom.xml"/>
                <Relationship Id="rHidden" Type="https://example.org/worksheet" Target="worksheets/sheet1.xml"/>
                <Relationship Id="rLast" Type="https://example.org/worksheet" Target="/xl/worksheets/sheet2.xml"/>
                </Relationships>""",
            "xl/worksheets/custom.xml" to """<worksheet><sheetData>
                <row r="8"><c r="A8" t="inlineStr"><is><t>Venue</t></is></c><c r="D8"><v>14</v></c></row>
                </sheetData></worksheet>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><sheetData>
                <row r="1"><c r="A1" t="inlineStr"><is><t>Old plan</t></is></c></row></sheetData></worksheet>""",
            "xl/worksheets/sheet2.xml" to """<worksheet><sheetData>
                <row r="3"><c r="B3"><v>99</v></c></row></sheetData></worksheet>""",
        )
        val sources = parser.parseOfficeSources(Uri.fromFile(workbook), OfficePreviewFormat.SHEET, context) {}.getOrThrow()

        assertEquals(
            listOf(
                DocumentSourceLocation.SheetRow(1, "Plan", "A8", "D8"),
                DocumentSourceLocation.SheetRow(3, "Budget", "B3", "B3"),
            ),
            sources.excerpts.map { it.location },
        )
        assertEquals("A8\tVenue\nD8\t14", sources.excerpts.first().text)
        assertTrue(!sources.text.contains("Old plan"))
    }

    @Test
    fun presentationExcerptsFollowDeckOrderAndWordNumberingKeepsBlankParagraphs() {
        val deck = archive(
            "ppt/slides/slide2.xml" to "<sld><p><t>Second in deck</t></p></sld>",
            "ppt/slides/slide10.xml" to "<sld><p><t>First in deck</t></p></sld>",
            "ppt/presentation.xml" to """<presentation xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                <sldIdLst><sldId id="256" r:id="rFirst"/><sldId id="257" r:id="rSecond"/></sldIdLst></presentation>""",
            "ppt/_rels/presentation.xml.rels" to """<Relationships>
                <Relationship Id="rSecond" Type="https://example.org/slide" Target="slides/slide2.xml"/>
                <Relationship Id="rFirst" Type="https://example.org/slide" Target="slides/slide10.xml"/>
                </Relationships>""",
        )
        val slides = parser.parseOfficeSources(Uri.fromFile(deck), OfficePreviewFormat.SLIDES, context) {}.getOrThrow()
        assertEquals(
            listOf(
                DocumentSourceExcerpt(DocumentSourceLocation.Slide(1), "First in deck"),
                DocumentSourceExcerpt(DocumentSourceLocation.Slide(2), "Second in deck"),
            ),
            slides.excerpts,
        )

        val word = archive("word/document.xml" to "<document><body><p/><p><t>Section after blank</t></p></body></document>")
        val paragraphs = parser.parseOfficeSources(Uri.fromFile(word), OfficePreviewFormat.WORD, context) {}.getOrThrow()
        assertEquals(DocumentSourceLocation.WordParagraph(2), paragraphs.excerpts.single().location)
    }

    private fun preview(file: File, format: OfficePreviewFormat): Result<String> =
        parser.parseOfficePreview(Uri.fromFile(file), format, context) {}

    private fun archive(vararg parts: Pair<String, String>): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { stream ->
            parts.forEach { (name, content) ->
                stream.putNextEntry(ZipEntry(name))
                stream.write(content.encodeToByteArray())
                stream.closeEntry()
            }
        }
        return file
    }
}
