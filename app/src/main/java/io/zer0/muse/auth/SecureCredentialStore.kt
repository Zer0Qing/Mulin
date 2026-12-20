package io.zer0.muse.auth

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * P2-11: 安全凭证存储,基于 Android Keystore + 普通 SharedPreferences(加密后落盘)。
 *
 * 与普通 API Key(存在 SettingsRepository.providers Flow 中)物理隔离,
 * OAuth access_token / refresh_token 存此处,降低泄露风险。
 *
 * 实现:项目无 androidx.security:security-crypto 依赖,采用 Keystore 直接加密 + 普通 SP 兜底,
 *      与既有 [io.zer0.muse.data.SecureKeyStore] 风格保持一致。
 *
 * 加密:AES-256-GCM,密钥由 Android Keystore 管理(不可导出,卸载即销毁)
 * 存储:`"enc_v2:" + Base64(iv + ciphertext + authTag)` 写入 SharedPreferences
 *
 * 安全保证:
 *  - 不在日志中输出 token 明文或上游异常消息
 *  - 加密失败不静默回退明文(写入被放弃,调用方读取时返回 null,用户需重新登录)
 *  - 解密失败返回 null(用户需重新登录),不抛异常以避免崩溃
 */
class SecureCredentialStore(private val context: Context) {

    private val masterKeyAlias: String = "muse_oauth_master_key"

    /** 加密 SP 实例(独立于其他模块的 SP,实现物理隔离)。 */
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun validId(id: String) = id.isNotBlank() && id != KEY_INDEX && ',' !in id && id == id.trim()

