package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.util.SafePaths
import io.zer0.muse.util.readZipEntryWithLimit
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * B6-01: 外部插件包加载器。
 *
 * 支持 `.muse-plugin` / ZIP 插件包：
 * ```
 * plugin.muse-plugin (ZIP)
 * ├── manifest.json   (必需，PluginManifest)
 * ├── main.js         (kind=tool/provider 时必需，JS 入口)
 * └── assets/         (可选，插件资源)
 * ```
 *
 * Phase 4 追加 `kind == "ui-skin"` 的声明式皮肤包：
 * ```
 * skin.muse-plugin (ZIP)
 * ├── manifest.json   (必需，kind="ui-skin"，capabilities 必须含 ui.skin，tools 必须为空)
 * └── skin.json       (必需，BubbleSkin JSON；包内不得出现任何 .js)
 * ```
 * 皮肤包只分发 JSON，不携带也不执行 JS；解析出的 [LoadedPluginPackage.skin] 由宿主
 * 校验/渲染，校验失败时 BubbleSkinResolver 回退内置 default。
 *
 * 安全限制：ZIP 炸弹防护、路径遍历拦截、入口文件必须存在。
 */
/** 外部包格式；用于导入预览、兼容说明和投稿预检共用同一标签。 */
enum class PluginPackageFormat {
    MUSE_NATIVE,
    OPERIT_TOOLPKG,
    MIKA_CAPABILITY,
    UI_SKIN,
    PYTHON_PLUGIN,
}

object PluginPackageLoader {

    private const val TAG = "PluginPackageLoader"

    internal const val MAX_ENTRY_SIZE = 2L * 1024 * 1024
    private const val MAX_TOTAL_SIZE = 10L * 1024 * 1024
    private const val MANIFEST_ENTRY = "manifest.json"

    /** 声明式皮肤包中的皮肤资源路径(包根目录)。 */
    const val UI_SKIN_ENTRY = "skin.json"

    sealed class Result {
        data class Ok(val package_: LoadedPluginPackage) : Result()
        data class Err(val reason: String, val toolPkgError: ToolPkgImportException? = null) : Result()
    }

    data class LoadedPluginPackage(
        val manifest: PluginManifest,
        val entryCode: String,
        val extraFiles: Map<String, String> = emptyMap(),
        /**
         * `kind == "ui-skin"` 包解析出的声明式皮肤；其他种类为 null。
         *
         * 这里只做 JSON 结构解析，schema/取值范围/对比度由宿主
         * [io.zer0.muse.ui.theme.BubbleSkinValidator] 与 resolver 在渲染前判定，
         * 判定失败时用户看到的仍是内置 default 气泡，消息正文不受影响。
         */
        val skin: io.zer0.muse.ui.theme.BubbleSkin? = null,
        /** ToolPkg 包的 API 兼容结果；原生包、皮肤包与 Provider JSON 为 null。 */
        val toolPkgApi: ToolPkgApiCompatibilityResult? = null,
        /** 解析出的包格式；供导入预览与投稿预检展示。 */
        val format: PluginPackageFormat = PluginPackageFormat.MUSE_NATIVE,
        val toolPkgArchive: File? = null,
    )

