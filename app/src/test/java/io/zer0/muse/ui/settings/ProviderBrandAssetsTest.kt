package io.zer0.muse.ui.settings

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.ProviderCategory
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.data.preset.PresetProviders
import io.zer0.muse.ui.common.icons.ProviderMark
import io.zer0.muse.ui.theme.presets.ForestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProviderBrandAssetsTest {
    private val presets by lazy { PresetProviders(ApplicationProvider.getApplicationContext<Context>()) }

    @Test
    fun builtInCatalogUsesEveryContourAndRoutesRelaysToSharedMarks() {
        val marks = presets.all.associate { it.id to providerMark(it, presets) }

        assertEquals(ProviderMark.entries.toSet(), marks.values.toSet())
        assertEquals(ProviderMark.Node, marks["preset_custom_openai"])
        presets.relay.forEach { assertEquals(it.id, ProviderMark.Relay, marks[it.id]) }
        listOf("openrouter", "deepinfra", "siliconflow", "modelscope").forEach { specId ->
            assertEquals(specId, ProviderMark.Relay, marks["preset_$specId"])
        }
        assertEquals(ProviderMark.OpenAi, marks["preset_openai"])
        assertEquals(ProviderMark.Anthropic, marks["preset_anthropic"])
        assertEquals(ProviderMark.Gemini, marks["preset_gemini"])
        assertEquals(ProviderMark.DeepSeek, marks["preset_deepseek"])
    }

    @Test
    fun renamedAndLegacyPresetsUseTheirOwnMarkIncludingPlanVariants() {
        val openAi = preset("openai")
        val renamed = instantiateProviderPreset(openAi).copy(displayName = "My service")

        assertEquals(ProviderMark.OpenAi, providerMark(renamed, presets))
        assertEquals(ProviderMark.OpenAi, providerMark(openAi.copy(specId = null), presets))
        assertEquals(ProviderMark.OpenAi, providerMark(preset("openai_codex"), presets))
        assertEquals(ProviderMark.Xai, providerMark(preset("xai_oauth"), presets))
        assertEquals(ProviderMark.Qwen, providerMark(preset("dashscope_coding"), presets))
        assertEquals(ProviderMark.MiniMax, providerMark(preset("minimax_token_plan"), presets))
    }

    @Test
    fun customAndProxyProvidersDoNotInheritBrandFromDisplayNameOrProtocol() {
        ProviderType.entries.forEach { type ->
            val custom = ProviderConfig(id = "custom", displayName = "OpenAI / Gemini / Anthropic", type = type)
            assertEquals(ProviderMark.Node, providerMark(custom, presets))
            assertEquals(ProviderMark.Relay, providerMark(custom.copy(category = ProviderCategory.RELAY), presets))
        }
        val openAi = preset("openai")
        assertEquals(ProviderMark.Node, providerMark(openAi.copy(displayName = "  "), presets))
        assertEquals(ProviderMark.Node, providerMark(openAi.copy(category = ProviderCategory.CUSTOM), presets))
        assertEquals(ProviderMark.Relay, providerMark(openAi.copy(type = ProviderType.ANTHROPIC), presets))
        val officialHost = java.net.URI(openAi.resolvedBaseUrl()).host
        listOf(
            "https://relay.example.invalid/v1",
            "https://$officialHost.relay.example.invalid/v1",
            "https://$officialHost:8443/v1",
            "https://user@$officialHost/v1",
        ).forEach { address ->
            assertEquals(ProviderMark.Relay, providerMark(openAi.copy(baseUrl = address), presets))
        }
    }

    @Test
    fun markInkIsNeutralAndReadableAcrossLightDarkAndColoredSurfaces() {
        val containers = listOf(ForestTheme.lightScheme, ForestTheme.darkScheme).flatMap { scheme ->
            listOf(scheme.surface, scheme.surfaceVariant, scheme.primaryContainer)
        } + listOf(Color(0xFF2A7A55), Color(0xFFE3BDF5))

        containers.forEach { container ->
            val ink = providerMarkTint(container)
            val light = maxOf(ink.luminance(), container.luminance())
            val dark = minOf(ink.luminance(), container.luminance())
            assertTrue(ink == Color.Black || ink == Color.White)
            assertTrue((light + 0.05f) / (dark + 0.05f) >= 4.5f)
        }
    }

    private fun preset(specId: String) = requireNotNull(presets.bySpecId(specId))
}
