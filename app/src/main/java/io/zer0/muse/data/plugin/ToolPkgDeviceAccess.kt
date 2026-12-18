package io.zer0.muse.data.plugin

import android.app.Activity
import io.zer0.muse.ui.common.CurrentActivityTracker
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class ToolPkgDeviceOwner(
    val pluginId: String,
    val identity: String,
    val sessionId: String,
    val spaceId: String,
    val assistantId: String?,
)

internal class ToolPkgDeviceAccess(
    val owner: ToolPkgDeviceOwner,
    val activity: Activity,
    val invocationId: String = "",
    val running: suspend () -> Boolean = { true },
    val current: suspend () -> Boolean,
) {
    private val foregroundGeneration = CurrentActivityTracker.foregroundGeneration()

    suspend fun recheck() {
        currentCoroutineContext().ensureActive()
        check(isExecutable()) { "Device access was revoked or the source left the foreground" }
    }

    suspend fun isCurrent(): Boolean = foregroundCurrent() && current() && foregroundCurrent()
    suspend fun isExecutable(): Boolean = running() && isCurrent()

    private fun foregroundCurrent(): Boolean =
        isForeground(activity) && CurrentActivityTracker.foregroundGeneration() == foregroundGeneration

    companion object {
        const val MEDIA = "device.media"
        const val TASKER = "device.tasker"

        fun requestedTimeout(capabilities: List<String>): Long = if (PluginCapabilityGateway.RUNTIME_LONG in capabilities &&
            capabilities.any { it == MEDIA || it == TASKER || it == "host.tool.invoke" }
        ) {
            40_000
        } else {
            PluginExecutionBudget.DEFAULT_TIMEOUT_MS
        }

        fun foreground(): Activity = requireNotNull(CurrentActivityTracker.current()?.takeIf(::isForeground)) {
            "Open Mulin in the foreground to use this device feature"
        }

        fun isForeground(activity: Activity): Boolean =
            CurrentActivityTracker.current() === activity && !activity.isFinishing && !activity.isDestroyed
    }
}

internal fun JsonObject.onlyDeviceFields(vararg allowed: String) {
    require(keys.all { it in allowed }) { "Unsupported device option" }
}

internal fun JsonObject.deviceString(key: String): String? {
    if (key !in this) return null
    return requireNotNull(string(key)) { "$key must be a string" }
}

internal fun JsonObject.deviceNumber(key: String): String? {
    if (key !in this) return null
    val value = get(key) as? JsonPrimitive
    return requireNotNull(value?.content?.takeIf { it.length in 1..24 && it == it.trim() }) { "Invalid $key" }
}
