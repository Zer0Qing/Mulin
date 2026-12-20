package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.ProxyConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.feature.FeatureFlags
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.koin.compose.koinInject

/** 分类页里每一行条目的测试标签与语义锚点。 */
internal const val SETTINGS_ENTRY_ROW_TAG: String = "settings-entry-row"

/** 已解析好文案的条目行（CardGroup 的 DSL 不在组合上下文里，字符串必须先算好）。 */
private data class ResolvedEntryRow(
    val entry: SettingsEntrySpec,
    val title: String,
    val subtitle: String?,
)

/** 开关条目的当前值与写回回调。 */
data class SettingsToggleUiState(
    val checked: Boolean,
    val enabled: Boolean = true,
    val feedback: Int? = null,
    val onCheckedChange: (Boolean) -> Unit,
)

/**
 * 分类页路由入口：把仓库里的实时状态接到纯渲染的 [SettingsGroupScreen] 上。
 *
 * 代理条目的说明与 PII 开关的值都来自设置仓库，这两件事留在这里做；
 * 分类页本身只认声明清单 + 已解析好的字符串，方便脱离 DI 渲染与断言。
 */
@Composable
fun SettingsGroupPage(
    kind: SettingsGroupKind,
    onBack: () -> Unit,
    onNavigate: (Any) -> Unit,
    onOpenExecutionDetails: () -> Unit,
    /** 搜索命中开关类条目时带来的行 id:进组后定位到它并短暂高亮。 */
    focusEntry: String? = null,
    fromDirectory: Boolean = false,
    directoryKey: String = kind.name,
) {
    val settings: SettingsRepository = koinInject()
    val piiWrite = rememberVerifiedSettingWrite()
    val actionHost = rememberSettingsActionHost()
    val piiGuardEnabled by settings.piiGuardEnabledFlow.collectAsStateWithLifecycle(initialValue = null)
    val proxyConfig by settings.proxyConfigFlow.collectAsStateWithLifecycle(initialValue = ProxyConfig())

    val proxyDisabled = stringResource(R.string.proxy_disabled)
    val proxySummary = when {
        !proxyConfig.enabled -> proxyDisabled
        proxyConfig.host.isBlank() || proxyConfig.port <= 0 -> proxyDisabled
        else -> "${proxyConfig.type} ${proxyConfig.host}:${proxyConfig.port}"
    }

    val summaries = mutableMapOf(
        SettingsEntryId.PROXY to proxySummary,
        SettingsEntryId.CONNECTOR to stringResource(R.string.connector_page_title),
        SettingsEntryId.BOT_EXECUTION_DETAILS to stringResource(R.string.settings_nav_execution_scope),
    )
    piiWrite.message?.let { summaries[SettingsEntryId.PII_GUARD] = stringResource(it) }
    if (fromDirectory && kind == SettingsGroupKind.DEVELOPER) {
        val experiments by settings.experimentsFlow.collectAsStateWithLifecycle(initialValue = null)
        experiments?.let { config ->
            summaries[SettingsEntryId.EXPERIMENTS] = stringResource(
                R.string.ui106_settings_enabled_count,
                ui106EnabledExperimentCount(config),
            )
        }
    }

    SettingsGroupScreen(
        kind = kind,
        fromDirectory = fromDirectory,
        directoryKey = directoryKey,
        focusEntryId = focusEntry,
        onBack = onBack,
        onNavigate = { target ->
            if (kind == SettingsGroupKind.DEVELOPER && target == io.zer0.muse.ui.navigation.SettingsAgentRoute) {
                onOpenExecutionDetails()
            } else {
                onNavigate(target)
            }
        },
        onAction = actionHost.run,
        busyAction = actionHost.busyAction,
        subtitles = summaries,
        toggleState = { key ->
            when (key) {
                SettingsToggleKey.PII_GUARD -> SettingsToggleUiState(
                    checked = piiGuardEnabled == true,
                    enabled = piiGuardEnabled != null && !piiWrite.pending,
                    feedback = piiWrite.message,
                ) { value ->
                    piiWrite.submit(value, write = { settings.savePiiGuardEnabled(value) }) {
                        settings.piiGuardEnabledFlow.first()
                    }
                }
            }
        },
    )
}

/**
 * 一级分类页：顶栏（返回 + 分类名）+ 该分类的条目卡片。
 *
 * 条目全部来自 [SettingsCatalog]，这里只负责把声明翻译成行：能点进去的给箭头，
 * 开关条目给开关，页内动作给动作行（执行中显示进度圈）。
 */
