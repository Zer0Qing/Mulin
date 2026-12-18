package io.zer0.muse.data.plugin

import io.zer0.ai.plugin.ProviderPlugin
import io.zer0.ai.plugin.ProviderPluginRegistry
import io.zer0.common.Logger
import java.io.File

/** 从已启用插件包重建供应商声明，使用包 ID 绑定声明与安装状态。 */
class PluginProviderSync(
    private val pluginManager: PluginManager,
    private val registry: ProviderPluginRegistry,
) {

    data class Report(val registered: Int, val removed: Int)

    /** 同步一次。幂等：可以反复调用。 */
    suspend fun sync(): Report {
        val declarations = pluginManager.list().mapNotNull { plugin ->
            plugin.takeIf { it.kind == KIND_PROVIDER && it.enabled }?.let(::readDeclaration)
        }
        val removed = registry.replacePackagedPlugins(declarations)
        Logger.i(TAG, "供应商插件同步完成: 注册 ${declarations.size} / 移除 $removed")
        return Report(declarations.size, removed)
    }

    /**
     * 读包内 `provider.json`。
     *
     * 解析失败或字段不合法一律返回 null（调用方据此注销）——
     * 一个坏掉的声明不该让供应商列表停在半旧状态。
     */
    private fun readDeclaration(plugin: PluginManager.InstalledPlugin): ProviderPlugin? {
        val file = File(pluginManager.pluginDirFor(plugin.id), DECLARATION_FILE)
        if (!file.isFile) return null
        val parsed = runCatching {
            io.zer0.common.AppJson.decodeFromString(ProviderPlugin.serializer(), file.readText())
        }.onFailure { Logger.w(TAG, "provider.json 解析失败: ${plugin.id} — ${it.message}") }
            .getOrNull() ?: return null
        val normalized = parsed.copy(id = plugin.id, displayName = parsed.displayName.ifBlank { plugin.name })
        val valid = normalized.displayName.isNotBlank() &&
            normalized.baseUrl.startsWith("https://", ignoreCase = true)
        if (!valid) {
            Logger.w(TAG, "provider.json 字段不合法(需要 https baseUrl 与名称): ${plugin.id}")
            return null
        }
        return normalized
    }

    private companion object {
        const val TAG = "PluginProviderSync"

        const val KIND_PROVIDER = "provider"

        /** 声明文件名（固定，避免同一包里出现两个入口）。 */
        const val DECLARATION_FILE = "provider.json"
    }
}
