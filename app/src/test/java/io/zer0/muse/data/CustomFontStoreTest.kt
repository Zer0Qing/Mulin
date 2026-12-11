package io.zer0.muse.data

import java.io.DataOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CustomFontStoreTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun recognizesTheFontFormatFromItsTableDirectoryInsteadOfItsFileName() {
        assertEquals("ttf", CustomFontStore.fontExtension(fontHeader("first.otf", 0x00010000, 28, 4)))
        assertEquals("otf", CustomFontStore.fontExtension(fontHeader("second.ttf", 0x4f54544f, 28, 4)))
    }

    @Test
    fun rejectsTruncatedOrOutOfRangeFontTables() {
        assertNull(CustomFontStore.fontExtension(fontHeader("too-long.ttf", 0x00010000, 28, 40)))
        assertNull(CustomFontStore.fontExtension(fontHeader("overflow.otf", 0x4f54544f, -1, 4)))
        assertNull(CustomFontStore.fontExtension(fontHeader("before-directory.ttf", 0x00010000, 12, 4)))
        assertNull(CustomFontStore.fontExtension(files.newFile("unrecognized.ttf").apply { writeText("This is not a font") }))
    }

    private fun fontHeader(name: String, signature: Int, offset: Int, tableSize: Int): File =
        files.newFile(name).also { file ->
            DataOutputStream(file.outputStream()).use { data ->
                data.writeInt(signature)
                data.writeShort(1)
                data.writeShort(16)
                data.writeShort(0)
                data.writeShort(0)
                data.writeInt(0x68656164)
                data.writeInt(0)
                data.writeInt(offset)
                data.writeInt(tableSize)
                data.writeInt(0)
            }
        }
}
