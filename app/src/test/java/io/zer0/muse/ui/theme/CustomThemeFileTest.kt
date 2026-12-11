package io.zer0.muse.ui.theme

import io.zer0.common.AppJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CustomThemeFileTest {
    @Test
    fun rejectsUnrelatedJsonAndOutOfRangeColors() {
        assertNull(CustomThemeFile.parse("{}"))
        assertNull(CustomThemeFile.parse("[]"))
        assertNull(CustomThemeFile.parse("""{"name":"Theme","primaryColorArgb":4294967296}"""))
        assertNull(CustomThemeFile.parse("""{"name":"Theme","primaryColorArgb":123,"tertiaryColorArgb":-2147483649}"""))
        assertNull(CustomThemeFile.parse("""{"name":"Theme","primaryColorArgb":null}"""))
    }

    @Test
    fun rejectsMalformedJsonAndInvalidFieldTypes() {
        assertNull(CustomThemeFile.parse("""{"name":"""))
        assertNull(CustomThemeFile.parse("""{"primaryColorArgb":123,"secondaryColorArgb":{"value":255}}"""))
        assertNull(CustomThemeFile.parse("""{"name":"Theme","primaryColorArgb":"123"}"""))
    }

    @Test
    fun roundTripsExportAndStabilizesOldFilesWithoutAnId() {
        val exported = CustomTheme(id = "from-muse", name = "Forest", primaryColorArgb = -1, secondaryColorArgb = 0xFF55BC78)
        assertEquals(exported, CustomThemeFile.parse(AppJson.encodeToString(CustomTheme.serializer(), exported)))
        val legacy = """{"name":"Forest","primaryColorArgb":4278190080}"""
        val parsed = requireNotNull(CustomThemeFile.parse(legacy))
        assertEquals(parsed, CustomThemeFile.parse(legacy))
        assertEquals(parsed, CustomThemeFile.parse("""{"id":null,"name":"Forest","primaryColorArgb":4278190080}"""))
        assertEquals(4278190080L, parsed.primaryColorArgb)
    }

    @Test
    fun importPreservesPresetIdsAndReusesAnExistingCopy() {
        val theme = CustomTheme(id = "mono", name = "New Mono")
        val copy = CustomThemeFile.resolveImport(theme, emptyList())
        assertNotEquals(theme.id, copy.id)
        assertEquals(copy, CustomThemeFile.resolveImport(theme, listOf(copy)))

        val local = CustomTheme(id = "local", name = "Local")
        val revised = local.copy(name = "Revised")
        val revisedCopy = CustomThemeFile.resolveImport(revised, listOf(local))
        assertNotEquals(local.id, revisedCopy.id)
        assertEquals(local, CustomThemeFile.resolveImport(local, listOf(local, revisedCopy)))
        assertEquals(revisedCopy, CustomThemeFile.resolveImport(revised, listOf(revisedCopy)))
    }
}