    /** Probes the official manifest before applying ToolPkg-specific quotas. */
    internal fun loadToolPkgFile(file: File): Result? {
        if (!file.isFile || file.length() !in 1..ToolPkgBinaryArchive.MAX_ARCHIVE_BYTES) return null
        var isToolPkg = false
        return try {
            ZipFile(file).use { zip ->
                val json = zip.getEntry(MANIFEST_ENTRY)
                val hjson = zip.getEntry("manifest.hjson")
                val manifest = json ?: hjson ?: return null
                val text = zip.getInputStream(manifest).use {
                    readZipEntryWithLimit(it, ToolPkgBinaryArchive.MAX_METADATA_BYTES, manifest.name)
                }.decodeToString(throwOnInvalidSequence = true)
                val probe = if (json != null) AppJson.parseToJsonElement(text) as? JsonObject else ToolPkgDocument.parse(text)
                if (probe == null || "toolpkg_id" !in probe) return null
                isToolPkg = true
                require("id" !in probe && (json == null || hjson == null)) { "Ambiguous ToolPkg manifest" }
                val fields = ToolPkgDocument.parse(text)
                require(fields == probe) { "Ambiguous ToolPkg manifest" }
                val digest = ToolPkgBinaryArchive.digest(file)
                val binary = ToolPkgBinaryArchive(zip)
                binary.validateContents()
                val loaded = OperitToolPackage.convert(
                    fields,
                    emptyMap(),
                    binary = binary,
                    archiveSha256 = digest,
                ).copy(toolPkgArchive = file)
                require(digest == ToolPkgBinaryArchive.digest(file)) { "ToolPkg changed while importing" }
                Result.Ok(loaded)
            }
        } catch (failure: Exception) {
            if (!isToolPkg) return null // The established native ZIP reader handles a failed format probe.
            val error = failure as? ToolPkgImportException ?: ToolPkgImportException(
                ToolPkgImportException.Problem.INVALID_PACKAGE,
                "",
                failure.message ?: "Invalid ToolPkg archive",
            )
            Result.Err(error.message.orEmpty(), error)
        }
    }

    fun loadFromZip(zipBytes: ByteArray, allowToolPkg: Boolean = false): Result {
        var totalSize = 0L
        var manifestJson: String? = null
        val allFiles = mutableMapOf<String, String>()
        val archive = linkedMapOf<String, ByteArray>()
        var alternateManifest: String? = null
        val names = mutableSetOf<String>()

        try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!isSafeRelativePath(name)) {
                        return Result.Err("非法路径: $name")
                    }
                    if (!names.add(name)) return Result.Err("重复的 ZIP 条目: $name")
                    if (allowToolPkg && names.size > 512) return Result.Err("插件包包含过多文件")
                    if (entry.isDirectory) {
                        entry = zis.nextEntry
                        continue
                    }
                    // 接受的文件类型。.py 是 v2.7 起支持的插件运行时（内置 CPython 子进程）；
                    // 这里曾经只收 .js/.json/.md，于是 python 插件的入口文件在解包阶段
                    // 就被静默丢掉，后续报错却是「缺少入口文件」—— 根本原因在这里。
                    val lowerName = name.lowercase()
                    // 原生库必须**明确拒绝**，不能跟着"不认识的扩展名"一起被静默跳过：
                    // 静默跳过的结果是插件装得上、运行时才报"找不到库"，作者根本不知道为什么。
                    if (lowerName.endsWith(NATIVE_LIBRARY_EXTENSION)) {
                        return Result.Err(
                            "插件包包含原生库 '$name'：Android 10（API 29）起禁止从应用私有目录加载 .so（W^X 策略），" +
                                "外部插件无法使用原生库。确实需要时只能做成内置插件随 APK 打包。",
                        )
                    }
                    val accepted = ACCEPTED_FILE_EXTENSIONS.any { lowerName.endsWith(it) }
                    if (!accepted && !allowToolPkg) {
                        entry = zis.nextEntry
                        continue
                    }

                    val bytes = readZipEntryWithLimit(zis, MAX_ENTRY_SIZE, name)
                    totalSize += bytes.size
                    if (totalSize > MAX_TOTAL_SIZE) {
                        return Result.Err("解压总大小超过限制(${MAX_TOTAL_SIZE / 1024 / 1024}MB)")
                    }

