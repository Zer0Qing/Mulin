package io.zer0.muse.launcher

internal enum class LauncherIcon(val componentSuffix: String) {
    MorningDew(".LauncherIconMorningDew"),
    ForestEar(".LauncherIconForestEar"),
    XiaomuSilhouette(".LauncherIconXiaomuSilhouette"),
    XiaomuPortrait(".LauncherIconXiaomuPortrait"),
    OriginalLeaf(".LauncherIconOriginalLeaf"),
}

internal data class LauncherIconSelection(val icon: LauncherIcon?, val failed: Boolean = false)

internal interface LauncherIconComponents {
    fun enabledIcons(): Set<LauncherIcon>

    fun activate(target: LauncherIcon, enabled: Set<LauncherIcon>)
}

internal class LauncherIconController(
    private val components: LauncherIconComponents,
    private val reportFailure: (RuntimeException) -> Unit,
) {
    fun restore(): LauncherIconSelection = update(requested = null)

    fun select(icon: LauncherIcon): LauncherIconSelection = update(requested = icon)

    @Synchronized
    private fun update(requested: LauncherIcon?): LauncherIconSelection {
        val enabled = try {
            components.enabledIcons()
        } catch (error: RuntimeException) {
            reportFailure(error)
            return LauncherIconSelection(icon = null, failed = true)
        }
        // The new default can resolve alongside a previously selected alias after an upgrade.
        val previous = LauncherIcon.entries.firstOrNull { it in enabled } ?: LauncherIcon.OriginalLeaf
        val target = requested ?: previous
        return try {
            activateAndVerify(target, enabled)
            LauncherIconSelection(target)
        } catch (error: RuntimeException) {
            reportFailure(error)
            recover(previous)
        }
    }

    private fun activateAndVerify(target: LauncherIcon, enabled: Set<LauncherIcon>) {
        val expected = setOf(target)
        if (enabled == expected) return

        components.activate(target, enabled)
        check(components.enabledIcons() == expected) { "Launcher icon change did not settle" }
    }

    private fun recover(previous: LauncherIcon): LauncherIconSelection {
        return try {
            activateAndVerify(previous, components.enabledIcons())
            LauncherIconSelection(previous, failed = true)
        } catch (error: RuntimeException) {
            reportFailure(error)
            val activeIcon = try {
                components.enabledIcons().singleOrNull()
            } catch (readError: RuntimeException) {
                reportFailure(readError)
                null
            }
            LauncherIconSelection(activeIcon, failed = true)
        }
    }
}
