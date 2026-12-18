package io.zer0.muse.data.plugin

import android.content.Context
import io.zer0.ai.decorator.requiresWriteAuthorization
import io.zer0.ai.core.Provider
import io.zer0.ai.core.ProviderCategory
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ToolPkgProviderReference
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.runtime.NodeLauncher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID

internal class ToolPkgProviderService(
    private val context: Context,
    private val host: ToolPkgHost,
    private val sessions: SessionRepository,
) {
    data class Registration(
        val packageId: String,
        val packageName: String,
        val publisherFingerprint: String,
        val registrationId: String,
        val displayName: String,
        val installation: Installation,
    ) {
        val routeId: String get() = ToolPkgProviderReference.routeId(packageId, publisherFingerprint, registrationId)

        fun draft(): ProviderConfig = ProviderConfig(
            id = routeId,
            displayName = displayName,
            category = ProviderCategory.CUSTOM,
            allowImplicitChatSelection = false,
            toolPkg = ToolPkgProviderReference(packageId, publisherFingerprint, registrationId, "", ""),
        )
    }

    @Serializable
    data class Installation(
        val contentIdentity: String,
        val installedAt: Long,
        val publisherTrustedAt: Long,
        val providerGrant: PluginCapabilityGrant,
        val networkGrant: PluginCapabilityGrant,
    )

    @Serializable
    private data class Consent(
        val reference: ToolPkgProviderReference,
        val installation: Installation,
        val encryptedKey: String,
    )

    private val writes = Mutex()
    private val consentChanges = MutableStateFlow(0)
    private val manager get() = host.manager
    private val settings get() = host.settings

    fun failure(issue: ToolPkgProviderIssue): ToolPkgProviderFailure = ToolPkgProviderFailure(
        issue,
        context.getString(
            when (issue) {
                ToolPkgProviderIssue.UNAVAILABLE -> R.string.toolpkg_provider_unavailable
                ToolPkgProviderIssue.CONSENT -> R.string.toolpkg_provider_consent_required
                ToolPkgProviderIssue.SOURCE -> R.string.toolpkg_provider_source_unavailable
                ToolPkgProviderIssue.UNSUPPORTED -> R.string.toolpkg_provider_unsupported
                ToolPkgProviderIssue.ENDPOINT -> R.string.toolpkg_provider_endpoint_rejected
                ToolPkgProviderIssue.CONNECTION -> R.string.toolpkg_provider_connection_failed
                ToolPkgProviderIssue.CALLBACK -> R.string.toolpkg_provider_callback_failed
                ToolPkgProviderIssue.EMPTY -> R.string.toolpkg_missing_model
                ToolPkgProviderIssue.RUNTIME -> R.string.toolpkg_provider_runtime_missing
            },
        ),
    )

    fun provider(config: ProviderConfig): Provider = ToolPkgProviderAdapter(config, ::invoke, ::failure)

    suspend fun discover(): List<Registration> = withContext(Dispatchers.IO) {
        if (!host.enabled()) return@withContext emptyList()
        if (!NodeLauncher.isAvailable(context)) throw failure(ToolPkgProviderIssue.RUNTIME)
        manager.list().mapNotNull { plugin ->
            val state = installation(plugin) ?: return@mapNotNull null
            try {
                val args = buildJsonObject { put("op", "providerCatalog") }
                val catalog = host.dispatch(plugin.id, state.contentIdentity, args) as? JsonObject
                (catalog?.get("providers") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    .mapNotNull provider@{ item ->
                        val registrationId = item.string("id")?.trim()?.takeIf {
                            it.length in 1..128 && it.none(Char::isISOControl)
                        } ?: return@provider null
                        val title = item.string("title").orEmpty().take(128).filterNot(Char::isISOControl)
                        Registration(
                            plugin.id,
                            plugin.name,
                            plugin.publisherKeyFingerprint,
                            registrationId,
                            title.ifBlank { registrationId },
                            state,
                        )
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Logger.w("ToolPkgProvider", "A signed package did not return a provider catalog")
                null
            }
        }.flatten()
    }

    suspend fun authorize(
        registration: Registration,
        previous: ProviderConfig?,
        address: String,
        key: String,
        shareTools: Boolean,
    ): ProviderConfig = withContext(Dispatchers.IO) {
        val endpoint = ToolPkgProviderInvocation.endpoint(address) ?: throw failure(ToolPkgProviderIssue.ENDPOINT)
        require(key.length <= 8192 && key.none(Char::isISOControl))
        val current = discover().singleOrNull { it.routeId == registration.routeId && it.installation == registration.installation }
            ?: throw failure(ToolPkgProviderIssue.UNAVAILABLE)
        val ref = ToolPkgProviderReference(
            current.packageId,
            current.publisherFingerprint,
            current.registrationId,
            endpoint.toString(),
            UUID.randomUUID().toString(),
            shareTools,
        )
        val config = current.draft().copy(models = previous?.models.orEmpty(), toolPkg = ref)
        val encrypted = SecureKeyStore.encrypt(key)
        writes.withLock {
            if (!host.enabled() || current.installation != installation(ref)) throw failure(ToolPkgProviderIssue.UNAVAILABLE)
            if (previous == null && settings.getAllProviders().any { it.id == config.id }) throw failure(ToolPkgProviderIssue.CONSENT)
            settings.saveProviderAndDefault(config, null, expected = previous)
            AtomicFileStore.writeText(
                file(config.id),
                AppJson.encodeToString(Consent.serializer(), Consent(ref, current.installation, encrypted)),
            )
            consentChanges.update { it + 1 }
            config
        }
    }

    suspend fun revoke(config: ProviderConfig) = withContext(Dispatchers.IO) {
        writes.withLock {
            AtomicFileStore.writeText(file(config.id), "")
            consentChanges.update { it + 1 }
        }
    }

    suspend fun isAuthorized(config: ProviderConfig): Boolean = withContext(Dispatchers.IO) {
        val ref = config.toolPkg ?: return@withContext false
        val record = consent(config.id) ?: return@withContext false
        host.enabled() && record.reference == ref && record.installation == installation(ref)
    }

    suspend fun test(config: ProviderConfig, modelId: String = "") {
        val result = invoke(config, ToolPkgProviderMethod.TEST, modelId, null, false) { }
        if (!providerConnectionSucceeded(result)) throw failure(ToolPkgProviderIssue.CONNECTION)
    }

    suspend fun refreshModels(config: ProviderConfig): ProviderConfig {
        val models = provider(config).listModels(config)
        if (models.isEmpty()) throw failure(ToolPkgProviderIssue.EMPTY)
        return writes.withLock {
            if (!isAuthorized(config)) throw failure(ToolPkgProviderIssue.CONSENT)
            val next = config.copy(models = (config.models + models).distinctBy { it.id })
            settings.saveProviderAndDefault(next, null, expected = config)
            next
        }
    }

    private suspend fun invoke(
        config: ProviderConfig,
        method: ToolPkgProviderMethod,
        modelId: String,
        request: io.zer0.ai.core.ChatRequest?,
        stream: Boolean,
        progress: suspend (JsonElement) -> Unit,
    ): JsonElement = withContext(Dispatchers.IO) {
        // 插件收到事件就持有明文，宿主不能保证其每次写体都重新校验。
        if (request?.requiresWriteAuthorization == true) throw failure(ToolPkgProviderIssue.UNSUPPORTED)
        val ref = config.toolPkg?.takeIf { it.matches(config.id) } ?: throw failure(ToolPkgProviderIssue.UNSUPPORTED)
        val record = consent(config.id)?.takeIf { it.reference == ref } ?: throw failure(ToolPkgProviderIssue.CONSENT)
        val endpoint = ToolPkgProviderInvocation.endpoint(ref.endpoint) ?: throw failure(ToolPkgProviderIssue.ENDPOINT)
        val origin = kotlin.coroutines.coroutineContext[PluginSessionContext]
        val sourceId = request?.sessionId
        if (request != null && (
                sourceId.isNullOrBlank() || sourceId == PluginChatBridge.SESSION_PLACEHOLDER ||
                    (origin != null && origin.sessionId != sourceId)
                )
        ) {
            throw failure(ToolPkgProviderIssue.SOURCE)
        }
        val source = sourceId?.let { sessions.getSessionById(it) }
        val sourceSpace = sourceId?.let { settings.currentSpaceIdFlow.first() }
        val validate: suspend () -> Unit = {
            if (!host.enabled() || record.installation != installation(ref)) {
                throw failure(ToolPkgProviderIssue.UNAVAILABLE)
            }
            val current = settings.getProviderById(config.id)
            if (current?.toolPkg != ref || consent(config.id) != record ||
                (request != null && current.models.none { it.id == modelId })
            ) {
                throw failure(ToolPkgProviderIssue.CONSENT)
            }
            if (sourceId != null) {
                val actual = sessions.getSessionById(sourceId)
                if (source == null || actual == null || actual.deletedAt != null || actual.archived || actual.isMiniPhone ||
                    actual.externalA2aSession || source.assistantId != actual.assistantId ||
                    settings.currentSpaceIdFlow.first() != sourceSpace ||
                    (origin?.execution?.spaceId != null && origin.execution.spaceId != sourceSpace) ||
                    origin?.execution?.mayExecute?.invoke() == false ||
                    (origin?.assistantId != null && origin.assistantId != actual.assistantId)
                ) {
                    throw failure(ToolPkgProviderIssue.SOURCE)
                }
            }
        }
        if (!NodeLauncher.isAvailable(context)) throw failure(ToolPkgProviderIssue.RUNTIME)
        val invocation = ToolPkgProviderInvocation(ref.packageId, record.installation.contentIdentity, endpoint, validate)
        validate()
        val key = SecureKeyStore.decryptOrNull(record.encryptedKey) ?: throw failure(ToolPkgProviderIssue.CONSENT)
        val args = buildJsonObject {
            put("op", "provider")
            put("id", ref.registrationId)
            put("method", method.wireName)
            put("formal", true)
            put("event", providerEvent(config, key, method, UUID.randomUUID().toString(), modelId, request, stream))
        }
        try {
            withContext(invocation + ToolPkgStreamContext(progress)) {
                val changes = merge(
                    consentChanges.map { Unit },
                    manager.revisionFlow.map { Unit },
                    manager.publisherFlow.map { Unit },
                    host.ledger.permissions.map { Unit },
                    settings.pluginsGloballyEnabledFlow.map { Unit },
                )
                withToolPkgProviderLease(validate, changes) {
                    host.dispatch(ref.packageId, record.installation.contentIdentity, args)
                }
            }.also {
                invocation.bridgeIssue?.let { issue -> throw failure(issue) }
                if ((it as? JsonObject)?.get("unsupported") == kotlinx.serialization.json.JsonPrimitive(true)) {
                    throw failure(ToolPkgProviderIssue.UNSUPPORTED)
                }
                if ((it as? JsonObject)?.get("success") == kotlinx.serialization.json.JsonPrimitive(false)) {
                    throw failure(
                        if (method == ToolPkgProviderMethod.TEST) ToolPkgProviderIssue.CONNECTION else ToolPkgProviderIssue.CALLBACK,
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (invalid: ToolPkgProviderFailure) {
            throw invalid
        } catch (_: Exception) {
            // Callback errors can contain the credential and the submitted conversation.
            throw failure(invocation.bridgeIssue ?: ToolPkgProviderIssue.CALLBACK)
        }
    }

    private fun file(id: String): File {
        require(id.matches(Regex("toolpkg-provider-[0-9a-f]{64}")))
        return File(context.noBackupFilesDir, "toolpkg-providers/$id.json")
    }

    private fun consent(id: String): Consent? {
        val file = file(id)
        if (!file.isFile) return null
        return try {
            file.readText().takeIf(String::isNotBlank)?.let { AppJson.decodeFromString<Consent>(it) }
        } catch (_: Exception) {
            Logger.w("ToolPkgProvider", "Provider consent could not be read")
            null
        }
    }

    private fun installation(ref: ToolPkgProviderReference): Installation? =
        manager.findPlugin(ref.packageId)?.takeIf { it.publisherKeyFingerprint == ref.publisherFingerprint }?.let(::installation)

    private fun installation(plugin: PluginManager.InstalledPlugin): Installation? {
        if (!plugin.toolPkgMain || !host.currentPackage(plugin.id, plugin.contentSha256) ||
            plugin.signatureStatus != PluginSecurityGate.SignatureStatus.VALID_TRUSTED ||
            !host.permitted(plugin, ToolPkgFeatures.PROVIDER) || !host.permitted(plugin, "network")
        ) {
            return null
        }
        val publisher = manager.publisherFlow.value.firstOrNull {
            it.publisherId == plugin.publisherId && it.fingerprint == plugin.publisherKeyFingerprint
        } ?: return null
        val grants = host.ledger.permissionView(plugin.id).grants
        val provider = grants[ToolPkgFeatures.PROVIDER]?.takeIf { it.allowed } ?: return null
        val network = grants["network"]?.takeIf { it.allowed } ?: return null
        return Installation(plugin.contentSha256, plugin.installedAt, publisher.trustedAt, provider, network)
    }
}
