package io.zer0.ai.core

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.Locale

private const val TOOL_PKG_PROVIDER_PREFIX = "toolpkg-provider-"

@Serializable
data class ToolPkgProviderReference(
    val packageId: String,
    val publisherFingerprint: String,
    val registrationId: String,
    val endpoint: String,
    val consentId: String,
    val shareTools: Boolean = false,
) {
    fun matches(id: String): Boolean = id == routeId(packageId, publisherFingerprint, registrationId)

    companion object {
        fun routeId(packageId: String, publisherFingerprint: String, registrationId: String): String {
            val identity = listOf(packageId, publisherFingerprint, registrationId.lowercase(Locale.ROOT))
                .joinToString("") { "${it.length}:$it" }
            val digest = MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
            return TOOL_PKG_PROVIDER_PREFIX + digest.joinToString("") { "%02x".format(it) }
        }
    }
}

fun String.isToolPkgProviderId(): Boolean = startsWith(TOOL_PKG_PROVIDER_PREFIX)

val ProviderConfig.isToolPkgProvider: Boolean get() = toolPkg != null || id.isToolPkgProviderId()
