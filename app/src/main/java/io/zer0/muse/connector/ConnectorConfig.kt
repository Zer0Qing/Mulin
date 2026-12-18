package io.zer0.muse.connector

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.auth.OAuthManager
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Callback
import java.io.File
import java.util.UUID

/**
 * v1.0.92: OAuth 连接器配置 — 通用 OAuth2 服务接入。
 *
 * 连接流程复用 [io.zer0.muse.auth.OAuthManager](授权码 + PKCE),
 * 回调统一走 `io.zer0.muse://oauth/callback`;token 由 OAuthManager 的
 * 加密凭证存储按连接器与授权版本隔离，旧配置继续使用原键。
 */
@Serializable
data class ConnectorConfig(
    val id: String,
    val name: String = "",
    /** 授权端点(如 https://github.com/login/oauth/authorize)。 */
    val authorizeUrl: String = "",
    /** token 交换端点(如 https://github.com/login/oauth/access_token)。 */
    val tokenUrl: String = "",
    /** 空格分隔的 scope。 */
    val scope: String = "",
    val clientId: String = "",
    /** 应用密钥(公共客户端可留空);存储时加密。 */
    val clientSecret: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val apiOrigin: String = "",
    val authRevision: String = "",
    val documentGrants: List<ConnectorDocumentGrant>? = null,
    val accessRevision: String = "",
) {
    internal val credentialId: String
        get() = if (authRevision.isBlank()) "connector_$id" else "connector_${id}_$authRevision"

    internal fun sameAuthorization(other: ConnectorConfig): Boolean =
        id == other.id && authorizeUrl == other.authorizeUrl && tokenUrl == other.tokenUrl &&
            clientId == other.clientId && clientSecret == other.clientSecret && scope == other.scope &&
            connectorApiOrigin(apiOrigin, tokenUrl) == connectorApiOrigin(other.apiOrigin, other.tokenUrl)
}

/**
 * 连接器配置存储 — filesDir/connector_configs.json(原子写),
 * clientSecret 经 [SecureKeyStore] 加密后落盘。
 */
