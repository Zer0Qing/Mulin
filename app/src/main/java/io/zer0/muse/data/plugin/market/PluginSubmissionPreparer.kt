package io.zer0.muse.data.plugin.market

import io.zer0.muse.data.plugin.PluginPackageLoader
import io.zer0.muse.data.plugin.PluginSecurityGate
import java.io.File

/** 作者侧投稿状态；只有本地可核实的状态才允许展示为已发送/已受理。 */
enum class PluginSubmissionState {
    DRAFT_READY,
    SENT,
    ACCEPTED,
    PUBLISHED,
    REJECTED,
    CHANGES_REQUESTED,
    WITHDRAWN,
    CLOSED,
}

/**
 * 一次投稿预检的结果。
 *
 * [publicFields] 是准备交给现有投稿渠道的全部内容，字段白名单之外的信息
 * （本机路径、正文、凭据、目录授权）一律不进入这里。渠道不能确认回执时，
 * 调用方只能把状态停在 [PluginSubmissionState.DRAFT_READY]。
 */
data class PluginSubmissionPreview(
    val fileName: String,
    val id: String,
    val name: String,
    val version: String,
    val runtime: String,
    val description: String,
    val tools: List<String>,
    val capabilities: List<String>,
    val permissions: List<String>,
    val packageSha256: String,
    val contentSha256: String,
    val extraFileCount: Int,
    val warnings: List<String>,
) {
    val publicFields: Map<String, String>
        get() = buildMap {
            put("id", id)
            put("name", name)
            put("version", version)
            put("runtime", runtime)
            put("description", description)
            put("tools", tools.joinToString(", "))
            put("capabilities", capabilities.joinToString(", "))
            put("permissions", permissions.joinToString(", "))
            put("package_sha256", packageSha256)
            put("content_sha256", contentSha256)
            put("extra_file_count", extraFileCount.toString())
        }

    fun toIssueBody(): String = buildString {
        appendLine("### 插件投稿预检")
        appendLine()
        publicFields.forEach { (key, value) -> appendLine("- $key: $value") }
        if (warnings.isNotEmpty()) {
            appendLine()
            appendLine("### 预检提示")
            warnings.forEach { appendLine("- $it") }
        }
    }
}

internal object PluginSubmissionPreparer {
    fun prepare(
        pluginPackage: PluginPackageLoader.LoadedPluginPackage,
        fileName: String,
        packageSha256: String,
        contentSha256: String,
    ): PluginSubmissionPreview {
        val manifest = pluginPackage.manifest
        val safeFileName = File(fileName).name.take(160)
        val warnings = buildList {
            if (manifest.signature == null) add("未签名：投稿后维护者需要完成签名或明确标记为隔离草稿")
            if (pluginPackage.toolPkgApi != null) {
                add("ToolPkg API ${pluginPackage.toolPkgApi.normalizedVersion}: 仅按宿主已实现契约声明")
            }
            if (manifest.runtime.equals("python", ignoreCase = true)) add("Python 运行时需要内置解释器")
            if (manifest.tools.isEmpty() && manifest.kind != PluginSecurityGate.UI_SKIN_KIND) {
                add("没有可执行工具：只能作为声明式资源包")
            }
        }
        return PluginSubmissionPreview(
            fileName = safeFileName,
            id = manifest.id,
            name = manifest.name.ifBlank { manifest.id },
            version = manifest.version,
            runtime = manifest.runtime,
            description = manifest.description.take(2000),
            tools = manifest.tools.map { it.name },
            capabilities = manifest.capabilities,
            permissions = manifest.permissions,
            packageSha256 = packageSha256,
            contentSha256 = contentSha256,
            extraFileCount = pluginPackage.extraFiles.size,
            warnings = warnings,
        )
    }
}
