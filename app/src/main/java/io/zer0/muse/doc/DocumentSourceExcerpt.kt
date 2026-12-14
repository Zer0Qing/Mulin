package io.zer0.muse.doc

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal sealed interface DocumentSourceLocation {
    @Serializable
    @SerialName("pdf_page")
    data class PdfPage(val number: Int) : DocumentSourceLocation

    @Serializable
    @SerialName("word_paragraph")
    data class WordParagraph(val number: Int) : DocumentSourceLocation

    @Serializable
    @SerialName("slide")
    data class Slide(val number: Int) : DocumentSourceLocation

    @Serializable
    @SerialName("sheet_row")
    data class SheetRow(
        val sheet: Int,
        val name: String?,
        val firstCell: String,
        val lastCell: String,
    ) : DocumentSourceLocation
}

@Serializable
internal data class DocumentSourceExcerpt(
    val location: DocumentSourceLocation,
    val text: String,
    val fromOcr: Boolean = false,
) {
    fun isValid(): Boolean {
        if (text.isBlank() || text.length > MAX_SOURCE_CHARS || (fromOcr && location !is DocumentSourceLocation.PdfPage)) return false
        return when (val source = location) {
            is DocumentSourceLocation.PdfPage -> source.number > 0
            is DocumentSourceLocation.WordParagraph -> source.number > 0
            is DocumentSourceLocation.Slide -> source.number > 0
            is DocumentSourceLocation.SheetRow ->
                source.sheet > 0 &&
                    (source.name == null || (source.name.length in 1..128 && source.name.none(Char::isISOControl))) &&
                    CELL.matches(source.firstCell) && CELL.matches(source.lastCell) &&
                    source.firstCell.dropWhile(Char::isLetter) == source.lastCell.dropWhile(Char::isLetter)
        }
    }

    companion object {
        const val MAX_SOURCE_CHARS = 12_000
        const val MAX_SECTIONS = 48
        internal val CELL = Regex("^[A-Z]{1,3}[1-9][0-9]{0,6}$")
    }
}

internal data class DocumentSourceSelection(
    val text: String,
    val excerpts: List<DocumentSourceExcerpt>,
    val truncated: Boolean = false,
    val pdfPageCount: Int? = null,
)
