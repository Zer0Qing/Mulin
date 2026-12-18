package io.zer0.muse.data.plugin

import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.coroutineContext

internal data class ToolPkgSettingsSubpackage(
    val name: String,
    val enabled: Boolean,
    val enabledByDefault: Boolean,
    val toolCount: Int,
    val disabledByUser: Boolean = false,
)

internal interface ToolPkgSettingsSubpackageStore {
    fun entries(): List<ToolPkgSettingsSubpackage>
    suspend fun setEnabled(before: ToolPkgSettingsSubpackage, enabled: Boolean)
}

internal class ToolPkgSoftwareSettingsPackages(private val store: ToolPkgSettingsSubpackageStore) {
    suspend fun list(): JsonObject {
        val packages = store.entries()
        return buildJsonObject {
            put("externalPackagesPath", "")
            put("scriptDevGuide", "")
            put("totalCount", packages.size)
            put("builtInCount", 0)
            put("externalCount", packages.size)
            put("enabledCount", packages.count { it.enabled })
            put("disabledCount", packages.count { !it.enabled })
            put(
                "packages",
                JsonArray(
                    packages.map { child ->
                        buildJsonObject {
                            put("packageName", child.name)
                            put("displayName", child.name)
                            put("description", "")
                            put("isBuiltIn", false)
                            put("enabledByDefault", child.enabledByDefault)
                            put("enabled", child.enabled)
                            put("imported", true)
                            put("isDisabledByUser", child.disabledByUser)
                            put("toolCount", child.toolCount)
                            put("manageMode", "toggle_only")
                        }
                    },
                ),
            )
            put("packageLoadErrors", buildJsonObject {})
        }
    }

    suspend fun setEnabled(args: JsonObject, approve: suspend (ToolPkgSettingsReview) -> Unit, recheck: suspend () -> Unit): JsonObject {
        val name = args.requiredText("packageName")
        val before = requireSettingsValue(store.entries().singleOrNull { it.name.equals(name, ignoreCase = true) }) {
            "Choose a declared subpackage from this package"
        }
        val enabled = requireSettingsValue((args["enabled"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull) {
            "enabled is required"
        }
        if (before.enabled != enabled) {
            val method = ToolPkgSettingsMethod.setSandboxPackageEnabled
            approve(ToolPkgSettingsReview(method, before.name, enableSubpackage = enabled))
            recheck()
            store.setEnabled(before, enabled)
        }
        val after = store.entries().singleOrNull { it.name == before.name }
        requireSettings(after?.enabled == enabled) { "The subpackage state could not be confirmed" }
        return buildJsonObject {
            put("packageName", before.name)
            put("requestedEnabled", enabled)
            put("previousEnabled", before.enabled)
            put("currentEnabled", enabled)
            put("message", if (enabled == before.enabled) "Subpackage state unchanged" else "Subpackage state updated")
        }
    }
}

internal class ToolPkgSignedSubpackageStore(
    private val manager: PluginManager,
    private val plugin: PluginManager.VerifiedPlugin,
) : ToolPkgSettingsSubpackageStore {
    override fun entries(): List<ToolPkgSettingsSubpackage> {
        requireSettings(manager.loadVerifiedPlugin(plugin.id)?.contentIdentity == plugin.contentIdentity) {
            "The signed package changed"
        }
        val installed = requireNotNull(manager.findPlugin(plugin.id))
        val children = manager.toolPkgSubpackages(plugin.id)
        requireSettings(installed.contentSha256 == plugin.contentIdentity && manager.findPlugin(plugin.id) == installed) {
            "The signed package changed"
        }
        return children.map { (child, enabled) ->
            ToolPkgSettingsSubpackage(
                child.id,
                enabled,
                child.enabledByDefault,
                child.tools.size,
                disabledByUser = installed.toolPkgSubpackageOverrides[child.id.lowercase()] == false,
            )
        }
    }

    override suspend fun setEnabled(before: ToolPkgSettingsSubpackage, enabled: Boolean) {
        val authorization = requireNotNull(coroutineContext[ToolPkgSettingsCommit])
        val commit = ToolPkgSettingsCommit(requireNotNull(coroutineContext[Job])) {
            authorization.check()
            requireSettings(entries().singleOrNull { it.name == before.name } == before) {
                "The subpackage changed while awaiting approval"
            }
        }
        withContext(commit) {
            manager.setToolPkgSubpackageEnabled(plugin.id, before.name, enabled, plugin.contentIdentity).getOrThrow()
        }
    }
}