@Composable
fun SettingsGroupScreen(
    kind: SettingsGroupKind,
    onBack: () -> Unit,
    focusEntryId: String? = null,
    onNavigate: (Any) -> Unit,
    onAction: (SettingsActionId) -> Unit = {},
    busyAction: SettingsActionId? = null,
    subtitles: Map<SettingsEntryId, String> = emptyMap(),
    toggleState: (SettingsToggleKey) -> SettingsToggleUiState = { SettingsToggleUiState(false) {} },
    fromDirectory: Boolean = false,
    directoryKey: String = kind.name,
) {
    val row = if (fromDirectory) SettingsDirectory.resolve(directoryKey) else null
    val source = if (row != null) SettingsDirectory.sections(row) else SettingsCatalog.browseSections(kind)
    val sections = source
        .map { section -> section.copy(entries = section.entries.filter { it.isAvailable() }) }
        .filter { it.entries.isNotEmpty() }
    val sectionIndex = sections.indexOfFirst { section ->
        section.entries.any { entry -> entry.id.name == focusEntryId }
    }
    var focusDelivered by rememberSaveable(focusEntryId, kind) { mutableStateOf(false) }
    val title = row?.titleRes ?: SettingsDirectory.title(kind)
    SettingsSubPageScaffold(
        title = stringResource(title),
        onBack = onBack,
        focusItemIndex = sectionIndex.takeIf { it >= 0 && !focusDelivered },
    ) {
        sections.forEachIndexed { index, section ->
            item(key = "settings_section_${kind.name}_${index}_${section.labelRes ?: 0}") {
                SettingsEntryCard(
                    label = section.labelRes?.let { stringResource(it) },
                    entries = section.entries,
                    onNavigate = onNavigate,
                    onAction = onAction,
                    busyAction = busyAction,
                    subtitles = subtitles,
                    toggleState = toggleState,
                    focusEntryId = focusEntryId,
                    requestInitialFocus = { !focusDelivered },
                    onFocusDelivered = { focusDelivered = true },
                )
            }
        }
    }
}

/** 分类页展示条件：编译期闸门开着，且这个入口没有被标为暂不展示。 */
internal fun SettingsEntrySpec.isAvailable(): Boolean = browseVisible && (id != SettingsEntryId.MINIPHONE || FeatureFlags.MINI_PHONE)

@Composable
private fun SettingsEntryCard(
    label: String?,
    entries: List<SettingsEntrySpec>,
    onNavigate: (Any) -> Unit,
    onAction: (SettingsActionId) -> Unit,
    busyAction: SettingsActionId?,
    subtitles: Map<SettingsEntryId, String>,
    toggleState: (SettingsToggleKey) -> SettingsToggleUiState,
    focusEntryId: String? = null,
    requestInitialFocus: () -> Boolean,
    onFocusDelivered: () -> Unit,
) {
    // CardGroup 的内容块是普通 DSL，不是组合上下文：标题/说明先在这里解析成字符串。
    val rows = entries.map { entry ->
        ResolvedEntryRow(
            entry = entry,
            title = stringResource(SettingsDirectory.title(entry.id)),
            subtitle = subtitles[entry.id],
        )
    }
    // 高亮只在"这次带着搜索命中进来"的那段时间里存在,之后回到常态:
    // 不做常显选中态,否则分类页会多出一套与开关本身无关的视觉状态。
    val target = rows.firstOrNull { it.entry.id.name == focusEntryId }
    val focus = remember { FocusRequester() }
    val position = remember { BringIntoViewRequester() }
    val input = LocalInputModeManager.current
    var flashFocused by remember(focusEntryId) { mutableStateOf(false) }
    val targetToggle = target?.entry?.action as? SettingsEntryAction.Toggle
    val ready = targetToggle == null || toggleState(targetToggle.key).enabled
    val moved = LocalSearchViewport.current.movedByUser
    LaunchedEffect(target?.entry?.id, ready, moved) {
        if (moved) flashFocused = false
        if (moved || !ready || target == null || !requestInitialFocus()) return@LaunchedEffect
        withFrameNanos { }
        position.bringIntoView()
        if (input.inputMode == InputMode.Keyboard) focus.requestFocus()
        onFocusDelivered()
        flashFocused = true
        delay(UI106_FOCUS_HIGHLIGHT_MS)
        flashFocused = false
    }
    CardGroup(
        modifier = Modifier.fillMaxWidth(),
        title = label?.let { title -> { Text(title) } },
    ) {
        rows.forEach { row ->
            val entry = row.entry
            val rowModifier = Modifier.testTag(SETTINGS_ENTRY_ROW_TAG).then(
                if (row == target) {
                    Modifier.bringIntoViewRequester(position).focusRequester(focus)
                        .then(if (flashFocused) Modifier.settingsSearchReadOnArrival() else Modifier)
                        .ui106SearchHighlight(flashFocused)
                } else {
                    Modifier
                },
            )
            when (val action = entry.action) {
                is SettingsEntryAction.Navigate -> navigationItem(
                    key = entry.id,
                    title = row.title,
                    subtitle = row.subtitle,
                    icon = entry.icon,
                    modifier = rowModifier,
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    onClick = { onNavigate(action.route) },
                )
                is SettingsEntryAction.Toggle -> {
                    val state = toggleState(action.key)
                    switchItem(
                        key = entry.id,
                        title = row.title,
                        subtitle = row.subtitle,
                        icon = entry.icon,
                        modifier = rowModifier.settingFailure(state.feedback),
                        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                        checked = state.checked,
                        enabled = state.enabled,
                        onCheckedChange = state.onCheckedChange,
                    )
                    if (entry.id == SettingsEntryId.PII_GUARD) {
                        continuation(key = "pii_scope") {
                            Text(
                                text = stringResource(R.string.ux89_settings_pii_scope),
                                modifier = Modifier.padding(MusePaddings.cardInner),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                is SettingsEntryAction.Action -> actionItem(
                    key = entry.id,
                    title = row.title,
                    icon = entry.icon,
                    modifier = rowModifier,
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    loading = action.id == busyAction,
                    onClick = { onAction(action.id) },
                )
            }
        }
    }
}
