package io.zer0.muse.data.provider

import io.zer0.ai.ProviderRegistry
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelListCache
import io.zer0.ai.core.Provider
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.ai.core.isToolPkgProvider
import io.zer0.ai.core.parseProviderAddress
import io.zer0.ai.registry.ModelRegistry
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.auth.prepareProviderOAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * v2.x: 供应商模型清单拉取管线(引导页 / 供应商编辑页共用口径)。
 *
 * 流程: 缓存优先(5 分钟 TTL) → URL 多策略补全(用户漏填/多填 /v1 的常见场景) →
 * 拉取 → [ModelRegistry.enhanceForProvider] 能力富化(abilities / modalities / contextWindow) →
 * 写回缓存。无论预置供应商还是自定义 OpenAI 兼容端点,都走同一条链。
 *
 * 401/403 立即失败不做 URL 回退(凭证问题换路径也没用)。
 */
internal object ProviderModelFetcher {

    sealed class Outcome {
        /** 成功: 已富化的模型清单(非空) + 实际命中的配置(含修正后的 baseUrl)。 */
        data class Success(val models: List<Model>, val usedConfig: ProviderConfig) : Outcome()

        /** 失败;[kind] 供调用方映射本地化文案,[message] 为原始诊断信息。 */
        data class Failure(val reason: ProviderProbeFailure) : Outcome()
    }

    /** 拉取并富化模型清单。全策略失败时返回 [Outcome.Failure]。 */
    suspend fun fetch(config: ProviderConfig, forceFresh: Boolean = false, exactAddress: Boolean = false): Outcome =
        withContext(Dispatchers.IO) {
            if (config.isToolPkgProvider) {
                return@withContext withTimeoutOrNull(Provider.HEALTH_CHECK_TIMEOUT_MS) {
                    when (val result = resultOf { ProviderRegistry.createForDiagnostics(config).listModels(config) }) {
                        is Result.Success -> if (result.data.isEmpty()) {
                            Outcome.Failure(ProviderProbeFailure.EMPTY_MODELS)
                        } else {
                            Outcome.Success(result.data, config)
                        }
                        is Result.Error -> Outcome.Failure(result.probeFailure())
                    }
                } ?: Outcome.Failure(ProviderProbeFailure.TIMEOUT)
            }
            if (exactAddress && !canList(config)) return@withContext Outcome.Failure(ProviderProbeFailure.EMPTY_MODELS)
            if (parseProviderAddress(config.resolvedBaseUrl()) == null) return@withContext Outcome.Failure(ProviderProbeFailure.ENDPOINT)
            if (!config.hasProviderCredentials()) return@withContext Outcome.Failure(ProviderProbeFailure.AUTH)
            withTimeoutOrNull(Provider.HEALTH_CHECK_TIMEOUT_MS) { fetchFromEndpoint(config, forceFresh, exactAddress) }
                ?: Outcome.Failure(ProviderProbeFailure.TIMEOUT)
        }

    fun canList(config: ProviderConfig): Boolean = when (val specific = config.resolvedSpecific()) {
        is ProviderSpecificConfig.Anthropic -> specific.modelsPath.isNotBlank()
        else -> true
    }

    private suspend fun fetchFromEndpoint(config: ProviderConfig, forceFresh: Boolean, exactAddress: Boolean): Outcome {
        val authenticated = when (val prepared = resultOf { prepareProviderOAuth(config) }) {
            is Result.Success -> prepared.data
            is Result.Error -> return Outcome.Failure(ProviderProbeFailure.AUTH)
        }
        // 1) 缓存优先(5 分钟 TTL)— 与供应商编辑页共用缓存,避免重复打上游
        if (!forceFresh) {
            val cached = ModelListCache.get(config, forceFresh = false)
            if (cached != null) {
                return if (cached.isEmpty()) {
                    Outcome.Failure(ProviderProbeFailure.EMPTY_MODELS)
                } else {
                    projectModels(cached, config)
                }
            }
        }

        // 2) URL 多策略补全 — 覆盖用户漏填/多填 /v1 的场景
        val base = config.resolvedBaseUrl().trimEnd('/')
        val urlsToTry = mutableListOf<String>()
        if (exactAddress || config.oauthConfig != null) {
            urlsToTry.add(base)
        } else if (base.isNotBlank()) {
            urlsToTry.add(base)
            if (!base.endsWith("/v1") && !base.endsWith("/v1beta")) {
                urlsToTry.add("$base/v1")
            } else if (base.endsWith("/v1")) {
                urlsToTry.add(base.removeSuffix("/v1"))
            }
        } else {
            urlsToTry.add(config.baseUrl)
        }

        var lastError = ProviderProbeFailure.OTHER
        var sawEmpty = false
        for (url in urlsToTry) {
            val cfg = config.copy(baseUrl = url)
            val requestConfig = authenticated.copy(baseUrl = url)
            val result = resultOf { ProviderRegistry.createForDiagnostics(requestConfig).listModels(requestConfig) }
            val models = result.getOrNull()
            if (models != null) {
                if (models.isEmpty()) {
                    sawEmpty = true
                    continue
                }
                // 3) 逐个富化 — 自动推导 abilities / modalities / contextWindow,
                //    保证视觉/推理三态判定在引导阶段就已生效
                ModelListCache.put(cfg, models)
                return projectModels(models, cfg)
            }
            if (result is Result.Error) {
                lastError = result.probeFailure()
                if (lastError in setOf(
                        ProviderProbeFailure.AUTH, ProviderProbeFailure.PERMISSION, ProviderProbeFailure.QUOTA,
                        ProviderProbeFailure.RATE_LIMIT, ProviderProbeFailure.MODEL, ProviderProbeFailure.SERVER,
                    )
                ) {
                    return Outcome.Failure(lastError)
                }
            }
        }
        return Outcome.Failure(if (sawEmpty) ProviderProbeFailure.EMPTY_MODELS else lastError)
    }

    private fun projectModels(models: List<Model>, config: ProviderConfig): Outcome {
        val available = models.map { ModelRegistry.enhanceForProvider(it, config) }.filterNot { it.catalogUnavailable }
        return if (available.isEmpty()) {
            Outcome.Failure(ProviderProbeFailure.EMPTY_MODELS)
        } else {
            Outcome.Success(available, config)
        }
    }
}

internal fun mergeDiscoveredModels(config: ProviderConfig, discovered: List<Model>): List<Model> {
    val knownIds = config.models.mapTo(mutableSetOf()) { it.id }
    return config.models + discovered.mapNotNull { model ->
        if (model.id.isBlank() || model.id in config.hiddenModelIds || !knownIds.add(model.id)) {
            null
        } else {
            model.copy(providerId = config.id)
        }
    }
}
