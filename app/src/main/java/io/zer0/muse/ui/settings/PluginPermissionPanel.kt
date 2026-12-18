package io.zer0.muse.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityAudit
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginCapabilityLedgers
import io.zer0.muse.data.plugin.PluginPermissionTier
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgMemoryPolicy
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.settings.StatusDot
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodySmallStrong
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.ui.theme.statusColors
import java.text.DateFormat
import java.util.Date

/**
 * 插件权限面板：让用户**看见并改掉**一个插件能做什么（P0-3）。
 *
 * 为什么必须有它：P0-2 之后能力声明真的会拦请求了。如果用户只能在安装那一刻看一眼清单，
 * 那么"以前忘声明也能用、现在被拒"的存量插件就没有出路 —— 正确性会直接变成用户体验事故。
 * 所以这里同时提供：撤销已声明能力、批准升级新增的能力、以及**被拒调用的一键会话放行**。
 *
 * 单独成文件而不是塞进 [PluginManagePage]：那个文件已经 97KB，再往里加长列表会让它彻底没法读。
 */
@Composable
fun PluginPermissionPanel(
    gateway: PluginCapabilityGateway,
    pluginId: String,
    declaredCapabilities: List<String>,
    modifier: Modifier = Modifier,
    /** `manifest.runtime`；为 `python` 时额外渲染高信任开关（P0-5）。 */
    runtime: String = "js",
) {
    // 账本是网关内部状态，Compose 看不见它；用改版本号的方式让每次操作后重新读一次。
    val revision by gateway.changes.collectAsStateWithLifecycle()
    val saveError = stringResource(R.string.plugin_change_failed)
    val context = LocalContext.current
    fun save(action: () -> Unit) {
        runCatching(action).onFailure {
            io.zer0.muse.ui.common.feedback.MuseToast.show(saveError)
        }
    }
    val identity = ToolPkgHost.current()?.manager?.findPlugin(pluginId)?.contentSha256
    val snapshot = remember(pluginId, declaredCapabilities, runtime, revision, identity) {
        PermissionSnapshot.from(gateway, pluginId, declaredCapabilities, runtime, identity)
    }
    fun setCapability(row: CapabilityRow, next: Boolean) = save {
        if (row.capability in ToolPkgMemoryPolicy.capabilities) {
            gateway.grantToolPkgMemory(pluginId, row.capability, next, declaredCapabilities, requireNotNull(identity))
        } else {
            gateway.grant(pluginId, row.capability, next, declaredCapabilities, PluginPermissionTier.ALWAYS)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        Text(
            text = stringResource(R.string.plugin_permission_section_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.plugin_permission_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (snapshot.pendingApproval.isNotEmpty()) {
            Text(
                stringResource(R.string.plugin_permission_pending_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
        }

        // 运行时说明与能力开关收敛进同一张分组卡：同一份账本、同一套行形态，
        // 用户不必分辨"这行是说明还是开关"。
        CardGroup {
            if (snapshot.nodeRuntime) {
                // 7-4：node 档与 js 档的执行载体不同（子进程 + vm 上下文），
                // 不说清楚就会被当成"和别的插件一样"，而它恰恰是**默认档**。
                content(key = "node_runtime_note") {
                    Text(
                        text = stringResource(R.string.plugin_permission_node_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(
                            horizontal = MuseSpacing.lg,
                            vertical = MuseSpacing.md,
                        ),
                    )
                }
            }
            if (snapshot.pythonRuntime) {
                // Python 档是另一级信任（同 UID 子进程、能直接读写应用数据目录），
                // 差别写成副标题紧跟开关，而不是另起一段让用户自己关联。
                switchItem(
                    key = "python_runtime",
                    title = stringResource(R.string.plugin_permission_python_title),
                    subtitle = stringResource(R.string.plugin_permission_python_warning),
                    checked = snapshot.pythonAllowed,
                    onCheckedChange = { next ->
                        save {
                            gateway.grant(
                                pluginId = pluginId,
                                capability = PluginCapabilityGateway.RUNTIME_PYTHON,
                                allowed = next,
                                declared = declaredCapabilities,
                            )
                        }
                    },
                )
            }
            snapshot.declared.forEach { row ->
                // 显示"这会做什么"而不是能力标识符：用户点的是后果，不是键名。
                // 标识符仍挂在开关的无障碍描述上 —— 文案随语言变，键不能变。
                val label = PluginCapabilityCopy.text(context, row.capability)
                val sensitive = PluginCapabilityCopy.isSensitive(row.capability)
                item(
                    key = row.capability,
                    onClick = { setCapability(row, !row.allowed) },
                    trailingContent = {
                        MuseSwitch(
                            checked = row.allowed,
                            onCheckedChange = { next -> setCapability(row, next) },
                            contentDescription = label,
                        )
                    },
                    supportingContent = {
                        val permissionState = when {
                            row.capability in snapshot.pendingApproval -> R.string.ui107_mcp_permission_off
                            row.allowed && row.capability in snapshot.persistentlyAllowed -> R.string.ui107_mcp_permission_allowed
                            row.allowed -> R.string.ui107_mcp_permission_temporary
                            else -> R.string.ui107_mcp_permission_off
                        }
                        Text(stringResource(permissionState))
                    },
                    headlineContent = {
                        Text(
                            text = label,
                            color = if (sensitive) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    },
                )
            }
            if (snapshot.declared.isEmpty() && !snapshot.pythonRuntime && !snapshot.nodeRuntime) {
                content(key = "no_capabilities") {
                    Text(
                        text = stringResource(R.string.plugin_permission_none),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(
                            horizontal = MuseSpacing.lg,
                            vertical = MuseSpacing.md,
                        ),
                    )
                }
            }
        }

        DeniedCallsBlock(snapshot.blockedAttempts) { capability ->
            // 逃生口：不写进账本，进程结束即失效 —— 让老插件能跑，又不静默永久扩权。
            save {
                gateway.grant(
                    pluginId = pluginId,
                    capability = capability,
                    allowed = true,
                    declared = declaredCapabilities,
                    tier = PluginPermissionTier.SESSION,
                )
            }
        }

        if (pluginId.startsWith("toolpkg-")) ToolPkgMemoryManagement(pluginId)

        RecentCallsBlock(snapshot.recent)
    }
}

/** 被拒但插件确实在用的能力：给出"本次会话允许"的一次性出口。 */
@Composable
private fun DeniedCallsBlock(attempts: List<PluginCapabilityAudit.Event>, onAllowSession: (String) -> Unit) {
    if (attempts.isEmpty()) return
    Text(
        text = stringResource(R.string.plugin_permission_denied_title),
        style = MaterialTheme.typography.labelLargeStrong,
    )
    val context = LocalContext.current
    CardGroup {
        attempts.forEach { attempt ->
            content(key = "blocked_${attempt.capability}") {
                Column(
                    modifier = Modifier.padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Text(
                        PluginCapabilityCopy.text(context, attempt.capability),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "${timeText(attempt.timestamp)} · ${attempt.action}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextAction(
                        text = stringResource(R.string.plugin_permission_allow_session),
                        onClick = { onAllowSession(attempt.capability) },
                    )
                }
            }
        }
    }
}

/**
 * 最近调用记录（能力判定级，不是完整请求日志）。
 *
 * 这些行不进卡片：它们按时间追加、条数还会变，卡片分隔线在这里只会变成噪音，
 * 而且整块是只读流水账 —— 包成"可点的行"反而误导。
 */
@Composable
private fun RecentCallsBlock(events: List<PluginCapabilityAudit.Event>) {
    Text(
        text = stringResource(R.string.plugin_permission_recent_title),
        style = MaterialTheme.typography.labelLargeStrong,
    )
    if (events.isEmpty()) {
        Text(
            text = stringResource(R.string.plugin_permission_recent_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    events.forEach { event ->
        Text(
            text = stringResource(
                R.string.plugin_permission_recent_row,
                timeText(event.timestamp),
                event.action,
                if (event.allowed) "✓" else "✗",
            ),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = if (event.allowed) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.error
            },
        )
    }
}

/**
 * 插件行里的折叠入口：默认收起，避免把每个插件卡撑高；**有未批准的新能力时给一个圆点提示**。
 *
 * 网关在内部按 Context 取（进程内单例），是为了不往 `InstalledPluginRow` 加参数 ——
 * 那个函数被 detekt 基线按签名压着，改签名会让它的长方法/复杂度告警集体复活。
 */
@Composable
fun PluginPermissionDisclosure(
    pluginId: String,
    declaredCapabilities: List<String>,
    modifier: Modifier = Modifier,
    runtime: String = "js",
) {
    val context = LocalContext.current
    val gateway = remember(context) { PluginCapabilityLedgers.shared(context) }
    var expanded by remember(pluginId) { mutableStateOf(false) }
    val revision by gateway.changes.collectAsStateWithLifecycle()
    val pendingCount = remember(pluginId, declaredCapabilities, revision) {
        gateway.addedCapabilities(pluginId, declaredCapabilities).size
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = MuseSpacing.smTight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            Text(
                text = stringResource(R.string.plugin_permission_section_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (pendingCount > 0) {
                // 有待审能力：用状态圆点提醒，不新增长文案（也不依赖翻译宽度）
                StatusDot(color = MaterialTheme.statusColors.error)
            }
            Text(
                text = stringResource(
                    if (expanded) R.string.plugin_permission_collapse else R.string.common_expand,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (expanded) {
            PluginPermissionPanel(
                gateway = gateway,
                pluginId = pluginId,
                declaredCapabilities = declaredCapabilities,
                runtime = runtime,
            )
        }
    }
}

/** 面板一次渲染需要的账本快照。 */
internal data class PermissionSnapshot(
    val declared: List<CapabilityRow>,
    val pendingApproval: List<String>,
    val blockedAttempts: List<PluginCapabilityAudit.Event>,
    val recent: List<PluginCapabilityAudit.Event>,
    val pythonRuntime: Boolean = false,
    val pythonAllowed: Boolean = false,
    val nodeRuntime: Boolean = false,
    val persistentlyAllowed: Set<String> = emptySet(),
) {
    companion object {
        fun from(
            gateway: PluginCapabilityGateway,
            pluginId: String,
            declared: List<String>,
            runtime: String = "js",
            identity: String? = null,
        ): PermissionSnapshot {
            val granted = gateway.grantedCapabilities(pluginId, declared)
            val grants = gateway.permissionView(pluginId).grants
            val audit = gateway.recentFor(pluginId)
            val declaredNames = declared.map(::canonical).distinct() - PluginCapabilityGateway.RUNTIME_PYTHON
            return PermissionSnapshot(
                nodeRuntime = runtime.equals("node", ignoreCase = true),
                persistentlyAllowed = grants.filterValues { it.allowed }.keys,
                pythonRuntime = runtime.equals("python", ignoreCase = true),
                pythonAllowed = gateway.isApproved(pluginId, PluginCapabilityGateway.RUNTIME_PYTHON),
                declared = declaredNames.map {
                    val allowed = if (it in ToolPkgMemoryPolicy.capabilities) {
                        ToolPkgMemoryPolicy.isExplicit(gateway.permissionView(pluginId).grants[it], identity)
                    } else {
                        it in granted
                    }
                    CapabilityRow(it, allowed)
                },
                pendingApproval = gateway.addedCapabilities(pluginId, declared).sorted(),
                blockedAttempts = audit.filter { event ->
                    !event.allowed && canonical(event.capability) in declaredNames && canonical(event.capability) !in granted &&
                        canonical(event.capability) !in ToolPkgMemoryPolicy.capabilities
                }.distinctBy { it.capability }.takeLast(4).reversed(),
                recent = audit.takeLast(6).reversed(),
            )
        }

        private fun canonical(capability: String): String = PluginCapabilityGateway.CAPABILITY_ALIASES[capability] ?: capability
    }
}

internal data class CapabilityRow(val capability: String, val allowed: Boolean)

@Composable
private fun TextAction(text: String, onClick: () -> Unit) {
    MuseActionSheetRow(
        text = text,
        modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
        onClick = onClick,
    )
}

private fun timeText(millis: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(millis))
