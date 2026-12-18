package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.muse.tools.script.ToolDeclaration
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonArray

internal object OperitToolPackage {
    @Serializable
    private data class Manifest(
        @SerialName("toolpkg_id") val id: String,
        @SerialName("schema_version") val schemaVersion: Int = 1,
        @SerialName("display_name") val name: JsonElement? = null,
        val version: String = "1.0.0",
        val description: JsonElement? = null,
        val main: String? = null,
        val author: JsonElement? = null,
        @SerialName("enabled_by_default") val enabledByDefault: Boolean = true,
        val requires: List<ToolPkgDependency> = emptyList(),
        val resources: List<JsonObject> = emptyList(),
        @SerialName("wasm_modules") val wasm: List<JsonObject> = emptyList(),
        @SerialName("workflow_templates") val workflows: List<JsonObject> = emptyList(),
        @SerialName("workspace_templates") val workspaces: List<JsonObject> = emptyList(),
        val subpackages: List<Subpackage> = emptyList(),
    )

    @Serializable
    private data class Subpackage(
        val id: String,
        val entry: String,
        @SerialName("enabled_by_default") val enabledByDefault: Boolean = false,
        @SerialName("display_name") val displayName: JsonElement? = null,
        val description: JsonElement? = null,
    )

    @Serializable
    private data class Metadata(val tools: List<Tool>, val env: List<JsonObject> = emptyList())

    @Serializable
    private data class Tool(val name: String, val description: JsonElement? = null, val parameters: List<Parameter> = emptyList())

    @Serializable
    private data class Parameter(
        val name: String,
        val type: String = "string",
        val description: JsonElement? = null,
        val required: Boolean? = null,
        val default: JsonElement? = null,
    )

    private val toolName = Regex("[a-zA-Z_][a-zA-Z0-9_-]{0,63}")
    private val metadata = Regex("""/\*\s*METADATA\s*([\s\S]*?)\*/""")
    private val parameterTypes = setOf("string", "number", "integer", "boolean", "array", "object")
    private val manifestMetadata = setOf(
        "toolpkg_id", "schema_version", "api_version", "display_name", "version", "description",
        "main", "subpackages", "author", "enabled_by_default", "logo", "requires", "resources",
        "wasm_modules", "workflow_templates", "workspace_templates",
    )
    private val subpackageMetadata = setOf("id", "entry", "enabled_by_default", "display_name", "description")
    private val scriptMetadata =
        setOf("name", "display_name", "description", "enabledByDefault", "enabled_by_default", "tools", "env", "category", "version", "author")
    private val toolMetadata = setOf("name", "description", "parameters", "advice")
    private val parameterMetadata = setOf("name", "description", "type", "required", "default", "enum")
    private val sensitiveName = Regex("(?i)key|token|secret|pass(word)?|credential|cookie|auth")
    private val dependencyPattern = Regex("""\brequire\s*\(\s*["']([^"']+)["']\s*\)""")

    private val hostCode: String by lazy {
        listOf(
            "environment", "binary", "workflow", "bluetooth", "modules", "terminal",
            "platform", "http", "wasm", "webview", "ui", "registration", "ui-node", "android-data", "native",
        ).joinToString("\n") { name ->
            requireNotNull(OperitToolPackage::class.java.getResourceAsStream("/io/zer0/muse/toolpkg/$name.js")) {
                "Missing ToolPkg runtime: $name"
            }.bufferedReader().use { it.readText().replace("\r\n", "\n") }
        }
    }

