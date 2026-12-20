package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.memory.ticker.MemoryConfig
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 记忆系统高级配置页：记忆空间、长期记忆开关、衰减/预算参数与上下文楼层限制。
 */
@Composable
fun MemorySettingsPage(onBack: () -> Unit, onOpenMemorySpace: () -> Unit = {}) {
    val settings: SettingsRepository = koinInject()
    val memoryConfig by settings.memoryConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val memoryEnabled by settings.memoryEnabledFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val persist = rememberSettingWrite()
    val experienceEnabled by settings.experienceEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val floorLimiterEnabled by settings.floorLimiterEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val floorLimit by settings.floorLimitFlow.collectAsStateWithLifecycle(initialValue = 16)
    val chatPreferences by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    // 执行前列明影响：原文保留、摘要/索引/整理停写、远端与备份不受影响。
    val pauseImpactText = stringResource(R.string.audit07_pause_impact_scope)

    val persisted = memoryConfig
    if (persisted == null) {
        SettingsSubPageScaffold(title = stringResource(R.string.settings_memory_page_title), onBack = onBack) {
            item(key = "memory_config_loading") { MuseLoadingState() }
        }
        return
    }
    val draft = rememberSettingsDraft(persisted, 400) { value ->
        val error = MemoryConfig.validate(value)
        if (error != null) MuseToast.show(error) else settings.saveMemoryConfig(value)
    }
    val localConfig = draft.value

    SettingsSubPageScaffold(title = stringResource(R.string.settings_memory_page_title), onBack = onBack) {
        item(key = "memory_system_group") {
            CardGroup(
                title = { Text(stringResource(R.string.settings_memory_system_section)) },
            ) {
                switchItem(
                    key = "memory_enable",
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.MemoryEnabled, ready = memoryEnabled != null),
                    title = stringResource(R.string.settings_assistant_memory_enable),
                    checked = memoryEnabled == true,
                    enabled = memoryEnabled != null,
                    subtitle = pauseImpactText,
                    onCheckedChange = { enabled -> persist { settings.saveMemoryEnabled(enabled) } },
                    leadingContent = {
                        Icon(
                            MuseIcons.atom,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                switchItem(
                    key = "memory_about_you_profile",
                    title = stringResource(R.string.settings_memory_about_you_title),
                    checked = chatPreferences?.aboutYouProfileEnabled == true,
                    enabled = chatPreferences != null,
                    onCheckedChange = { enabled ->
                        scope.launch {
                            settings.updateChatPreferences { prefs ->
                                prefs.copy(aboutYouProfileEnabled = enabled)
                            }
                        }
                    },
                    leadingContent = {
                        Icon(
                            MuseIcons.user,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                switchItem(
                    key = "memory_conv_recall",
                    title = stringResource(R.string.settings_memory_conversation_recall),
                    checked = localConfig.conversationRecallEnabled,
                    onCheckedChange = { enabled ->
                        draft.value = draft.value.copy(conversationRecallEnabled = enabled)
                    },
                    leadingContent = {
                        Icon(
                            MuseIcons.history,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                switchItem(
                    key = "memory_experience",
                    title = stringResource(R.string.settings_memory_experience_lib),
                    checked = experienceEnabled,
                    onCheckedChange = { v -> scope.launch { settings.saveExperienceEnabled(v) } },
                    leadingContent = {
                        Icon(
                            MuseIcons.server,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
            }
        }

        item(key = "memory_space_group") {
            CardGroup {
                navigationItem(
                    key = "memory_space_manage",
                    title = stringResource(R.string.memory_space_manage_title),
                    icon = MuseIcons.folder,
                    onClick = onOpenMemorySpace,
                )
            }
        }

        item(key = "ui106_graph_memory_retention") {
            CardGroup(title = { Text(stringResource(R.string.ui106_graph_retention)) }) {
                content(key = "memory_token_budget") {
                    SettingsSliderRow(
                        icon = MuseIcons.server,
                        iconContentDescription = stringResource(R.string.settings_memory_token_budget),
                        title = stringResource(R.string.settings_memory_token_budget),
                        value = localConfig.tokenBudget.toFloat(),
                        valueRange = 500f..6000f,
                        steps = 10,
                        valueText = "${localConfig.tokenBudget}",
                        onValueChange = { v ->
                            draft.value = draft.value.copy(tokenBudget = v.toInt())
                        },
                    )
                }
                content(key = "memory_decay_rate") {
                    SettingsSliderRow(
                        icon = MuseIcons.trendingDown,
                        iconContentDescription = stringResource(R.string.settings_memory_decay_rate),
                        title = stringResource(R.string.settings_memory_decay_rate_title),
                        value = localConfig.decayPerDay,
                        valueRange = 0.005f..0.06f,
                        steps = 10,
                        valueText = "%.3f".format(localConfig.decayPerDay),
                        onValueChange = { v ->
                            draft.value = draft.value.copy(decayPerDay = v)
                        },
                    )
                }
                content(key = "memory_hit_bonus") {
                    SettingsSliderRow(
                        icon = MuseIcons.bolt,
                        iconContentDescription = stringResource(R.string.settings_memory_hit_bonus),
                        title = stringResource(R.string.settings_memory_hit_bonus),
                        value = localConfig.hitBonus,
                        valueRange = 0f..15f,
                        steps = 14,
                        valueText = "%.1f".format(localConfig.hitBonus),
                        onValueChange = { v ->
                            draft.value = draft.value.copy(hitBonus = v)
                        },
                    )
                }
                content(key = "memory_compile_threshold") {
                    SettingsSliderRow(
                        icon = MuseIcons.arrowsVertical,
                        iconContentDescription = stringResource(R.string.settings_memory_compile_threshold),
                        title = stringResource(R.string.settings_memory_compile_threshold),
                        subtitle = stringResource(R.string.settings_memory_compile_threshold_subtitle, localConfig.baseImportance),
                        value = localConfig.compileThreshold,
                        valueRange = 1f..(localConfig.baseImportance - 0.5f),
                        steps = 17,
                        valueText = "%.1f".format(localConfig.compileThreshold),
                        onValueChange = { v ->
                            draft.value = draft.value.copy(compileThreshold = v)
                        },
                    )
                }
                content(key = "memory_forget_speed") {
                    SettingsSliderRow(
                        icon = MuseIcons.gauge,
                        iconContentDescription = stringResource(R.string.settings_memory_forget_speed),
                        title = stringResource(R.string.settings_memory_forget_speed),
                        value = localConfig.forgetSpeed,
                        valueRange = 0.5f..3f,
                        steps = 24,
                        valueText = "%.1fx".format(localConfig.forgetSpeed),
                        onValueChange = { v ->
                            draft.value = draft.value.copy(forgetSpeed = v)
                        },
                    )
                }
            }
        }

        item(key = "memory_context_window") {
            CardGroup(title = { Text(stringResource(R.string.settings_screen_group_context_window)) }) {
                switchItem(
                    key = "floor_limiter_toggle",
                    title = stringResource(R.string.settings_chat_floor_limiter),
                    checked = floorLimiterEnabled,
                    onCheckedChange = { v -> scope.launch { settings.saveFloorLimiterEnabled(v) } },
                    leadingContent = {
                        Icon(
                            MuseIcons.arrowsVertical,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                if (floorLimiterEnabled) {
                    val floorOptions = listOf(
                        stringResource(R.string.settings_chat_floor_count, 8),
                        stringResource(R.string.settings_chat_floor_count, 16),
                        stringResource(R.string.settings_chat_floor_count, 32),
                    )
                    val floorIndex = when (floorLimit) {
                        8 -> 0
                        32 -> 2
                        else -> 1
                    }
                    content(key = "floor_limiter_count") {
                        SettingsSegmentedRow(
                            icon = MuseIcons.arrowsVertical,
                            title = stringResource(R.string.settings_chat_floor_keep),
                            options = floorOptions,
                            selectedIndex = floorIndex,
                            onSelectedChange = { idx ->
                                val limit = when (idx) {
                                    0 -> 8
                                    2 -> 32
                                    else -> 16
                                }
                                scope.launch { settings.saveFloorLimit(limit) }
                            },
                        )
                    }
                }
            }
        }
        item(key = "ui106_graph_memory_defaults") {
            CardGroup {
                actionItem(
                    key = "memory_restore_default",
                    title = stringResource(R.string.settings_memory_restore_default),
                    onClick = {
                        draft.value = MemoryConfig()
                    },
                )
            }
        }
    }
}
