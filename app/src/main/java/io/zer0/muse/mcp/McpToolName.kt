package io.zer0.muse.mcp

import java.security.MessageDigest

internal object McpToolName {
    private const val PREFIX = "mcp_"
    private const val DIGEST_PREFIX = "mcp___"
    private val legacyCharacters = Regex("[A-Za-z0-9_-]+")

    fun legacyName(serverId: String, toolName: String) = "$PREFIX${serverId}__${toolName}"

    fun registeredName(serverId: String, toolName: String): String {
        val legacy = legacyName(serverId, toolName)
        if (legacy.length <= 64 &&
            legacyCharacters.matches(serverId) && legacyCharacters.matches(toolName) &&
            "__" !in serverId && "__" !in toolName && !serverId.endsWith('_') &&
            !serverId.startsWith("mgmt_") && !toolName.startsWith('_')
        ) return legacy

        return "${serverPrefix(serverId)}${digest(toolName, 18)}"
    }

    fun belongsTo(name: String, serverId: String): Boolean = when {
        name.startsWith(DIGEST_PREFIX) -> name.startsWith(serverPrefix(serverId))
        name.startsWith(PREFIX) && "__" in name -> name.removePrefix(PREFIX).substringBefore("__") == serverId
        else -> false
    }

    private fun serverPrefix(serverId: String): String = "$DIGEST_PREFIX${digest(serverId, 10)}__"

    private fun digest(value: String, bytes: Int): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .take(bytes)
        .joinToString("") { "%02x".format(it) }
}