class ConnectorStore internal constructor(
    private val file: File,
    private val cipher: SecureKeyCipher = SecureKeyStore,
    private val revoke: suspend (String) -> Unit = { key ->
        checkNotNull(OAuthManager.secureStoreOrNull())
        OAuthManager.revokeStoredToken(key)
    },
    private val write: (File, String) -> Unit = AtomicFileStore::writeText,
) {
    constructor(context: Context) : this(File(context.filesDir, "connector_configs.json")) {
        access = ConnectorAccessStore(context.applicationContext)
    }

    internal var access: ConnectorAccessStore? = null
        private set

    @Serializable
    private data class Payload(
        val connectors: List<ConnectorConfig>,
        val retired: Set<String> = emptySet(),
    )

    private suspend fun read(): Payload {
        if (!file.exists()) return Payload(emptyList())
        val saved = AppJson.decodeFromString(Payload.serializer(), file.readText())
        check(saved.connectors.all { it.id.isNotBlank() })
        check(saved.connectors.distinctBy { it.id }.size == saved.connectors.size)
        return saved.copy(
            connectors = saved.connectors.map { config ->
                if (config.clientSecret.isEmpty()) {
                    config
                } else {
                    config.copy(clientSecret = checkNotNull(cipher.decryptOrNull(config.clientSecret)))
                }
            },
        )
    }

    suspend fun load(): List<ConnectorConfig> = loadOrNull().orEmpty()

    suspend fun loadOrNull(): List<ConnectorConfig>? = loadOrNull(retryCleanup = true)

    internal suspend fun loadOrNull(retryCleanup: Boolean): List<ConnectorConfig>? = withContext(Dispatchers.IO) {
        resultOf {
            val current = lock.withLock { read() }
            if (!retryCleanup || current.retired.isEmpty()) {
                current.connectors
            } else {
                cleanupRetired()
                lock.withLock { read().connectors }
            }
        }.onError { _, _ -> Logger.w(TAG, "连接器配置读取失败，保留原文件") }.getOrNull()
    }

    private suspend fun containsAuthorization(expected: ConnectorConfig): Boolean =
        read().connectors.any { it.credentialId == expected.credentialId && it.sameAuthorization(expected) }

    // 浏览器回调可能晚于改址或删除，校验和落盘须在同一临界区。
    internal suspend fun persistIfCurrent(expected: ConnectorConfig, persist: suspend () -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            check(containsAuthorization(expected))
            persist()
        }
    }

    internal suspend fun save(connectors: List<ConnectorConfig>, expected: List<ConnectorConfig> = emptyList()): List<ConnectorConfig> =
        withContext(Dispatchers.IO) {
            val saved = lock.withLock {
                val current = read()
                check(current.connectors == expected)
                require(connectors.all { it.id.isNotBlank() } && connectors.distinctBy { it.id }.size == connectors.size)
                val before = current.connectors.associateBy { it.id }
                val updated = connectors.map { config ->
                    val old = before[config.id]
                    val revision = if (old != null && old.sameAuthorization(config)) {
                        old.authRevision
                    } else {
                        UUID.randomUUID().toString()
                    }
                    val origin = connectorApiOrigin(config.apiOrigin, config.tokenUrl)
                    val grants = when {
                        !isFeishuDocumentOrigin(origin) -> null
                        old == null -> emptyList()
                        old.sameAuthorization(config) -> old.documentGrants
                        else -> emptyList()
                    }
                    config.copy(authRevision = revision, documentGrants = grants, accessRevision = old?.accessRevision.orEmpty())
                }
                val retired = current.retired + before.values.map { it.credentialId } - updated.map { it.credentialId }.toSet()
                val next = Payload(updated, retired)
                persist(next)
                cancelRetiredCalls(retired)
                next
            }
            if (saved.retired.isNotEmpty()) cleanupRetired()
            saved.connectors
        }

    internal suspend fun disconnect(expected: ConnectorConfig): List<ConnectorConfig> = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = read()
            check(current.connectors.any { it.credentialId == expected.credentialId && it.sameAuthorization(expected) })
            val updated = current.connectors.map {
                if (it.id == expected.id) it.copy(authRevision = UUID.randomUUID().toString(), documentGrants = it.documentGrants?.let { emptyList() }) else it
            }
            val retired = current.retired + expected.credentialId
            persist(Payload(updated, retired))
            cancelRetiredCalls(retired)
            updated
        }
    }

    internal suspend fun isCurrent(expected: ConnectorConfig): Boolean = withContext(Dispatchers.IO) {
        resultOf { lock.withLock { containsAuthorization(expected) } }
            .onError { _, _ -> Logger.w(TAG, "无法核对当前连接器授权") }.getOrNull() == true
    }

    // 入队与撤回串行，网络响应在锁外等待。
    internal suspend fun updateDocumentGrants(
        expected: ConnectorConfig,
        change: (List<ConnectorDocumentGrant>) -> List<ConnectorDocumentGrant>,
    ): List<ConnectorConfig> = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = read()
            val config = current.connectors.first { it.id == expected.id }
            check(config.matchesCallAuthorization(expected))
            check(isFeishuDocumentOrigin(connectorApiOrigin(config.apiOrigin, config.tokenUrl)))
            val grants = change(config.documentGrants.orEmpty())
            require(grants.size <= 100)
            if (grants == config.documentGrants) return@withLock current.connectors
            val updated = current.connectors.map {
                if (it.id == config.id) it.copy(documentGrants = grants, accessRevision = UUID.randomUUID().toString()) else it
            }
            persist(current.copy(connectors = updated))
            cancelRetiredCalls(setOf(config.credentialId))
            updated
        }
    }

    internal suspend fun isCallCurrent(expected: ConnectorConfig): Boolean = withContext(Dispatchers.IO) {
        resultOf { lock.withLock { read().connectors.any { it.matchesCallAuthorization(expected) } } }
            .onError { _, _ -> Logger.w(TAG, "无法核对连接器调用权限") }.getOrNull() == true
    }

    internal suspend fun startCallIfCurrent(
        expected: ConnectorConfig,
        call: Call,
        callback: Callback,
        checkOwner: suspend () -> Boolean = { true },
    ): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            if (read().connectors.none { it.matchesCallAuthorization(expected) } || !checkOwner()) return@withLock false
            val key = CallKey(file.absoluteFile, expected.credentialId)
            synchronized(activeCalls) { activeCalls.getOrPut(key) { mutableSetOf() }.add(call) }
            call.enqueue(callback)
            true
        }
    }

    internal fun releaseCall(expected: ConnectorConfig, call: Call) {
        val key = CallKey(file.absoluteFile, expected.credentialId)
        synchronized(activeCalls) {
            activeCalls[key]?.let { calls ->
                calls.remove(call)
                if (calls.isEmpty()) activeCalls.remove(key)
            }
        }
    }

    private fun cancelRetiredCalls(retired: Set<String>) {
        val calls = synchronized(activeCalls) {
            retired.flatMap { activeCalls.remove(CallKey(file.absoluteFile, it)).orEmpty() }
        }
        calls.forEach(Call::cancel)
    }

    // 清理可能等待旧刷新结束。配置锁仅在读取和更新退休清单时持有。
    internal suspend fun cleanupRetired() = withContext(Dispatchers.IO) {
        cleanupLock.withLock {
            resultOf {
                val current = lock.withLock { read() }
                for (key in current.retired) {
                    check(key.startsWith("connector_") && current.connectors.none { it.credentialId == key })
                    revoke(key)
                }
                if (current.retired.isNotEmpty()) {
                    lock.withLock {
                        val latest = read()
                        persist(latest.copy(retired = latest.retired - current.retired))
                    }
                }
            }.onError { _, _ -> Logger.w(TAG, "旧授权已隔离，下次读取时重试清理") }
            Unit
        }
    }

    private suspend fun persist(payload: Payload) {
        val encrypted = payload.copy(
            connectors = payload.connectors.map { config ->
                if (config.clientSecret.isEmpty()) config else config.copy(clientSecret = cipher.encrypt(config.clientSecret))
            },
        )
        write(file, AppJson.encodeToString(Payload.serializer(), encrypted))
    }

    companion object {
        private const val TAG = "ConnectorStore"
        private val lock = Mutex()
        private val cleanupLock = Mutex()
        private val activeCalls = mutableMapOf<CallKey, MutableSet<Call>>()
    }

    private fun ConnectorConfig.matchesCallAuthorization(expected: ConnectorConfig): Boolean =
        credentialId == expected.credentialId && accessRevision == expected.accessRevision && sameAuthorization(expected)

    private data class CallKey(val file: File, val credentialId: String)
}
