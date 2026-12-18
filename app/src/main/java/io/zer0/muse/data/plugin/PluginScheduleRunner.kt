package io.zer0.muse.data.plugin

import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.schedule.readScheduleWorkEnabledOrFalse
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap

internal enum class PluginScheduleSource { POLL, WORKER }

internal class PluginScheduleRunner(
    private val pluginManager: PluginManager,
    private val bridge: PluginActivationBridge,
    private val ledger: PluginCapabilityGateway,
    private val settings: SettingsRepository,
    private val store: PluginScheduleStore,
    private val activityVisible: () -> Boolean,
    private val scheduleAvailable: () -> Boolean = { true },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val active = ConcurrentHashMap.newKeySet<String>()

    suspend fun tick(source: PluginScheduleSource): Int {
        if (!scheduleAvailable() || !settings.arePluginsGloballyEnabled()) return 0
        if ((source == PluginScheduleSource.WORKER || !activityVisible()) && !workEnabled()) return 0
        return pluginManager.list()
            .filter { it.enabled && it.kind == "tool" }
            .filter { ledger.hasScheduleGrant(it.id, background = !activityVisible()) }
            .sumOf { runSchedules(it.id, source) }
    }

    private suspend fun runSchedules(pluginId: String, source: PluginScheduleSource): Int {
        val plugin = pluginManager.loadVerifiedPlugin(pluginId) ?: return 0
        val lastRuns = store.load()
        return plugin.manifest.schedules.count { schedule ->
            val key = "$pluginId#${schedule.name}"
            if (!PluginScheduleDue.isDue(lastRuns[key], schedule.intervalMinutes, now())) return@count false
            if (!active.add(key)) return@count false
            try {
                bridge.invokeScheduled(pluginId, schedule) { manifest ->
                    claim(pluginId, key, schedule, manifest, source)
                }
            } finally {
                active.remove(key)
            }
        }
    }

    private suspend fun claim(
        pluginId: String,
        key: String,
        schedule: PluginScheduleDeclaration,
        manifest: PluginManifest,
        source: PluginScheduleSource,
    ): Boolean {
        if (!settings.arePluginsGloballyEnabled()) return false
        val workEnabled = workEnabled()
        val background = !activityVisible()
        if (!scheduleAvailable()) return false
        if ((background || source == PluginScheduleSource.WORKER) && !workEnabled) return false
        val current = pluginManager.findPlugin(pluginId)
        if (current?.enabled != true || current.kind != "tool") return false
        val required = if (background) {
            setOf(PluginCapabilityGateway.SCHEDULE, PluginCapabilityGateway.SCHEDULE_BACKGROUND)
        } else {
            setOf(PluginCapabilityGateway.SCHEDULE)
        }
        if (!manifest.capabilities.containsAll(required)) return false
        return ledger.claimScheduleGrant(pluginId, required) {
            store.tryClaim(key, schedule.intervalMinutes, now(), source, background)
        }
    }

    private suspend fun workEnabled(): Boolean = readScheduleWorkEnabledOrFalse { settings.scheduleWorkEnabledFlow.first() }
}
