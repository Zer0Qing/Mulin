package io.zer0.muse.ui.common.form

import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.ui.common.icons.MuseIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MuseSwitchDirectionTest {
    @Test
    fun physicalThumbPositionInvertsInRtl() {
        assertEquals(2f, museSwitchThumbX(false, LayoutDirection.Ltr, 2f, 22f))
        assertEquals(22f, museSwitchThumbX(true, LayoutDirection.Ltr, 2f, 22f))
        assertEquals(22f, museSwitchThumbX(false, LayoutDirection.Rtl, 2f, 22f))
        assertEquals(2f, museSwitchThumbX(true, LayoutDirection.Rtl, 2f, 22f))
    }

    @Test
    fun navigationIconsMirrorWithLayoutDirection() {
        assertTrue(MuseIcons.chevronRight.autoMirror)
        assertTrue(MuseIcons.chevronLeft.autoMirror)
        assertTrue(MuseIcons.arrowLeft.autoMirror)
        assertTrue(MuseIcons.arrowRight.autoMirror)
    }
}
