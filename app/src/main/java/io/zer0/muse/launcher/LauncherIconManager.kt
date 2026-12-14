package io.zer0.muse.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import io.zer0.common.Logger

internal object LauncherIconManager {
    private var controller: LauncherIconController? = null

    fun restore(context: Context): LauncherIconSelection = controller(context).restore()

    fun select(context: Context, icon: LauncherIcon): LauncherIconSelection = controller(context).select(icon)

    @Synchronized
    private fun controller(context: Context): LauncherIconController {
        return controller ?: LauncherIconController(
            components = PackageLauncherIconComponents(context.applicationContext),
            reportFailure = { Logger.w("LauncherIcon", "Launcher icon update failed", it) },
        ).also { controller = it }
    }
}

private class PackageLauncherIconComponents(context: Context) : LauncherIconComponents {
    private val packageManager = context.packageManager
    private val components = LauncherIcon.entries.associateWith {
        ComponentName(context.packageName, context.packageName + it.componentSuffix)
    }
    private val launcherIntent = Intent(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
        .setPackage(context.packageName)

    override fun enabledIcons(): Set<LauncherIcon> {
        val names = packageManager.queryIntentActivities(launcherIntent, 0)
            .mapTo(hashSetOf()) { it.activityInfo.name }
        return LauncherIcon.entries.filterTo(linkedSetOf()) { components.getValue(it).className in names }
    }

    override fun activate(target: LauncherIcon, enabled: Set<LauncherIcon>) {
        val changes = buildList {
            // Older Android releases offer individual writes. Keep a launchable icon if the second write fails.
            if (target !in enabled) add(target to PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
            for (icon in enabled) {
                if (icon != target) add(icon to PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
            }
        }
        val flags = PackageManager.DONT_KILL_APP
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.setComponentEnabledSettings(
                changes.map { (icon, state) ->
                    PackageManager.ComponentEnabledSetting(components.getValue(icon), state, flags)
                },
            )
        } else {
            for ((icon, state) in changes) {
                packageManager.setComponentEnabledSetting(components.getValue(icon), state, flags)
                if (icon == target) {
                    check(target in enabledIcons()) { "New launcher icon did not resolve" }
                }
            }
        }
    }
}
