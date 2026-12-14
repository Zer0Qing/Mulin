package io.zer0.muse.doc

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.util.Locale

internal data class OfficeSourcePart(val ordinal: Int, val path: String, val title: String? = null)

internal object OfficeSourceOrder {
    private val slideName = Regex("""ppt/slides/slide([1-9][0-9]*)\.xml""")
    private val sheetName = Regex("""xl/worksheets/sheet([1-9][0-9]*)\.xml""")

    fun slides(parts: OfficeDocumentParts, checkActive: () -> Unit): List<OfficeSourcePart> = ordered(
        parts,
        "ppt",
        "presentation.xml",
        "sldId",
        slideName,
        "",
        checkActive,
    )

    fun sheets(parts: OfficeDocumentParts, checkActive: () -> Unit): List<OfficeSourcePart> = ordered(
        parts,
        "xl",
        "workbook.xml",
        "sheet",
        sheetName,
        "name",
        checkActive,
    )

    private fun ordered(
        parts: OfficeDocumentParts,
        folder: String,
        rootName: String,
        itemTag: String,
        fallbackName: Regex,
        titleAttribute: String,
        checkActive: () -> Unit,
    ): List<OfficeSourcePart> {
        val existing = parts.names().toSet()
        val index = parts.read("$folder/$rootName")
        val links = parts.read("$folder/_rels/$rootName.rels")
        if (index == null || links == null) {
            return existing.mapNotNull { path ->
                val number = fallbackName.matchEntire(path)?.groupValues?.get(1)?.toIntOrNull()
                number?.let { it to path }
            }.sortedBy { it.first }.mapIndexed { ordinal, (_, path) -> OfficeSourcePart(ordinal + 1, path) }
        }

        val relationshipTargets = buildMap {
            xmlElements(links, checkActive) { parser ->
                if (parser.name != "Relationship" || parser.attr("TargetMode").equals("external", true)) return@xmlElements
                val expectedType = if (itemTag == "sheet") "/worksheet" else "/slide"
                if (!parser.attr("Type").orEmpty().endsWith(expectedType)) return@xmlElements
                val id = parser.attr("Id") ?: return@xmlElements
                val target = parser.attr("Target") ?: return@xmlElements
                val normalized = normalizeTarget(folder, target) ?: return@xmlElements
                val directory = if (itemTag == "sheet") "xl/worksheets/" else "ppt/slides/"
                if (normalized in existing && normalized.startsWith(directory) && normalized.endsWith(".xml")) put(id, normalized)
            }
        }
        return buildList {
            var ordinal = 0
            xmlElements(index, checkActive) { parser ->
                if (parser.name != itemTag) return@xmlElements
                ordinal++
                if (itemTag == "sheet" && parser.attr("state").orEmpty().lowercase(Locale.ROOT) in hiddenStates) return@xmlElements
                val id = (0 until parser.attributeCount).firstOrNull {
                    parser.getAttributeName(it) == "id" && parser.getAttributeNamespace(it)?.endsWith("/relationships") == true
                }?.let(parser::getAttributeValue) ?: return@xmlElements
                val path = relationshipTargets[id] ?: return@xmlElements
                val title = titleAttribute.takeIf(String::isNotEmpty)?.let { parser.attr(it) }?.filterNot(Char::isISOControl)
                    ?.trim()?.take(128)?.takeIf(String::isNotBlank)
                add(OfficeSourcePart(ordinal, path, title))
            }
        }
    }

    private fun normalizeTarget(folder: String, target: String): String? {
        if (target.isBlank() || target.any { it.isISOControl() || it in "\\:#?" }) return null
        val absolute = if (target.startsWith('/')) target.removePrefix("/") else "$folder/$target"
        val parts = absolute.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return absolute.takeIf { it.startsWith("$folder/") }
    }

    private fun XmlPullParser.attr(name: String): String? = getAttributeValue(null, name)

    private inline fun xmlElements(xml: String, checkActive: () -> Unit, element: (XmlPullParser) -> Unit) {
        val reader = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        reader.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        reader.setInput(xml.reader())
        while (reader.eventType != XmlPullParser.END_DOCUMENT) {
            checkActive()
            if (reader.eventType == XmlPullParser.START_TAG) element(reader)
            reader.next()
        }
    }

    private val hiddenStates = setOf("hidden", "veryhidden")
}