    fun convert(
        manifest: JsonObject,
        files: Map<String, String>,
        archiveBytes: Map<String, ByteArray> = emptyMap(),
        binary: ToolPkgBinaryArchive? = null,
        archiveSha256: String? = null,
    ): PluginPackageLoader.LoadedPluginPackage {
        val declaredApi = manifest["api_version"]
        val apiVersion = when {
            declaredApi == null || declaredApi == JsonNull -> null
            declaredApi is JsonPrimitive && declaredApi.isString -> declaredApi.content
            else -> throw ToolPkgApiCompatibility.invalidVersion(declaredApi.toString())
        }
        val compatibility = ToolPkgApiCompatibility.requireStandaloneDeclaration(apiVersion)
        val version = compatibility.normalizedVersion
        val typed = binary != null || version != ToolPkgApiCompatibility.LEGACY_API_VERSION
        ensureSupportedFields(manifest, manifestMetadata)
        val source = AppJson.decodeFromJsonElement(Manifest.serializer(), manifest)
        require(ToolPkgBundle.idPattern.matches(source.id)) { "ToolPkg 的包 ID 无效" }
        require(source.schemaVersion == 1) { "当前仅支持 ToolPkg 格式 1" }
        require(source.subpackages.size <= 32 && source.subpackages.distinctBy { it.id.lowercase() }.size == source.subpackages.size)
        val archive = ToolPkgArchive(files, archiveBytes, binary)
        val main = source.main?.trim()?.takeIf(String::isNotEmpty)
        if (main == null && source.subpackages.isEmpty()) {
            throw ToolPkgImportException(
                ToolPkgImportException.Problem.MAIN_ENTRY_UNAVAILABLE,
                "",
                "ToolPkg 缺少宿主入口或子包声明",
            )
        }
        val assetPaths = (source.resources + source.wasm).mapNotNull { it.string("path")?.trim()?.trimEnd('/') }
        val modules = archive.modules(assetPaths).toMutableMap()
        val standaloneExports = if (main != null) {
            val script = modules[main] ?: throw ToolPkgImportException(
                ToolPkgImportException.Problem.MAIN_ENTRY_UNAVAILABLE, "", "ToolPkg 缺少宿主入口",
            )
            if (Regex("""\bregisterToolPkg\b""").containsMatchIn(script)) {
                emptyList()
            } else {
                if (source.wasm.isEmpty()) {
                    throw ToolPkgImportException(
                        ToolPkgImportException.Problem.EXPORT_DECLARATION_UNAVAILABLE,
                        "",
                        "ToolPkg 缺少注册入口",
                    )
                }
                val exported = Regex("""__export\(\w+,\s*\{([^{}]*)\}\s*\)""").find(script)?.groupValues?.get(1).orEmpty()
                val names = Regex("""\b(\w+)\s*:\s*\(\)\s*=>\s*\w+""").findAll(exported).map { it.groupValues[1] } +
                    Regex("""\bexports\.(\w+)\s*=""").findAll(script).map { it.groupValues[1] }
                names.filter { toolName.matches(it) && !it.startsWith("_") }.distinct().toList()
                    .also {
                        if (it.size !in 1..64) {
                            throw ToolPkgImportException(
                                ToolPkgImportException.Problem.EXPORT_DECLARATION_UNAVAILABLE,
                                "",
                                "ToolPkg 导出声明无效",
                            )
                        }
                    }
            }
        } else {
            emptyList()
        }
        val blockedJarModules = modules.filterValues { jarLoader.containsMatchIn(it) }.keys
        val canStoreJars = binary != null && source.resources.any { it.string("path")?.endsWith(".jar", true) == true }
        val environment = linkedMapOf<String, ConfigItem>()
        val tools = mutableListOf<ToolDeclaration>()
        val subpackages = mutableListOf<ToolPkgSubpackage>()
        val invocations = buildJsonArray {
            source.subpackages.forEachIndexed { index, subpackage ->
                val packages = requireNotNull(manifest["subpackages"] as? JsonArray)
                ensureSupportedFields(packages[index].jsonObject, subpackageMetadata)
                require(ToolPkgBundle.idPattern.matches(subpackage.id))
                val script = modules[subpackage.entry] ?: throw ToolPkgImportException(
                    ToolPkgImportException.Problem.SUBPACKAGE_ENTRY_UNAVAILABLE,
                    (index + 1).toString(),
                    "ToolPkg 子包入口无效",
                )
                val header = metadata.find(script) ?: error("子包缺少工具声明：${subpackage.id}")
                val implementation = script.removeRange(header.range)
                modules[subpackage.entry] = implementation
                val fields = ToolPkgDocument.parse(header.groupValues[1])
                ensureSupportedFields(fields, scriptMetadata)
                val metadata = AppJson.decodeFromJsonElement(Metadata.serializer(), fields)
                val requiredEnv = OperitToolPackage.environment(metadata.env, environment)
                require(metadata.tools.size in 1..64) { "ToolPkg subpackage has no tools or too many tools" }
                require(metadata.tools.distinctBy { it.name }.size == metadata.tools.size) { "Duplicate subpackage tool" }
                val bindings = mutableListOf<ToolPkgSubpackageTool>()
                metadata.tools.forEachIndexed { toolIndex, tool ->
                    val declaration = requireNotNull(fields["tools"] as? JsonArray)[toolIndex].jsonObject
                    ensureSupportedFields(declaration, toolMetadata)
                    (declaration["parameters"] as? JsonArray)?.forEach { ensureSupportedFields(it.jsonObject, parameterMetadata) }
                    val function = "toolpkg_call_${tools.size}"
                    val toolSpec = OperitToolPackage.declaration(tool, function, typed)
                    val alias = if (tools.any { it.name == tool.name }) {
                        "${subpackage.id.replace('.', '_')}_${tool.name}"
                    } else {
                        tool.name
                    }
                    val shortened = if (alias.length <= 29) alias else alias.take(20) + "_" + io.zer0.common.Hashing.sha256Hex(alias).take(8)
                    val localName = if (tools.none { it.name == shortened }) {
                        shortened
                    } else {
                        alias.take(20) + "_" + io.zer0.common.Hashing.sha256Hex("${subpackage.id}:${tool.name}").take(8)
                    }
                    tools += toolSpec.copy(name = localName)
                    bindings += ToolPkgSubpackageTool(tool.name, localName, function)
                    add(
                        buildJsonObject {
                            put("owner", subpackage.id)
                            put("entry", subpackage.entry)
                            put("name", tool.name)
                            put("alias", localName)
                            put("parameters", toolArguments(tool))
                            put("env", JsonArray(requiredEnv.map(::JsonPrimitive)))
                            if (canStoreJars && subpackage.entry in blockedJarModules) put("unavailable", "Java.loadJar")
                        },
                    )
                }
                subpackages += ToolPkgSubpackage(
                    subpackage.id, subpackage.enabledByDefault, subpackage.displayName, subpackage.description, bindings,
                )
            }
        }
        require(tools.distinctBy { it.name }.size == tools.size && tools.size <= 128) { "ToolPkg 包内工具名重复或超限" }
        val scripts = modules.filterKeys { !it.endsWith(".json", true) }
        val native = ToolPkgNativeSource(source.id, subpackages, main != null)
        val featureSources = ArrayList<String>(scripts.size)
        for ((name, code) in scripts) {
            featureSources += native.check(name, code)
            if ((!canStoreJars && name in blockedJarModules) ||
                Regex("""\bJava\s*\.\s*(?:loadDex|android\.content\.Context|getCurrentActivity|java\.lang\.(?:Runtime|ProcessBuilder|ClassLoader)|java\.lang\.reflect)\b""").containsMatchIn(code)
            ) {
                ToolPkgFeatures.unsupported("unavailable platform class ($name)")
            }
            if (Regex("""\bTools\s*\.\s*call\s*\(""").containsMatchIn(code)) error("未识别的宿主 API: Tools.call")
            for (dependency in dependencyPattern.findAll(code)) {
                val path = dependency.groupValues[1]
                if (!path.startsWith("./") && !path.startsWith("../") && ToolPkgSource.isCode(code, dependency.range.first)) {
                    ToolPkgFeatures.unsupported("require($path)")
                }
            }
        }
        val features = ToolPkgFeatures(featureSources, version, main != null)
        val descriptor = ToolPkgBundle(
            packageId = source.id,
            api = version,
            main = main,
            modules = modules.keys.toList(),
            resources = archive.assets(source.resources, false),
            wasm = archive.assets(source.wasm, true),
            workflows = source.workflows,
            workspaces = source.workspaces,
            dependencies = source.requires,
            features = features.names.toList() + if (canStoreJars && blockedJarModules.isNotEmpty()) listOf("UnavailableJavaLoadJar") else emptyList(),
            archiveSha256 = archiveSha256,
            subpackages = subpackages,
        )
        if (descriptor.workflows.isNotEmpty() || descriptor.workspaces.isNotEmpty()) {
            features.capabilities += listOf("resource.read", "resource.write")
        }
        archive.attach(descriptor)
        val spec = buildJsonObject {
            put("id", descriptor.packageId)
            put("version", version)
            put("main", main?.let(::JsonPrimitive) ?: JsonNull)
            put("tools", invocations)
            put("exports", JsonArray(standaloneExports.map(::JsonPrimitive)))
            put(
                "templates",
                JsonArray(
                    (descriptor.workflows + descriptor.workspaces).map { item ->
                        buildJsonObject {
                            put("key", item.string("resource_key"))
                            put("id", item.string("id"))
                            put("title", toolPkgText(item["display_name"] ?: item["name"]).ifBlank { item.string("id").orEmpty() })
                        }
                    },
                ),
            )
            put("typed", typed)
            put("resources", JsonArray(descriptor.resources.map { JsonPrimitive(it.key) }))
            put(
                "wasm",
                buildJsonObject {
                    descriptor.wasm.forEach { item ->
                        put(
                            item.key.lowercase(),
                            buildJsonObject {
                                if (item.source == null) put("bytes", archive.extras.getValue(item.part))
                                put("exports", JsonArray(item.exports.map(::JsonPrimitive)))
                            },
                        )
                    }
                },
            )
        }
        val code = assemble(spec, modules, tools)
        require(code.toByteArray(Charsets.UTF_8).size <= PluginPackageLoader.MAX_ENTRY_SIZE) {
            "ToolPkg 转换后的 JS 入口超过大小限制"
        }
        return PluginPackageLoader.LoadedPluginPackage(
            manifest = PluginManifest(
                id = ToolPkgBundle.pluginId(source.id),
                name = toolPkgText(source.name).ifBlank { source.id },
                version = source.version,
                author = toolPkgText(source.author),
                description = toolPkgText(source.description),
                runtime = PluginFunctionInvoker.RUNTIME_NODE,
                enabled = source.enabledByDefault,
                hooks = features.hooks.toList(),
                activationEvents = features.events.toList(),
                capabilities = features.capabilities.sorted(),
                contributes = environment.takeIf { it.isNotEmpty() }?.let { PluginContributes(configuration = it.values.toList()) },
                tools = tools,
            ),
            entryCode = code,
            extraFiles = archive.extras,
            toolPkgApi = compatibility,
            format = PluginPackageFormat.OPERIT_TOOLPKG,
        )
    }

