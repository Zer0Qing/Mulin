package io.zer0.muse.data.plugin

internal object ToolPkgMemoryPolicy {
    const val READ = "toolpkg.memory.read"
    const val WRITE = "toolpkg.memory.write"
    const val ACTION = "toolpkg_memory"
    const val WRITE_ACTION = "toolpkg_memory_write"
    const val APPROVAL = "toolpkg_memory_change"

    val capabilities = setOf(READ, WRITE)
    val nativeTools = setOf(
        "search_memory", "save_memory", "delete_memory", "pin_memory", "unpin_memory",
        "remember_preference", "recall_experience", "record_experience", "memory_config_get", "memory_config_set", "note_thought",
        "search_conversation",
        "query_memory", "get_memory_by_title", "create_memory", "update_memory", "move_memories",
        "link_memories", "query_memory_links", "update_memory_link", "delete_memory_link",
    )

    fun isExplicit(grant: PluginCapabilityGrant?, packageIdentity: String?): Boolean = packageIdentity != null && grant?.allowed == true &&
        grant.decidedBy == PluginCapabilityGrant.DECIDED_BY_USER && grant.packageIdentity == packageIdentity

    fun permitsCaller(requested: String?, assistantId: String): Boolean = requested.isNullOrEmpty() || requested == assistantId

    fun capabilitiesIn(program: String): Set<String> = buildSet {
        val members = Regex("""\bMemory\s*(?:\.\s*(\w+)|\[\s*['"](\w+)['"]\s*])""").findAll(program)
            .map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toSet()
        val methods = ToolPkgMemoryMethod.entries.filter { it.wireName in members }
        if (methods.any { !it.writes }) add(READ)
        if (methods.any { it.writes }) add(WRITE)
        if (methods.isEmpty() && Regex("""\bMemory\b""").containsMatchIn(program)) addAll(capabilities)
        if (Regex("""\b(?:query_memory|query_memory_links)\b""").containsMatchIn(program)) add(READ)
        if (Regex("""\blink_memories\b""").containsMatchIn(program)) add(WRITE)
    }
}
