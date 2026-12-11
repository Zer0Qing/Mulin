package io.zer0.muse.util

import android.content.res.Configuration
import android.os.LocaleList
import android.view.View
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RuntimeLocaleConfigurationTest {
    @Test
    fun localeChangesPreserveTheCurrentWindowAndFontConfiguration() {
        val deviceLocales = LocaleList(Locale.JAPAN, Locale.US)
        val original = Configuration().apply {
            setLocales(deviceLocales)
            orientation = Configuration.ORIENTATION_PORTRAIT
            screenWidthDp = 360
        }
        val rotated = Configuration(original).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
            screenWidthDp = 760
            fontScale = 1.5f
            uiMode = Configuration.UI_MODE_NIGHT_YES
        }

        val explicit = localeConfiguration(rotated, deviceLocales, "pt-rBR")
        assertEquals("pt-BR", explicit.locales[0].toLanguageTag())
        assertEquals(Configuration.ORIENTATION_LANDSCAPE, explicit.orientation)
        assertEquals(760, explicit.screenWidthDp)
        assertEquals(1.5f, explicit.fontScale)
        assertEquals(Configuration.UI_MODE_NIGHT_YES, explicit.uiMode)

        val restored = localeConfiguration(explicit, deviceLocales, AppLocales.SYSTEM)
        assertEquals(deviceLocales, restored.locales)
        assertEquals(deviceLocales, rotated.locales)
        assertEquals(760, restored.screenWidthDp)
    }

    @Test
    fun followsTheSystemWritingDirectionAfterLeavingAnExplicitLanguage() {
        val locales = LocaleList(Locale.forLanguageTag("ar"), Locale.US)
        val explicit = localeConfiguration(Configuration(), locales, "en")
        assertEquals(View.LAYOUT_DIRECTION_LTR, explicit.layoutDirection)
        assertEquals(View.LAYOUT_DIRECTION_RTL, localeConfiguration(explicit, locales, AppLocales.SYSTEM).layoutDirection)
    }
}