    private fun environment(entries: List<JsonObject>, config: MutableMap<String, ConfigItem>): List<String> {
        return entries.mapNotNull { item ->
            val key = requireNotNull(item.string("name")).trim()
            require(Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}").matches(key))
            val secret = sensitiveName.containsMatchIn(key) || item["secret"] == JsonPrimitive(true)
            val definition = ConfigItem(
                key = key,
                description = toolPkgText(item["description"]),
                defaultVal = (item["default"] ?: item["defaultValue"])?.takeUnless { secret },
                secret = secret,
            )
            val previous = config.putIfAbsent(key, definition)
            require(previous == null || previous == definition) { "Conflicting environment entry: $key" }
            require(config.size <= 128)
            key.takeIf { item["required"] == JsonPrimitive(true) }
        }
    }

    private fun assemble(spec: JsonObject, modules: Map<String, String>, tools: List<ToolDeclaration>): String = buildString {
        appendLine("const toolpkg_runtime = (() => {")
        appendLine("'use strict';")
        appendLine("const spec = JSON.parse(${JsonPrimitive(spec.toString())});")
        appendLine("const factories = Object.create(null);")
        appendLine(ToolPkgStandaloneRuntime.arguments)
        appendLine(hostCode)
        for ((name, content) in modules) {
            append("factories[").append(JsonPrimitive(name)).appendLine("] = function(module, exports, require, __filename, __dirname) {")
            if (name.endsWith(".json", true)) {
                appendLine("module.exports = JSON.parse(${JsonPrimitive(content)});")
            } else {
                appendLine(content.removePrefix("\uFEFF"))
            }
            appendLine("};")
        }
        appendLine("return {invoke, dispatch};")
        appendLine("})();")
        tools.forEachIndexed { index, tool ->
            appendLine("function ${tool.functionName}(args) { return toolpkg_runtime.invoke($index, args); }")
        }
        appendLine("function toolpkg_host(args) { return toolpkg_runtime.dispatch(args); }")
        appendLine("function onToolCallBefore(event) { return toolpkg_host({op:'intercept',event}); }")
        appendLine("function onActivate(event) { return toolpkg_host({op:'event',event}); }")
        appendLine("function onSystemPrompt(event) { return toolpkg_host({op:'system',event}); }")
        appendLine("function onPromptFinalize(event) { return toolpkg_host({op:'prompt',event}); }")
    }

