package io.zer0.muse.data.plugin

internal class ToolPkgSubpackageDependencies(
    private val installed: List<PluginManager.InstalledPlugin>,
    private val metadata: (PluginManager.InstalledPlugin) -> Pair<ToolPkgBundle, ToolPkgSubpackages>?,
) {
    data class Target(val installation: PluginManager.InstalledPlugin, val subpackage: String? = null)

    private val parts by lazy {
        installed.asSequence().filter { it.installationConfirmed && it.toolPkgApi != null }
            .mapNotNull { plugin -> metadata(plugin)?.let { plugin to it } }.toList()
    }

    fun resolve(reference: String): Target? {
        val qualified = reference.split(':', limit = 2)
        if (qualified.size == 2) {
            val installation = installed.firstOrNull {
                it.id == ToolPkgBundle.pluginId(qualified.first()) && it.installationConfirmed && it.toolPkgApi != null
            } ?: return null
            val (bundle, parts) = metadata(installation) ?: return null
            check(bundle.packageId == qualified.first())
            return parts.definitions.firstOrNull { it.id.equals(qualified.last(), true) }?.let { Target(installation, it.id) }
        }
        val targets = buildList {
            installed.firstOrNull { it.id == reference && it.toolPkgApi == null && it.kind == "tool" }?.let { add(Target(it)) }
            installed.firstOrNull { it.id == ToolPkgBundle.pluginId(reference) && it.toolPkgApi != null }?.let { add(Target(it)) }
            for ((installation, pair) in parts) {
                val (_, subpackages) = pair
                subpackages.definitions.firstOrNull { it.id.equals(reference, true) }?.let { add(Target(installation, it.id)) }
            }
        }
        check(targets.size <= 1) { "Ambiguous ToolPkg dependency: $reference" }
        return targets.singleOrNull()
    }
}
