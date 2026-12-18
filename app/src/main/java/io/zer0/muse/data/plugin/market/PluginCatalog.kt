package io.zer0.muse.data.plugin.market

import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.PluginSecurityGate
import kotlinx.serialization.Serializable
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** A signed, immutable catalog entry; it describes a package but never grants runtime access. */
@Serializable
data class PluginCatalogEntry(
    // 解码时补齐缺失字段；编码时保留原协议的字段顺序和显式默认值。
    val id: String = "",
    val version: String = "",
    val name: String = "",
    val description: String = "",
    val publisherId: String = "",
    val publisherKeyFingerprint: String = "",
    val artifactUrl: String = "",
    val artifactBytes: Long = 0L,
    val artifactSha256: String = "",
    val manifestSha256: String = "",
    val capabilities: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
)

/** 一条无法安装的目录项及面向用户的原因；有效条目不会出现在这里。 */
data class CatalogEntryIssue(
    val id: String,
    val version: String,
    val reason: String,
)

/** Catalog payload signed by an app-bundled catalog root, not by the user trust store. */
@Serializable
data class PluginCatalog(
    val catalogId: String,
    val schemaVersion: Int = 1,
    val sequence: Long,
    val generatedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val entries: List<PluginCatalogEntry> = emptyList(),
) {
    val installableEntries: List<PluginCatalogEntry>
        get() = entries.filter(PluginCatalogVerifier::entryValid).distinctBy(PluginCatalogEntry::id)

    /** 与 [installableEntries] 互补的隔离清单；单个坏项只影响自己，不拖垮整包。 */
    val entryIssues: List<CatalogEntryIssue>
        get() = entries.mapNotNull { entry ->
            PluginCatalogVerifier.entryIssue(entry)?.let { reason ->
                CatalogEntryIssue(id = entry.id, version = entry.version, reason = reason)
            }
        }
}

@Serializable
data class SignedPluginCatalog(
    val payload: PluginCatalog,
    val keyId: String,
    val signatureBase64: String,
)

data class CatalogVerification(
    val valid: Boolean,
    val reason: String? = null,
)

/**
 * Verifies catalog metadata before any artifact download. The trusted key map must be
 * bundled/configured by the app; it must never be populated from the catalog itself.
 */
object PluginCatalogVerifier {
    private const val MAX_CATALOG_BYTES = 512 * 1024
    private const val MAX_ARTIFACT_BYTES = 20L * 1024 * 1024
    private const val SIGNATURE_ALGORITHM = PluginSecurityGate.SIGNATURE_ALGORITHM
    private val ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")
    private val VERSION_REGEX = Regex("^\\d+\\.\\d+\\.\\d+(?:[-+][0-9A-Za-z.-]+)?$")
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    fun canonicalPayload(payload: PluginCatalog): ByteArray = AppJson.encodeToString(
        PluginCatalog.serializer(),
        payload,
    ).toByteArray(Charsets.UTF_8)

    fun verify(
        signed: SignedPluginCatalog,
        trustedKeys: Map<String, String>,
        nowEpochMs: Long,
        lastAcceptedSequence: Long? = null,
    ): CatalogVerification {
        val payloadBytes = canonicalPayload(signed.payload)
        if (payloadBytes.size > MAX_CATALOG_BYTES) return invalid("catalog too large")
        val keyEncoded = trustedKeys[signed.keyId] ?: return invalid("unknown catalog key")
        if (signed.payload.catalogId.isBlank() || signed.payload.schemaVersion != 1) {
            return invalid("unsupported catalog metadata")
        }
        if (signed.payload.expiresAtEpochMs <= nowEpochMs) return invalid("catalog expired")
        if (lastAcceptedSequence != null && signed.payload.sequence < lastAcceptedSequence) {
            return invalid("catalog sequence rollback")
        }
        val signature = runCatching {
            val key = parsePublicKey(keyEncoded)
            Signature.getInstance(SIGNATURE_ALGORITHM).apply {
                initVerify(key)
                update(payloadBytes)
            }.verify(Base64.getDecoder().decode(signed.signatureBase64))
        }.getOrElse { return invalid("catalog signature could not be verified") }
        return if (signature) CatalogVerification(valid = true) else invalid("catalog signature mismatch")
    }

    internal fun entryValid(entry: PluginCatalogEntry): Boolean = entryIssue(entry) == null

    /** 返回第一条阻止安装的原因；null 表示条目结构与安全字段完整。 */
    internal fun entryIssue(entry: PluginCatalogEntry): String? = when {
        !ID_REGEX.matches(entry.id) -> "插件 ID 不符合目录规则"
        !VERSION_REGEX.matches(entry.version) -> "版本号不符合目录规则"
        !PluginSecurityGate.isValidPublisherId(entry.publisherId) -> "发行者 ID 不符合目录规则"
        !SHA256_REGEX.matches(entry.publisherKeyFingerprint.lowercase()) -> "发行者指纹格式不正确"
        !entry.artifactUrl.startsWith("https://") -> "下载地址必须使用 https://"
        entry.artifactBytes !in 1..MAX_ARTIFACT_BYTES -> "插件包体积超出允许范围"
        !SHA256_REGEX.matches(entry.artifactSha256) -> "插件包摘要格式不正确"
        !SHA256_REGEX.matches(entry.manifestSha256) -> "清单摘要格式不正确"
        // v2.x（沙盒放开）：能力不再按固定名单限制，仅校验字符格式。
        !entry.capabilities.all { PluginSecurityGate.isValidCapabilityName(it) } -> "能力声明格式不正确"
        !entry.permissions.all { PluginSecurityGate.isValidCapabilityName(it) } -> "权限声明格式不正确"
        else -> null
    }

    private fun parsePublicKey(encoded: String): PublicKey {
        val bytes = Base64.getDecoder().decode(encoded)
        return KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
    }

    private fun invalid(reason: String) = CatalogVerification(valid = false, reason = reason)
}
