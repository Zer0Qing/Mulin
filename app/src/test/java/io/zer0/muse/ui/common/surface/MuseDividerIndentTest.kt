package io.zer0.muse.ui.common.surface

import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.theme.MuseSettingsSizes
import org.junit.Assert.assertEquals
import org.junit.Test

class MuseDividerIndentTest {

    @Test
    fun `无 leading 图标时缩进等于行内边距`() {
        assertEquals(MuseSettingsSizes.dividerIndentNoIcon, museDividerStartIndent(hasLeading = false))
        assertEquals(14.dp, museDividerStartIndent(hasLeading = false))
    }

    @Test
    fun `有 leading 图标时缩进等于边距加图标加间距`() {
        val expected = MuseSettingsSizes.dividerIndentNoIcon + MuseSettingsSizes.leadingIconSize + io.zer0.muse.ui.theme.MuseSpacing.md
        assertEquals(expected, museDividerStartIndent(hasLeading = true))
        assertEquals(46.dp, museDividerStartIndent(hasLeading = true))
    }
}
