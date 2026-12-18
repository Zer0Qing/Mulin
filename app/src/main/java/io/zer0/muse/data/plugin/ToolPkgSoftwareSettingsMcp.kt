package io.zer0.muse.data.plugin

import android.os.SystemClock
import io.zer0.muse.mcp.McpRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal enum class ToolPkgMcpStatus(val wire: String) {
    READY("ready"),
    FAILED("failed"),
    TIMED_OUT("timed_out"),
    CHANGED("changed"),
}

internal class ToolPkgMcpTarget(
    val label: String,
    val restart: suspend (Long, suspend () -> Unit) -> ToolPkgMcpStatus,
)

internal class ToolPkgSoftwareSettingsMcp(
    private val targets: () -> List<ToolPkgMcpTarget>,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    suspend fun call(args: JsonObject, approve: suspend (ToolPkgSettingsReview) -> Int?, recheck: suspend () -> Unit): JsonObject {
        val limit = (args["timeoutMs"] as? JsonPrimitive)?.longOrNull?.coerceIn(5_000L, 45_000L) ?: 30_000L
        val choices = targets().take(32)
        val selected = approve(
            ToolPkgSettingsReview(
                ToolPkgSettingsMethod.restartMcpWithLogs,
                "",
                choices = choices.map(ToolPkgMcpTarget::label),
            ),
        )
        val target = requireSettingsValue(selected?.let(choices::getOrNull)) { "No MCP connection was selected" }
        recheck()
        val started = now()
        val status = target.restart(limit, recheck)
        val ready = status == ToolPkgMcpStatus.READY
        return buildJsonObject {
            put("timeoutMs", limit)
            put("elapsedMs", (now() - started).coerceAtLeast(0))
            put("timedOut", status == ToolPkgMcpStatus.TIMED_OUT)
            put("progress", if (ready) 100 else 0)
            put("message", status.wire)
            put("pluginsTotal", 1)
            put("pluginsStarted", if (ready) 1 else 0)
            put("successCount", if (ready) 1 else 0)
            put("failedCount", if (ready) 0 else 1)
            put(
                "plugins",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("id", "selected")
                            put("displayName", "")
                            put("shortName", "")
                            put("status", status.wire)
                            put("message", status.wire)
                            put("serviceName", "")
                            put("log", "")
                        },
                    )
                },
            )
            put("extraLogs", buildJsonObject {})
        }
    }
}

internal fun toolPkgMcpSettings(registry: () -> McpRegistry) = ToolPkgSoftwareSettingsMcp(
    targets = {
        val current = registry()
        current.toolPkgReconnectTargets().groupBy { it.name.trim() }.values.mapNotNull { it.singleOrNull() }.map { config ->
            ToolPkgMcpTarget(config.name) { timeout, recheck -> current.reconnectToolPkgTarget(config, timeout, recheck) }
        }
    },
)
