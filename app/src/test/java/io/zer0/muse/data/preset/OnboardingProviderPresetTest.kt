package io.zer0.muse.data.preset

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OnboardingProviderPresetTest {

    private val presets by lazy {
        val context: Context = ApplicationProvider.getApplicationContext()
        PresetProviders(context)
    }

    @Test
    fun retiredPresetIsAbsentFromPublicAndInternalLookup() {
        assertNull(presets.byId("preset_siliconflow_free"))
        assertNull(presets.bySpecId("siliconflow_free"))
        assertTrue(presets.all.any { it.id == "preset_custom_openai" })
    }

    @Test
    fun regularSiliconFlowPresetRequiresUserCredentials() {
        val provider = requireNotNull(presets.byId("preset_siliconflow"))
        assertEquals(provider, presets.bySpecId("siliconflow"))
        assertTrue(provider.apiKey.isBlank())
        assertTrue(!provider.allowMissingApiKey)
    }
}