    /** Fail before opening an authorization page when the platform cannot hold the result. */
    internal suspend fun canStore(id: String): Boolean = withContext(Dispatchers.IO) {
        if (!validId(id)) return@withContext false
        try {
            val probe = "check"
            decrypt(encrypt(probe, id), id) == probe
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "OAuth storage unavailable")
            false
        }
    }

    suspend fun storeOAuthToken(providerId: String, bundle: TokenBundle): Boolean {
        if (!validId(providerId) || bundle.accessToken.isBlank()) return false
        return withContext(Dispatchers.IO) {
            try {
                synchronized(prefs) {
                    var previous = prefs.getString(providerId, null)
                    // Secure any historical plaintext before attempting to replace it with a different authorization.
                    if (previous != null && previous.trimStart().startsWith("{")) {
                        if (readLocked(providerId, previous) == null) return@synchronized false
                        previous = prefs.getString(providerId, null)
                    }
                    if (previous != null && !previous.startsWith(PREFIX) && !previous.startsWith(LEGACY_PREFIX)) {
                        return@synchronized false
                    }
                    install(providerId, AppJson.encodeToString(TokenBundle.serializer(), bundle), bundle, previous)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "OAuth write or readback failed")
                false
            }
        }
    }

    private fun parse(json: String): TokenBundle? =
        AppJson.decodeFromString(TokenBundle.serializer(), json).takeIf { it.accessToken.isNotBlank() }

    private fun readBound(providerId: String, stored: String): TokenBundle? =
        decrypt(stored, providerId)?.let(::parse)

    /** The caller holds the preferences lock. Verify the candidate before touching either the value or its index. */
    private fun install(providerId: String, json: String, bundle: TokenBundle, previous: String?): Boolean {
        val candidate = encrypt(json, providerId)
        if (readBound(providerId, candidate) != bundle) return false
        val index = prefs.getString(KEY_INDEX, null)
        val ids = readIndex().toSet() + providerId
        if (prefs.getString(providerId, null) != previous) return false
        return confirmOAuthWrite(
            expected = bundle,
            commit = {
                prefs.edit().putString(providerId, candidate).putString(KEY_INDEX, ids.joinToString(",")).commit()
            },
            reopen = {
                val store = SecureCredentialStore(context)
                val stored = store.prefs.getString(providerId, null)
                if (stored == candidate && providerId in store.readIndex()) store.readBound(providerId, candidate) else null
            },
            rollback = {
                val observed = prefs.getString(providerId, null)
                when {
                    observed == previous && prefs.getString(KEY_INDEX, null) == index -> true
                    observed != candidate -> false
                    previous != null && previous.trimStart().startsWith("{") -> {
                        // Never copy plaintext back. This candidate is a verified encryption of that same legacy record.
                        prefs.edit().putString(providerId, candidate).putString(KEY_INDEX, index).commit()
                    }
                    else -> prefs.edit().putString(providerId, previous).putString(KEY_INDEX, index).commit() &&
                        prefs.getString(providerId, null) == previous && prefs.getString(KEY_INDEX, null) == index
                }
            },
        )
    }

    private fun readLocked(providerId: String, stored: String): TokenBundle? {
        if (stored.startsWith(PREFIX)) return readBound(providerId, stored)
        val json = when {
            stored.startsWith(LEGACY_PREFIX) -> {
                val legacy = decrypt(stored, null) ?: return null
                // 329 treats an unknown envelope as plaintext and seals it in one v1 layer.
                // Read that layer only if the inner v2 authenticates for this exact provider and revision.
                if (legacy.startsWith(PREFIX)) return readBound(providerId, legacy)
                legacy
            }
            stored.trimStart().startsWith("{") -> stored
            else -> return null
        }
        val bundle = parse(json) ?: return null
        return bundle.takeIf { install(providerId, json, it, stored) }
    }

    suspend fun getOAuthToken(providerId: String): TokenBundle? {
        if (!validId(providerId)) return null
        return withContext(Dispatchers.IO) {
            try {
                synchronized(prefs) {
                    val stored = prefs.getString(providerId, null) ?: return@synchronized null
                    readLocked(providerId, stored)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "OAuth read or migration failed")
                null
            }
        }
    }

    /** 删除 OAuth token。 */
    suspend fun deleteOAuthToken(providerId: String) {
        if (!validId(providerId)) return
        withContext(Dispatchers.IO) {
            synchronized(prefs) {
                val ids = readIndex().toSet() - providerId
                check(prefs.edit().remove(providerId).putString(KEY_INDEX, ids.joinToString(",")).commit())
                check(!prefs.contains(providerId) && providerId !in readIndex())
            }
            Logger.i(TAG, "OAuth token 已删除")
        }
    }

    /** 列出所有已存储 OAuth 的 providerId。 */
    suspend fun listProviderIds(): List<String> = withContext(Dispatchers.IO) {
        readIndex()
    }

    // ── 内部工具(Keystore 加解密 + SP 索引维护) ─────────────────────────

    /** 获取或创建 AES-256 密钥(由 Android Keystore 托管)。 */
    private fun getOrCreateKey(): SecretKey = synchronized(lock) {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(masterKeyAlias, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        )
        val spec = KeyGenParameterSpec.Builder(
            masterKeyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        generator.generateKey()
    }

    /** 加密明文,返回 `"enc_v2:" + Base64(iv + ciphertext + authTag)`。 */
    private fun encrypt(plain: String, providerId: String): String {
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv // GCM 自动生成 12B IV
        // The credential ID includes the connector authorization revision.
        cipher.updateAAD(providerId.toByteArray(Charsets.UTF_8))
        val cipherBytes = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.encodeToString(iv + cipherBytes, Base64.NO_WRAP)
    }

    /** 解密。legacy 明文由读取方先迁移；此函数不把明文当作凭证返回。 */
    private fun decrypt(stored: String, providerId: String?): String? {
        val prefix = if (providerId == null) LEGACY_PREFIX else PREFIX
        if (!stored.startsWith(prefix)) return null
        return runCatching {
            val encoded = stored.removePrefix(prefix)
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= IV_LENGTH) return null
            val iv = combined.copyOfRange(0, IV_LENGTH)
            val cipherBytes = combined.copyOfRange(IV_LENGTH, combined.size)
            val key = getOrCreateKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            if (providerId != null) cipher.updateAAD(providerId.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        }.onFailure {
            Logger.w(TAG, "OAuth decryption failed")
        }.getOrNull()
    }

    /** providerId 索引(避免遍历所有 SP key 来判断哪些是 OAuth token)。 */
    private fun readIndex(): List<String> {
        val raw = prefs.getString(KEY_INDEX, "") ?: ""
        return raw.split(',').map { it.trim() }.filter { it.isNotBlank() }
    }

    companion object {
        private const val TAG = "SecureCredentialStore"
        private const val PREFS_NAME = "muse_oauth_store"
        private const val KEY_INDEX = "__provider_ids__"
        private const val LEGACY_PREFIX = "enc_v1:"
        private const val PREFIX = "enc_v2:"
        private const val IV_LENGTH = 12 // GCM 推荐 12 字节 IV
        private const val GCM_TAG_LENGTH_BITS = 128
        private val lock = Any()
    }
}

/**
 * OAuth token bundle(标准 OAuth 2.0 token response 投影)。
 *
 * 由 [SecureCredentialStore] 加密存储, [OAuthManager] 在登录成功后写入、
 * 在 [OAuthManager.refreshTokenIfNeeded] 中读取并更新。
 *
 * @param accessToken 访问令牌(Bearer)
 * @param refreshToken 刷新令牌(部分供应商不返回,可空)
 * @param expiresAt 过期时间(epoch millis,0 表示不过期/未知)
 * @param scope 实际授权范围(可能与请求的不同)
 */
@Serializable
data class TokenBundle(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAt: Long = 0, // epoch millis
    val scope: String = "",
    /** v2.x（Codex）: OpenID Connect id_token（内含 chatgpt_account_id claim，请求头需要）。 */
    val idToken: String? = null,
)