                    if (allowToolPkg) {
                        if (name == "manifest.hjson") {
                            alternateManifest = bytes.decodeToString(throwOnInvalidSequence = true)
                        } else if (name != MANIFEST_ENTRY) archive[name] = bytes
                    }
                    if (accepted) {
                        val content = bytes.toString(Charsets.UTF_8)
                        if (name == MANIFEST_ENTRY) {
                            manifestJson = content
                        } else {
                            allFiles[name] = content
                        }
                    }
                    entry = zis.nextEntry
                }
            }
        } catch (e: IOException) {
            return Result.Err("ZIP 读取失败: ${e.message}")
        }

        if (manifestJson != null && alternateManifest != null) return Result.Err("Only one manifest is allowed")
        val json = manifestJson ?: alternateManifest ?: return Result.Err("缺少 manifest.json")
        if (allowToolPkg) {
            val fields = runCatching {
                if (alternateManifest != null) {
                    ToolPkgDocument.parse(json)
                } else {
                    AppJson.parseToJsonElement(json) as? JsonObject
                }
            }.getOrElse {
                return Result.Err("manifest.json 解析失败: ${it.message}")
            }
            if (fields != null &&
                (fields["kind"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content == "capability"
            ) {
                return Result.Err(
                    "已识别 Mika 能力包。请从技能导入入口查看可用条目；本入口无法安装其脚本工具、界面或设置。",
                )
            }
            if (fields != null && "toolpkg_id" in fields) {
                return runCatching {
                    require("id" !in fields) { "Ambiguous package identity" }
                    val checked = ToolPkgDocument.parse(json)
                    require(fields == checked) { "Ambiguous manifest" }
                    OperitToolPackage.convert(checked, allFiles, archive)
                }.fold(
                    onSuccess = { Result.Ok(it) },
                    onFailure = { error ->
                        val failure = error as? ToolPkgImportException ?: ToolPkgImportException(
                            ToolPkgImportException.Problem.INVALID_PACKAGE,
                            "",
                            error.message ?: "此 ToolPkg 无法导入",
                        )
                        Result.Err(failure.message.orEmpty(), failure)
                    },
                )
            }
        }
        if (alternateManifest != null) return Result.Err("A ToolPkg manifest must declare toolpkg_id")
        val manifest = runCatching {
            AppJson.decodeFromString<PluginManifest>(json)
        }.getOrElse { e ->
            return Result.Err("manifest.json 解析失败: ${e.message}")
        }

        if (manifest.id.isBlank() || manifest.name.isBlank()) {
            return Result.Err("manifest.json 缺少 id/name")
        }
        if (!PLUGIN_ID_REGEX.matches(manifest.id)) {
            return Result.Err("插件 id 只能包含小写字母、数字、下划线和连字符: ${manifest.id}")
        }
        if (manifest.tools.isEmpty() && manifest.kind != PluginSecurityGate.UI_SKIN_KIND && !manifest.hasToolPkgMain()) {
            return Result.Err("manifest.json 未声明任何工具")
        }
        // 外部包没有作者签名和内置信任根，不能通过清单自报 full-access。
        if (manifest.trust != "sandboxed") {
            return Result.Err("外部插件必须使用 sandboxed 信任级别")
        }

        // ── Phase 4: 声明式 ui-skin 包(无 tools、无 JS,只分发皮肤 JSON) ──
        if (manifest.kind == PluginSecurityGate.UI_SKIN_KIND) {
            if (manifest.tools.isNotEmpty()) {
                return Result.Err("ui-skin 插件不得声明可执行工具")
            }
            if (PluginSecurityGate.UI_SKIN_CAPABILITY !in manifest.capabilities) {
                return Result.Err("ui-skin 插件必须声明 ${PluginSecurityGate.UI_SKIN_CAPABILITY} 能力")
            }
            if (allFiles.keys.any { key -> FORBIDDEN_SKIN_EXTENSIONS.any { key.lowercase().endsWith(it) } }) {
                return Result.Err("ui-skin 插件不得包含 JS 文件")
            }
            val skinJson = allFiles[UI_SKIN_ENTRY]
                ?: return Result.Err("ui-skin 插件缺少皮肤资源: $UI_SKIN_ENTRY")
            val skin = runCatching {
                AppJson.decodeFromString<io.zer0.muse.ui.theme.BubbleSkin>(skinJson)
            }.getOrElse { e ->
                return Result.Err("$UI_SKIN_ENTRY 解析失败: ${e.message}")
            }
            Logger.i(TAG, "已加载 ui-skin 插件包: ${manifest.id} v${manifest.version} (皮肤 ${skin.id})")
            return Result.Ok(
                LoadedPluginPackage(
                    manifest = manifest,
                    // 声明式包没有 JS 入口;空串保证任何执行路径都拿不到可运行代码。
                    entryCode = "",
                    extraFiles = allFiles.toMap(),
                    skin = skin,
                    format = PluginPackageFormat.UI_SKIN,
                ),
            )
        }

        // 入口扩展名按 manifest.runtime 判定：python 运行时要求 .py，其余（默认 js）要求 .js。
        // 两处必须一致 —— 解包白名单、入口校验、PluginSecurityGate.rejectionReason
        // 三处对「这个插件能不能跑」给出同一个答案，否则又会出现「能装上但跑不了」。
        val expectedExt = expectedEntryExtension(manifest)
        if (!isSafeRelativePath(manifest.entry) || !manifest.entry.lowercase().endsWith(expectedExt)) {
            return Result.Err(
                "manifest.json 的入口文件路径非法（runtime=${manifest.runtime} 需要 $expectedExt 入口）: ${manifest.entry}",
            )
        }

        val entryCode = allFiles.remove(manifest.entry)
            ?: return Result.Err("缺少入口文件: ${manifest.entry}")

        if (manifest.isToolPkgHost() && !ToolPkgBundle.isBound(manifest, allFiles)) {
            return Result.Err("ToolPkg metadata does not match its entry")
        }
        Logger.i(TAG, "已加载插件包: ${manifest.id} v${manifest.version} (${manifest.tools.size} 工具)")
        return Result.Ok(
            LoadedPluginPackage(
                manifest = manifest,
                entryCode = entryCode,
                extraFiles = allFiles.toMap(),
                format = if (manifest.runtime.equals("python", ignoreCase = true)) {
                    PluginPackageFormat.PYTHON_PLUGIN
                } else {
                    PluginPackageFormat.MUSE_NATIVE
                },
            ),
        )
    }

    /**
     * 从已安装目录重建的包中取出声明式皮肤(非 ZIP 路径)。
     *
     * 与 [loadFromZip] 的 ui-skin 分支保持同一套约束:只接受 `kind == "ui-skin"`、
     * 声明 [PluginSecurityGate.UI_SKIN_CAPABILITY]、无工具且不含任何 `.js` 的包。
     * 任一条件不满足或 `skin.json` 解析失败返回 null,调用方据此回退内置 default,
     * 不做任何降级解析,也不接触插件目录以外的文件。
     */
    fun extractUiSkin(pluginPackage: LoadedPluginPackage): io.zer0.muse.ui.theme.BubbleSkin? {
        val manifest = pluginPackage.manifest
        if (manifest.kind != PluginSecurityGate.UI_SKIN_KIND) return null
        if (manifest.tools.isNotEmpty()) return null
        if (PluginSecurityGate.UI_SKIN_CAPABILITY !in manifest.capabilities) return null
        if (pluginPackage.extraFiles.keys.any { key -> FORBIDDEN_SKIN_EXTENSIONS.any { key.lowercase().endsWith(it) } }) return null
        val skinJson = pluginPackage.extraFiles[UI_SKIN_ENTRY] ?: return null
        return runCatching {
            AppJson.decodeFromString<io.zer0.muse.ui.theme.BubbleSkin>(skinJson)
        }.getOrNull()
    }

    /** 路径校验已收敛到 [SafePaths]（全仓一份实现）。这里只留转发，避免同名校验出现宽严不一。 */
    private fun isSafeRelativePath(path: String): Boolean = SafePaths.isSafeRelative(path)

    private val PLUGIN_ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]*$")

    /** 包内允许的文件类型。 */
    private val ACCEPTED_FILE_EXTENSIONS = listOf(".js", ".json", ".md", ".py")

    /** 原生库扩展名：单独识别，用于给出"平台不允许"的明确原因。 */
    private const val NATIVE_LIBRARY_EXTENSION = ".so"

    /** ui-skin 是声明式包，不得携带任何可执行代码。 */
    private val FORBIDDEN_SKIN_EXTENSIONS = listOf(".js", ".py")

    /** 按 manifest.runtime 得出入口文件应有的扩展名。 */
    private fun expectedEntryExtension(manifest: PluginManifest): String =
        if (manifest.runtime.equals("python", ignoreCase = true)) ".py" else ".js"
}
