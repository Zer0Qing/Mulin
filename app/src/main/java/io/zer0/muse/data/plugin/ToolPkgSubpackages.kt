package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.muse.tools.script.ToolDeclaration
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
internal data class ToolPkgSubpackage(
    val id: String,
    @SerialName("enabled_by_default") val enabledByDefault: Boolean = false,
    @SerialName("display_name") val displayName: JsonElement? = null,
    val description: JsonElement? = null,
    val tools: List<ToolPkgSubpackageTool> = emptyList(),
)

@Serializable
internal data class ToolPkgSubpackageTool(val name: String, val alias: String, val function: String)

internal class ToolPkgSubpackages(val definitions: List<ToolPkgSubpackage>) {
    private val owners = definitions.flatMap { part -> part.tools.map { it.function to part } }.toMap()

    fun enabled(id: String, overrides: Map<String, Boolean>): Boolean =
        definitions.firstOrNull { it.id.equals(id, true) }?.let { overrides[it.id.lowercase()] ?: it.enabledByDefault } == true

    fun available(tools: List<ToolDeclaration>, overrides: Map<String, Boolean>): List<ToolDeclaration> =
        tools.filter { tool -> owners[tool.functionName]?.let { enabled(it.id, overrides) } != false }

    fun resolve(owner: String, name: String): ToolPkgSubpackageTool? {
        val tools = definitions.filter { it.id.equals(owner, true) }.flatMap { it.tools }
        return tools.singleOrNull { it.name == name } ?: tools.singleOrNull { it.alias == name }
    }

    companion object {
        private const val SPEC = "const spec = JSON.parse("
        private const val INVOKE = "  const decl = spec.tools[index];"
        private const val GUARD = "  await emit(\"toolpkg_subpackage\", {index});"
        private const val LOAD = "function load(key) {"
        private const val MODULE_GUARD =
            "  const child = spec.tools.findIndex(t => t.entry === key); if (child >= 0) request(\"toolpkg_subpackage\", {index:child});"

        fun from(bundle: ToolPkgBundle, code: String, tools: List<ToolDeclaration>): ToolPkgSubpackages {
            val parts = bundle.subpackages ?: legacy(code, tools)
            require(parts.size <= 32 && parts.distinctBy { it.id.lowercase() }.size == parts.size)
            val bindings = parts.flatMap { part ->
                require(ToolPkgBundle.idPattern.matches(part.id) && part.tools.isNotEmpty())
                require(part.tools.distinctBy { it.name }.size == part.tools.size)
                part.tools
            }
            require(bindings.map { it.function }.distinct().size == bindings.size)
            require(
                bindings.size == tools.size && tools.all { declared ->
                    bindings.any { it.alias == declared.name && it.function == declared.functionName }
                },
            ) { "Invalid ToolPkg tool ownership" }
            return ToolPkgSubpackages(parts)
        }

        private fun legacy(code: String, tools: List<ToolDeclaration>): List<ToolPkgSubpackage> {
            if (tools.isEmpty()) return emptyList()
            val line = requireNotNull(code.lineSequence().take(6).firstOrNull { it.startsWith(SPEC) })
            val raw = AppJson.parseToJsonElement(line.removePrefix(SPEC).removeSuffix(");")) as? JsonPrimitive
            val spec = AppJson.parseToJsonElement(requireNotNull(raw).content) as? JsonObject
            val invocations = requireNotNull(spec?.get("tools") as? JsonArray)
            require(invocations.size == tools.size)
            return invocations.mapIndexed { index, item ->
                val invocation = requireNotNull(item as? JsonObject)
                requireNotNull(invocation.string("owner")) to ToolPkgSubpackageTool(
                    name = requireNotNull(invocation.string("name")),
                    alias = requireNotNull(invocation.string("alias")),
                    function = tools[index].functionName,
                )
            }.groupBy({ it.first }, { it.second }).map { (id, bindings) ->
                ToolPkgSubpackage(id, enabledByDefault = true, tools = bindings)
            }
        }

        // Earlier signed entry points still need the live guard for calls made from inside their VM.
        fun guardedCode(verifiedCode: String): String = withGuard(withGuard(verifiedCode, INVOKE, GUARD), LOAD, MODULE_GUARD)

        private fun withGuard(code: String, anchor: String, guard: String): String {
            val start = code.indexOf(anchor)
            check(start >= 0) { "Unsupported ToolPkg invocation wrapper" }
            val end = start + anchor.length
            val newline = if (code.startsWith("\r\n", end)) "\r\n" else "\n"
            if (code.startsWith(newline + guard, end)) return code
            return code.substring(0, end) + newline + guard + code.substring(end)
        }
    }
}
