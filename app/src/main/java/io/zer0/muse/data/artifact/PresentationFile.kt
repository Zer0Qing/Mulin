package io.zer0.muse.data.artifact

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object PresentationFile {
    const val MIME_TYPE = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    private const val PART_TYPE = "application/vnd.openxmlformats-officedocument.presentationml."
    private const val PRESENTATION = "http://schemas.openxmlformats.org/presentationml/2006/main"
    private const val DRAWING = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val OFFICE_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val PACKAGE_REL = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val CORE_REL = "$PACKAGE_REL/metadata/core-properties"
    private const val NS = """xmlns:p="$PRESENTATION" xmlns:a="$DRAWING" xmlns:r="$OFFICE_REL""""
    private const val WIDTH = 12_192_000
    private const val HEIGHT = 6_858_000

    fun encode(deck: PresentationDeck): ByteArray {
        require(deck.isValid())
        val result = ByteArrayOutputStream()
        ZipOutputStream(result).use { zip ->
            zip.part("[Content_Types].xml", contentTypes(deck.slides.size))
            zip.part(
                "_rels/.rels",
                relationships("officeDocument" to "ppt/presentation.xml", CORE_REL to "docProps/core.xml"),
            )
            zip.part("docProps/core.xml", coreProperties(deck.title))
            zip.part("ppt/presentation.xml", presentation(deck.slides.size))
            zip.part(
                "ppt/_rels/presentation.xml.rels",
                relationships(
                    "slideMaster" to "slideMasters/slideMaster1.xml",
                    "presProps" to "presProps.xml",
                    *deck.slides.indices.map { "slide" to "slides/slide${it + 1}.xml" }.toTypedArray(),
                ),
            )
            zip.part("ppt/presProps.xml", """<p:presentationPr $NS/>""")
            zip.part("ppt/slideMasters/slideMaster1.xml", master())
            zip.part(
                "ppt/slideMasters/_rels/slideMaster1.xml.rels",
                relationships("slideLayout" to "../slideLayouts/slideLayout1.xml", "theme" to "../theme/theme1.xml"),
            )
            zip.part("ppt/slideLayouts/slideLayout1.xml", layout())
            zip.part(
                "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
                relationships("slideMaster" to "../slideMasters/slideMaster1.xml"),
            )
            zip.part("ppt/theme/theme1.xml", theme())
            deck.slides.forEachIndexed { index, slide ->
                val number = index + 1
                zip.part("ppt/slides/slide$number.xml", slideXml(slide))
                zip.part(
                    "ppt/slides/_rels/slide$number.xml.rels",
                    relationships("slideLayout" to "../slideLayouts/slideLayout1.xml"),
                )
            }
        }
        return result.toByteArray()
    }

    private fun ZipOutputStream.part(path: String, xml: String) {
        putNextEntry(ZipEntry(path))
        write(("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" + xml).encodeToByteArray())
        closeEntry()
    }

    private fun contentTypes(count: Int) = buildString {
        append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
            <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
            <Default Extension="xml" ContentType="application/xml"/>
            <Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
            <Override PartName="/ppt/presentation.xml" ContentType="${PART_TYPE}presentation.main+xml"/>
            <Override PartName="/ppt/presProps.xml" ContentType="${PART_TYPE}presProps+xml"/>
            <Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="${PART_TYPE}slideMaster+xml"/>
            <Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="${PART_TYPE}slideLayout+xml"/>
            <Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>
        """.trimIndent())
        for (number in 1..count) append("""<Override PartName="/ppt/slides/slide$number.xml" ContentType="${PART_TYPE}slide+xml"/>""")
        append("</Types>")
    }

    private fun relationships(vararg targets: Pair<String, String>) = buildString {
        append("""<Relationships xmlns="$PACKAGE_REL">""")
        targets.forEachIndexed { index, (type, target) ->
            val relationshipType = if (type == CORE_REL) type else "$OFFICE_REL/$type"
            append("""<Relationship Id="rId${index + 1}" Type="$relationshipType" Target="$target"/>""")
        }
        append("</Relationships>")
    }

    private fun coreProperties(title: String) = buildString {
        append("""<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>""")
        appendXmlText(title)
        append("</dc:title></cp:coreProperties>")
    }

    private fun presentation(count: Int) = buildString {
        append("""<p:presentation $NS><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>""")
        for (index in 0 until count) append("""<p:sldId id="${256 + index}" r:id="rId${index + 3}"/>""")
        append("""</p:sldIdLst><p:sldSz cx="$WIDTH" cy="$HEIGHT" type="screen16x9"/><p:notesSz cx="$HEIGHT" cy="$WIDTH"/></p:presentation>""")
    }

    private const val GROUP = """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
        <p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>"""

    private fun master() = """<p:sldMaster $NS>
        <p:cSld><p:spTree>$GROUP</p:spTree></p:cSld>
        <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2"
            accent1="accent1" accent2="accent2" accent3="accent3"
            accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
        <p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>
        <p:txStyles><p:titleStyle/><p:bodyStyle/><p:otherStyle/></p:txStyles>
        </p:sldMaster>""".trimIndent()

    private fun layout() = """<p:sldLayout $NS type="blank" preserve="1">
        <p:cSld name="Blank"><p:spTree>$GROUP</p:spTree></p:cSld>
        <p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>""".trimIndent()

    private fun slideXml(slide: PresentationSlide) = buildString {
        append("""<p:sld $NS><p:cSld><p:bg><p:bgPr><a:solidFill><a:srgbClr val="F7F8FA"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>""")
        append("<p:spTree>$GROUP")
        append(shape(2, "Title", 864_000, 648_000, 10_368_000, 1_476_000, slide.title, 3_600, "20314A", true))
        if (slide.body.isNotBlank()) {
            append(shape(3, "Body", 864_000, 2_232_000, 10_368_000, 3_744_000, slide.body, 2_400, "32475B", false))
        }
        append("</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>")
    }

    private fun shape(
        id: Int,
        name: String,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        text: String,
        fontSize: Int,
        color: String,
        bold: Boolean,
    ) = buildString {
        append("""<p:sp>
            <p:nvSpPr><p:cNvPr id="$id" name="$name"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>
            <p:spPr><a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$width" cy="$height"/></a:xfrm>
            <a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/><a:ln><a:noFill/></a:ln></p:spPr>
            <p:txBody><a:bodyPr wrap="square" lIns="0" rIns="0" tIns="0" bIns="0"><a:normAutofit/></a:bodyPr><a:lstStyle/>
        """.trimIndent())
        text.lineSequence().forEach { line ->
            append("""<a:p><a:r><a:rPr sz="$fontSize" b="${if (bold) 1 else 0}"><a:solidFill>""")
            append("""<a:srgbClr val="$color"/></a:solidFill></a:rPr><a:t>""")
            appendXmlText(line)
            append("</a:t></a:r></a:p>")
        }
        append("</p:txBody></p:sp>")
    }

    private fun StringBuilder.appendXmlText(text: String) {
        text.codePoints().forEach { value ->
            when (value) {
                '&'.code -> append("&amp;")
                '<'.code -> append("&lt;")
                '>'.code -> append("&gt;")
                else -> when (value) {
                    9, in 0x20..0xD7FF, in 0xE000..0xFFFD, in 0x10000..0x10FFFF -> appendCodePoint(value)
                    else -> append('\uFFFD')
                }
            }
        }
    }

    private fun theme() = buildString {
        append("""<a:theme xmlns:a="$DRAWING" name="Mulin"><a:themeElements><a:clrScheme name="Mulin">""")
        val colors = linkedMapOf(
            "dk1" to "20314A", "lt1" to "FFFFFF", "dk2" to "32475B", "lt2" to "F7F8FA",
            "accent1" to "3561A4", "accent2" to "357B75", "accent3" to "A45D42", "accent4" to "6A62A4",
            "accent5" to "556879", "accent6" to "687A44", "hlink" to "345EAC", "folHlink" to "634C91",
        )
        colors.forEach { (name, rgb) -> append("""<a:$name><a:srgbClr val="$rgb"/></a:$name>""") }
        append("""</a:clrScheme><a:fontScheme name="Mulin">""")
        for (family in listOf("majorFont", "minorFont")) {
            append("""<a:$family><a:latin typeface="Arial"/><a:ea typeface=""/><a:cs typeface=""/></a:$family>""")
        }
        append("""</a:fontScheme><a:fmtScheme name="Mulin"><a:fillStyleLst>""")
        val fill = """<a:solidFill><a:schemeClr val="phClr"/></a:solidFill>"""
        repeat(3) { append(fill) }
        append("</a:fillStyleLst><a:lnStyleLst>")
        for (width in listOf(9_525, 25_400, 38_100)) append("""<a:ln w="$width">$fill</a:ln>""")
        append("</a:lnStyleLst><a:effectStyleLst>")
        repeat(3) { append("<a:effectStyle><a:effectLst/></a:effectStyle>") }
        append("</a:effectStyleLst><a:bgFillStyleLst>")
        repeat(3) { append(fill) }
        append("</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>")
    }
}