    private fun ensureSupportedFields(fields: JsonObject, supported: Set<String>) {
        for (name in fields.keys) if (name !in supported) ToolPkgFeatures.unsupported(name)
    }

    private fun toolArguments(tool: Tool): JsonArray = JsonArray(
        tool.parameters.map { parameter ->
            buildJsonObject {
                put("name", parameter.name)
                put("type", parameter.type.lowercase())
                put("required", parameter.required ?: true)
            }
        },
    )

    private fun declaration(tool: Tool, functionName: String, standalone: Boolean): ToolDeclaration {
        require(toolName.matches(tool.name)) { "无效的工具名称：${tool.name}" }
        require(tool.parameters.map { it.name }.toSet().size == tool.parameters.size) { "工具参数名重复：${tool.name}" }
        val required = JsonArray(tool.parameters.filter { it.required ?: standalone }.map { JsonPrimitive(it.name) })
        val properties = buildJsonObject {
            for (parameter in tool.parameters) {
                val type = if (standalone) parameter.type.lowercase() else parameter.type
                require(parameter.name.isNotBlank() && type in parameterTypes) {
                    "工具参数格式不支持：${tool.name}/${parameter.name}"
                }
                put(
                    parameter.name,
                    buildJsonObject {
                        put("type", type)
                        put("description", toolPkgText(parameter.description))
                        parameter.default?.let { put("default", it) }
                    },
                )
            }
        }
        val schema = buildJsonObject {
            put("type", "object")
            put("properties", properties)
            put("required", required)
        }
        return ToolDeclaration(tool.name, toolPkgText(tool.description), schema.toString(), required.toString(), functionName)
    }

    private val jarLoader = Regex("""\bJava\s*\.\s*loadJar\b""")
}
