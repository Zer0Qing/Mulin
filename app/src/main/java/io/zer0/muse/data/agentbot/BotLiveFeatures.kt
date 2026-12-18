package io.zer0.muse.data.agentbot

import android.content.Context
import android.content.SharedPreferences
import io.zer0.common.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class BotLiveFeatureFlags(
    val enabled: Boolean = false,
    val progress: Boolean = true,
    val web: Boolean = false,
    val autoContinue: Boolean = false,
    val enabledEpoch: Long = 0L,
    val autoEpoch: Long = 0L,
    val taskReactions: Boolean = true,
)

internal object BotLiveFeatures {
    private data class Entry(
        val state: MutableStateFlow<BotLiveFeatureFlags>,
        val flow: StateFlow<BotLiveFeatureFlags> = state.asStateFlow(),
    )

    private const val preferencesName = "bot_live_features"
    private val lock = Any()
    private val defaults = BotLiveFeatureFlags()
    private val permissionRevision = MutableStateFlow(0L)
    val permissionChanges = permissionRevision.asStateFlow()
    private val entries = mutableMapOf<String, Entry>()
    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        synchronized(lock) {
            if (preferences != null) return
            val stored = context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
            preferences = stored
            entries.forEach { (id, entry) -> entry.state.value = read(stored, id) }
        }
    }

    fun enabled(botId: String): Boolean = observe(botId).value.enabled
    fun progress(botId: String): Boolean = observe(botId).value.progress
    fun web(botId: String): Boolean = observe(botId).value.web

    fun observe(botId: String): StateFlow<BotLiveFeatureFlags> = synchronized(lock) {
        entry(botId).flow
    }

    fun setEnabled(botId: String, enabled: Boolean) = update(botId) {
        if (it.enabled == enabled) it else it.copy(enabled = enabled, enabledEpoch = it.enabledEpoch + 1)
    }
    fun setProgress(botId: String, enabled: Boolean) = update(botId) { it.copy(progress = enabled) }
    fun setWeb(botId: String, enabled: Boolean) = update(botId) { it.copy(web = enabled) }
    fun setTaskReactions(botId: String, enabled: Boolean) = update(botId) { it.copy(taskReactions = enabled) }
    fun setAutoContinue(botId: String, enabled: Boolean) = update(botId) {
        if (!it.enabled || it.autoContinue == enabled) {
            it
        } else {
            it.copy(autoContinue = enabled, autoEpoch = it.autoEpoch + 1)
        }
    }

    private fun entry(botId: String): Entry = entries.getOrPut(botId) {
        Entry(MutableStateFlow(preferences?.let { read(it, botId) } ?: defaults))
    }

    private fun read(stored: SharedPreferences, botId: String): BotLiveFeatureFlags = if (botId.isBlank()) {
        defaults
    } else {
        BotLiveFeatureFlags(
            enabled = stored.getBoolean("$botId.enabled", defaults.enabled),
            progress = stored.getBoolean("$botId.progress", defaults.progress),
            web = stored.getBoolean("$botId.web", defaults.web),
            autoContinue = stored.getBoolean("$botId.autoContinue", defaults.autoContinue),
            enabledEpoch = stored.getLong("$botId.enabledEpoch", defaults.enabledEpoch),
            autoEpoch = stored.getLong("$botId.autoEpoch", defaults.autoEpoch),
            taskReactions = stored.getBoolean("$botId.taskReactions", defaults.taskReactions),
        )
    }

    private fun notifyPermissionChange(botId: String) {
        io.zer0.muse.tools.DelegationPermission.invalidate(botId)
        permissionRevision.value++
    }

    private fun update(botId: String, transform: (BotLiveFeatureFlags) -> BotLiveFeatureFlags) {
        synchronized(lock) {
            val stored = preferences ?: return
            if (botId.isBlank()) return
            val state = entry(botId).state
            val next = transform(state.value)
            if (next == state.value) return
            val update = stored.edit()
                .putBoolean("$botId.enabled", next.enabled)
                .putBoolean("$botId.progress", next.progress)
                .putBoolean("$botId.web", next.web)
                .putBoolean("$botId.autoContinue", next.autoContinue)
                .putLong("$botId.enabledEpoch", next.enabledEpoch)
                .putLong("$botId.autoEpoch", next.autoEpoch)
                .putBoolean("$botId.taskReactions", next.taskReactions)
            if (next.enabledEpoch != state.value.enabledEpoch || next.autoEpoch != state.value.autoEpoch) {
                if (!update.commit()) {
                    Logger.w("BotLiveFeatures", "Could not save the task permission setting")
                    state.value = next.copy(enabled = false, autoContinue = false)
                    notifyPermissionChange(botId)
                    return
                }
            } else {
                update.apply()
            }
            val permissionChanged = state.value.enabledEpoch != next.enabledEpoch
            state.value = next
            if (permissionChanged) notifyPermissionChange(botId)
        }
    }
}
