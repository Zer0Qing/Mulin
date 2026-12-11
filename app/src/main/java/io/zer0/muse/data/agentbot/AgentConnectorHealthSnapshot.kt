package io.zer0.muse.data.agentbot

import io.zer0.muse.R

/** 连接器与本机能力健康灯状态。 */
enum class ConnectorHealthStatus { OK, WARN, ERROR, UNKNOWN }

/** 一行健康状态，文案用资源 id，界面按当前语言解析。 */
data class ConnectorHealthItem(
    val key: String,
    val status: ConnectorHealthStatus,
    val titleRes: Int,
    val detailRes: Int,
    val fixable: Boolean = true,
)

/** 「修复」按钮的落点；纯映射，便于单测覆盖每个 key。 */
enum class ConnectorFixTarget {
    RUNTIME,
    ACCESSIBILITY,
    PERMISSION_WIZARD,
    MCP,
    NOTIFICATION,
    CALENDAR,
    CHANNEL,
    REFRESH,
}

/** key 与健康快照里的 item.key 一致；未知 key 只刷新，不乱跳设置。 */
fun connectorFixTarget(key: String): ConnectorFixTarget = when (key) {
    "proot" -> ConnectorFixTarget.RUNTIME
    "accessibility" -> ConnectorFixTarget.ACCESSIBILITY
    "virtual_display" -> ConnectorFixTarget.PERMISSION_WIZARD
    "mcp" -> ConnectorFixTarget.MCP
    "notification" -> ConnectorFixTarget.NOTIFICATION
    "calendar" -> ConnectorFixTarget.CALENDAR
    "channel" -> ConnectorFixTarget.CHANNEL
    else -> ConnectorFixTarget.REFRESH
}

/** 工作台「设备与连接状态」的完整快照。 */
data class AgentConnectorHealthSnapshot(
    val items: List<ConnectorHealthItem> = emptyList(),
) {
    fun withMcpReadiness(ready: Boolean): AgentConnectorHealthSnapshot = copy(
        items = items.map { item ->
            if (item.key != "mcp") {
                item
            } else {
                item.copy(
                    status = if (ready) ConnectorHealthStatus.OK else ConnectorHealthStatus.WARN,
                    detailRes = if (ready) R.string.agent_connector_ready else R.string.agent_connector_needs_action,
                )
            }
        },
    )

    val hasIssue: Boolean
        get() = items.any { it.status == ConnectorHealthStatus.WARN || it.status == ConnectorHealthStatus.ERROR }
}

/** 将布尔能力探测结果组装为稳定、可测的健康快照。 */
object AgentConnectorHealthSnapshotFactory {
    /**
     * [virtualDisplayReady] / [notificationReady] / [calendarReady] 允许 null：
     * null 表示「尚未检查」，必须显示中性 UNKNOWN，而不是当成掉线 WARN。
     */
    fun from(
        prootReady: Boolean,
        accessibilityReady: Boolean,
        virtualDisplayReady: Boolean?,
        notificationReady: Boolean?,
        calendarReady: Boolean?,
        mcpEnabledCount: Int,
        channelCount: Int,
        channelOnlineCount: Int = channelCount,
        channelIssueCount: Int = 0,
    ): AgentConnectorHealthSnapshot {
        fun status(ready: Boolean?): ConnectorHealthStatus = when (ready) {
            true -> ConnectorHealthStatus.OK
            false -> ConnectorHealthStatus.WARN
            null -> ConnectorHealthStatus.UNKNOWN
        }

        val channelStatus = when {
            channelIssueCount > 0 -> ConnectorHealthStatus.ERROR
            channelOnlineCount > 0 -> ConnectorHealthStatus.OK
            else -> ConnectorHealthStatus.WARN
        }

        return AgentConnectorHealthSnapshot(
            items = listOf(
                item("proot", status(prootReady), R.string.agent_connector_proot),
                item("accessibility", status(accessibilityReady), R.string.agent_connector_accessibility),
                item("virtual_display", status(virtualDisplayReady), R.string.agent_connector_virtual_display),
                item("notification", status(notificationReady), R.string.agent_connector_notification),
                item("calendar", status(calendarReady), R.string.agent_connector_calendar),
                item("mcp", status(mcpEnabledCount > 0), R.string.agent_connector_mcp),
                item("channel", channelStatus, R.string.agent_connector_channel),
            ),
        )
    }

    private fun item(key: String, status: ConnectorHealthStatus, titleRes: Int) = ConnectorHealthItem(
        key = key,
        status = status,
        titleRes = titleRes,
        detailRes = when (status) {
            ConnectorHealthStatus.OK -> R.string.agent_connector_ready
            ConnectorHealthStatus.UNKNOWN -> R.string.agent_connector_unchecked
            ConnectorHealthStatus.WARN, ConnectorHealthStatus.ERROR -> R.string.agent_connector_needs_action
        },
    )
}
