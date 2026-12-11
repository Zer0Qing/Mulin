package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import io.zer0.ai.core.ProviderCategory
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.data.preset.PresetProviders
import io.zer0.muse.ui.common.icons.ProviderMark
import io.zer0.muse.ui.theme.MuseIconSizes
import java.net.URI
import org.koin.compose.koinInject

internal fun providerMark(config: ProviderConfig, presets: PresetProviders): ProviderMark {
    if (config.displayName.isBlank() || config.category == ProviderCategory.CUSTOM) return ProviderMark.Node

    val specId = config.specId ?: config.id.takeIf { it.startsWith("preset_") }?.removePrefix("preset_")
    if (specId == "custom_openai") return ProviderMark.Node
    if (config.category == ProviderCategory.RELAY) return ProviderMark.Relay

    val mark = when (specId) {
        "openai", "openai_codex" -> ProviderMark.OpenAi
        "anthropic" -> ProviderMark.Anthropic
        "gemini" -> ProviderMark.Gemini
        "xai", "xai_oauth" -> ProviderMark.Xai
        "github_copilot" -> ProviderMark.Copilot
        "groq" -> ProviderMark.Groq
        "mistral" -> ProviderMark.Mistral
        "perplexity" -> ProviderMark.Perplexity
        "ollama" -> ProviderMark.Ollama
        "deepseek" -> ProviderMark.DeepSeek
        "qwen", "dashscope_coding" -> ProviderMark.Qwen
        "zhipu", "zhipu_coding" -> ProviderMark.Zhipu
        "moonshot", "kimi_coding" -> ProviderMark.Kimi
        "doubao", "volcengine_coding" -> ProviderMark.Doubao
        "baichuan" -> ProviderMark.Baichuan
        "lingyi" -> ProviderMark.Yi
        "stepfun" -> ProviderMark.StepFun
        "hunyuan" -> ProviderMark.Hunyuan
        "baidu_cloud" -> ProviderMark.Baidu
        "mimo", "mimo_token_plan" -> ProviderMark.Mimo
        "agnes" -> ProviderMark.Agnes
        "minimax", "minimax_token_plan" -> ProviderMark.MiniMax
        "together", "openrouter", "deepinfra", "fireworks", "siliconflow", "modelscope", "infini",
        "opencode", "api2d", "aihubmix", "deepbricks", "oneapi", "newapi",
        -> return ProviderMark.Relay
        else -> return ProviderMark.Node
    }

    // A preset can keep its identity after renaming. An edited proxy endpoint needs a relay mark.
    val preset = specId?.let(presets::bySpecId) ?: return ProviderMark.Node
    val canonical = serviceOrigin(preset.baseUrl.ifBlank { preset.resolvedBaseUrl() }) ?: return ProviderMark.Node
    val configured = serviceOrigin(config.baseUrl.trim().ifBlank { config.resolvedBaseUrl() })
    return if (configured == canonical) mark else ProviderMark.Relay
}

private data class ServiceOrigin(val scheme: String, val host: String, val port: Int)

private fun serviceOrigin(address: String): ServiceOrigin? {
    val uri = runCatching { URI(address) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (uri.userInfo != null || (scheme != "https" && scheme != "http")) return null
    val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
    return ServiceOrigin(scheme, host, port)
}

internal fun providerMarkTint(containerColor: Color): Color =
    // This is where black and white produce equal contrast against the container.
    if (containerColor.luminance() >= 0.179f) Color.Black else Color.White

@Composable
fun providerDisplayTypeName(type: ProviderType): String = when (type) {
    ProviderType.OPENAI -> stringResource(R.string.settings_provider_type_openai)
    ProviderType.ANTHROPIC -> stringResource(R.string.settings_provider_type_anthropic)
    ProviderType.GEMINI -> stringResource(R.string.settings_provider_type_gemini)
    ProviderType.OPENAI_RESPONSES -> stringResource(R.string.settings_provider_type_openai_responses)
}

@Composable
internal fun ProviderLogo(
    provider: ProviderConfig?,
    modifier: Modifier = Modifier,
    size: Dp = MuseIconSizes.icon,
    containerColor: Color = MaterialTheme.colorScheme.surface,
) {
    val mark = if (provider == null) {
        ProviderMark.Node
    } else {
        val presets: PresetProviders = koinInject()
        remember(provider, presets) { providerMark(provider, presets) }
    }
    Icon(
        imageVector = mark.vector,
        contentDescription = null,
        tint = providerMarkTint(containerColor),
        modifier = modifier.size(size),
    )
}
