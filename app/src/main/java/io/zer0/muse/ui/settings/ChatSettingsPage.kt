package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.SpeechGuideStore
import io.zer0.muse.data.assistant.SpeechGuideStyle
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.BubbleSkinStore
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.PluginSkinSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal enum class ChatSettingsSection(val key: String) {
    Messages("chat_message_display"),
    Input("chat_interaction"),
    Replies("chat_replies"),
    Tools("chat_tools"),
    Resources("chat_resources"),
    Performance("chat_performance"),
}

private typealias UpdateChatPreferences = ((ChatPreferences) -> ChatPreferences) -> Unit

/** Scope and dependency notes can wrap to the full card width, even at large font scales. */
private fun CardGroupScope.chatNote(key: String, text: String) {
    continuation(key = key) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.xs),
        )
    }
}

// Load the section values before the first list measurement. A temporary spinner
// in place of a tall card would clamp the saved scroll offset on return.
private data class ChatControlValues(
    val pasteAsFileThreshold: Int,
    val pasteAsFileEnabled: Boolean,
    val notificationPolicy: String,
    val toolLoopMaxRounds: Int,
    val permissionMode: SessionPermissionMode,
    val tokenEstimateEnabled: Boolean,
    val cacheSize: Int,
)

@Composable
private fun SettingsLoadAttempt.chatControlValues(settings: SettingsRepository): ChatControlValues? {
    val pasteAsFileThreshold = observe(settings.pasteAsFileThresholdFlow)
    val pasteAsFileEnabled = observe(settings.pasteAsFileEnabledFlow)
    val notificationPolicy = observe(settings.notificationPolicyFlow)
    val toolLoopMaxRounds = observe(settings.toolLoopMaxRoundsFlow)
    val permissionMode = observe(settings.defaultSessionPermissionModeFlow)
    val tokenEstimateEnabled = observe(settings.tokenEstimateEnabledFlow)
    val cacheSize = observe(settings.sessionCacheSizeFlow)
    return ChatControlValues(
        pasteAsFileThreshold = pasteAsFileThreshold ?: return null,
        pasteAsFileEnabled = pasteAsFileEnabled ?: return null,
        notificationPolicy = notificationPolicy ?: return null,
        toolLoopMaxRounds = toolLoopMaxRounds ?: return null,
        permissionMode = permissionMode ?: return null,
        tokenEstimateEnabled = tokenEstimateEnabled ?: return null,
        cacheSize = cacheSize ?: return null,
    )
}

@Composable
fun ChatSettingsPage(
    onBack: () -> Unit,
    onOpenQuickActions: () -> Unit = {},
    onOpenToolsSettings: () -> Unit = {},
    onOpenSessionTerms: (() -> Unit)? = null,
    onOpenStickers: (() -> Unit)? = null,
    onOpenChatAppearance: (() -> Unit)? = null,
    onOpenShareTemplate: (() -> Unit)? = null,
) {
    val settings: SettingsRepository = koinInject()
    val load = rememberSettingsLoad()
    val prefs = load.observe(settings.chatPreferencesFlow)
    val scope = rememberCoroutineScope()
    val enterWrite = rememberVerifiedSettingWrite()
    val updateModelName = rememberReplyModelNameUpdate { visible ->
        settings.updateChatPreferences { it.copy(showModelName = visible) }
    }
    var choosingGlobalReasoning by rememberSaveable { mutableStateOf(false) }

    fun update(block: (ChatPreferences) -> ChatPreferences) {
        // 在写入事务内更新单项，保留其他入口并发写入的偏好。
        scope.launch { settings.updateChatPreferences(block) }
    }

    val customTitlePrompt = load.observe(remember(settings) { settings.customTitlePromptFlow.map { it.orEmpty() } })
    var showTitlePromptDialog by rememberSaveable { mutableStateOf(false) }
    var titlePromptDraft by rememberSaveable { mutableStateOf("") }
    val title = stringResource(R.string.settings_paper_chat)
    val controls = load.chatControlValues(settings)
    if (load.failed || prefs == null || controls == null || customTitlePrompt == null) {
        SettingsSubPageScaffold(title = title, onBack = onBack) {
            item { load.Pending(stringResource(R.string.settings_chat_loading_failed)) }
        }
        return
    }
    if (choosingGlobalReasoning && prefs.forceReasoning) {
        io.zer0.muse.ui.common.feedback.MuseDialog(
            onDismissRequest = { choosingGlobalReasoning = false },
            title = stringResource(R.string.thinking_global_level),
            content = {
                androidx.compose.foundation.layout.Column {
                    io.zer0.muse.ui.common.chat.visibleReasoningLevels.forEach { level ->
                        io.zer0.muse.ui.common.chat.ReasoningLevelRow(
                            stringResource(io.zer0.muse.ui.assistant.reasoningLevelLabelRes(level)),
                            selected = prefs.forceReasoningLevel == level,
                        ) {
                            update { it.copy(forceReasoningLevel = level) }
                            choosingGlobalReasoning = false
                        }
                    }
                }
            },
            confirmText = stringResource(R.string.common_close),
            onConfirm = { choosingGlobalReasoning = false },
        )
    }
    SettingsSubPageScaffold(
        title = title,
        onBack = onBack,
    ) {
        ChatSettingsSection.entries.forEach { section ->
            item(key = section.key) {
                when (section) {
                    ChatSettingsSection.Messages -> ChatMessageSettings(prefs, ::update, updateModelName, onOpenChatAppearance) {
                        val context = LocalContext.current
                        val pluginSkinSource: PluginSkinSource = koinInject()
                        val skinStore = remember(context, pluginSkinSource) { BubbleSkinStore(context, pluginSkinSource) }
                        val skin by skinStore.selectedSkinFlow.collectAsStateWithLifecycle(initialValue = null)
                        SettingsModelNamePreview(prefs = prefs, assistantChat = false, skin = skin)
                    }
                    ChatSettingsSection.Input -> ChatInputSettings(settings, prefs, controls, ::update, scope, enterWrite, onOpenQuickActions)
                    ChatSettingsSection.Replies -> ChatReplySettings(
                        settings, prefs, ::update, scope, customTitlePrompt,
                        onChooseReasoning = { choosingGlobalReasoning = true },
                        onEditTitle = {
                            titlePromptDraft = customTitlePrompt.orEmpty()
                            showTitlePromptDialog = true
                        },
                    )
                    ChatSettingsSection.Tools -> ChatToolSettings(settings, prefs, controls, ::update, scope, onOpenToolsSettings)
                    ChatSettingsSection.Resources -> ChatResourceSettings(onOpenStickers, onOpenShareTemplate, onOpenSessionTerms)
                    ChatSettingsSection.Performance -> ChatPerformanceSettings(settings, prefs, controls, ::update, scope)
                }
            }
        }
    }

    if (showTitlePromptDialog) {
        MuseDialog(
            onDismissRequest = { showTitlePromptDialog = false },
            title = stringResource(R.string.settings_chat_custom_title_prompt),
            content = {
                MuseTextField(
                    value = titlePromptDraft,
                    onValueChange = { titlePromptDraft = it },
                    label = { Text(stringResource(R.string.settings_chat_custom_title_prompt_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmText = stringResource(R.string.common_save),
            onConfirm = {
                scope.launch { settings.saveCustomTitlePrompt(titlePromptDraft.trim().takeIf { it.isNotBlank() }) }
                showTitlePromptDialog = false
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showTitlePromptDialog = false },
        )
    }
}

@Composable
private fun ChatMessageSettings(
    prefs: ChatPreferences,
    update: UpdateChatPreferences,
    updateModelName: (Boolean) -> Unit,
    onOpenChatAppearance: (() -> Unit)?,
    modelPreview: @Composable () -> Unit,
) {
    val processHint = if (prefs.showProcess) null else stringResource(R.string.settings141_chat_saved_process)
    Column(verticalArrangement = Arrangement.spacedBy(MuseSettingsSizes.groupGap)) {
        CardGroup(title = { Text(stringResource(R.string.settings_chat_message_display)) }) {
            switchItem(
                key = "classic_conversation_header",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.ClassicConversationHeader),
                title = stringResource(R.string.settings_chat_classic_conversation_header),
                checked = prefs.useClassicConversationHeader,
                onCheckedChange = { enabled -> update { it.copy(useClassicConversationHeader = enabled) } },
                icon = MuseIcons.chat,
            )
            chatNote("classic_conversation_header_hint", stringResource(R.string.settings_chat_classic_conversation_header_desc))
            content(key = "assistant_bubble_presentation") {
                SettingsSegmentedRow(
                    title = stringResource(R.string.ui106_conversation_assistant_style),
                    options = listOf(
                        stringResource(R.string.ui106_conversation_bubble),
                        stringResource(R.string.settings_bubble_radius_bubbleless),
                    ),
                    selectedIndex = if (prefs.assistantBubbleless) 1 else 0,
                    onSelectedChange = { selected ->
                        update { it.copy(assistantBubbleless = selected == 1) }
                    },
                )
            }
            switchItem(
                key = "assistant_reply_bubbles",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_assistant_reply_bubbles),
                checked = prefs.showAssistantReplyBubbles,
                onCheckedChange = { enabled -> update { it.copy(showAssistantReplyBubbles = enabled) } },
            )
            chatNote(
                "assistant_bubbles_hint",
                stringResource(if (prefs.assistantBubbleless) R.string.settings141_chat_no_radius else R.string.settings141_chat_split_hint),
            )
            onOpenChatAppearance?.let { open ->
                navigationItem(
                    key = "chat_appearance_entry",
                    title = stringResource(R.string.settings_directory_chat_style),
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    icon = MuseIcons.palette,
                    onClick = open,
                )
            }
            switchItem(
                key = "show_assistant_name",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_show_assistant_name),
                checked = prefs.showAssistantName,
                onCheckedChange = { v -> update { it.copy(showAssistantName = v) } },
                icon = MuseIcons.user,
            )
            switchItem(
                key = "show_user_name",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_show_user_name),
                checked = prefs.showUserName,
                onCheckedChange = { v -> update { it.copy(showUserName = v) } },
                icon = MuseIcons.user,
            )
            switchItem(
                key = "show_timestamp",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Timestamp),
                title = stringResource(R.string.settings_chat_show_timestamp),
                checked = prefs.showTimestamp,
                onCheckedChange = { v -> update { it.copy(showTimestamp = v) } },
                icon = MuseIcons.calendarTime,
            )
            switchItem(
                key = "use_24h",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.TimeFormat),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_24h),
                checked = prefs.use24Hour,
                onCheckedChange = { v -> update { it.copy(use24Hour = v) } },
                icon = MuseIcons.calendarTime,
            )
            switchItem(
                key = "show_mood",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings141_chat_mood),
                checked = prefs.showMoodBlock,
                onCheckedChange = { v -> update { it.copy(showMoodBlock = v) } },
                icon = MuseIcons.moodSmile,
            )
            switchItem(
                key = "expand_mood",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings141_chat_expand_mood),
                checked = prefs.moodExpandedByDefault,
                onCheckedChange = { v -> update { it.copy(moodExpandedByDefault = v) } },
                icon = MuseIcons.expand,
            )
            switchItem(
                key = "show_process",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Process),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.chat_show_process),
                checked = prefs.showProcess,
                onCheckedChange = { visible -> update { it.copy(showProcess = visible) } },
            )
            chatNote("show_process_hint", stringResource(R.string.settings141_chat_process_scope))
            switchItem(
                key = "show_reasoning",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Thinking),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_show_reasoning),
                subtitle = processHint,
                checked = prefs.showReasoning,
                onCheckedChange = { v -> update { it.copy(showReasoning = v) } },
                icon = MuseIcons.brain,
            )
            switchItem(
                key = "expand_reasoning",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Expansion),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_reasoning_expand),
                checked = prefs.reasoningExpandedByDefault,
                onCheckedChange = { v -> update { it.copy(reasoningExpandedByDefault = v) } },
                icon = MuseIcons.expand,
            )
            switchItem(
                key = "show_tool_calls",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.ToolSteps),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_show_tool_calls),
                checked = prefs.showToolCallDetails,
                onCheckedChange = { v -> update { it.copy(showToolCallDetails = v) } },
                icon = MuseIcons.eye,
            )
            chatNote(
                "tool_visibility",
                stringResource(if (prefs.showProcess) R.string.settings141_chat_tool_display else R.string.settings141_chat_tool_display_quiet),
            )
            replyProcessLayoutSetting(
                checked = prefs.combineThinkingAndOperations,
                onCheckedChange = { enabled -> update { it.copy(combineThinkingAndOperations = enabled) } },
            )
            switchItem(
                key = "show_process_results",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.ProcessResults),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings141_chat_process_results),
                subtitle = listOfNotNull(
                    processHint ?: if (!prefs.showToolCallDetails) stringResource(R.string.settings141_chat_saved_tools) else null,
                    stringResource(R.string.settings_chat_show_process_results_subtitle),
                ).joinToString("\n"),
                checked = prefs.showProcessResults,
                onCheckedChange = { v -> update { it.copy(showProcessResults = v) } },
                icon = MuseIcons.fileText,
            )
            switchItem(
                key = "show_reflection",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_show_reflection),
                checked = prefs.showReflectionBlock,
                onCheckedChange = { v -> update { it.copy(showReflectionBlock = v) } },
                icon = MuseIcons.reflect,
            )
            switchItem(
                key = "expand_reflection",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_reflection_expand),
                checked = prefs.reflectionExpandedByDefault,
                onCheckedChange = { v -> update { it.copy(reflectionExpandedByDefault = v) } },
                icon = MuseIcons.expand,
            )
            if (!prefs.showReflectionBlock || !prefs.showProcess) {
                chatNote("reflection_state", processHint ?: stringResource(R.string.settings141_chat_saved_reflection))
            }
            switchItem(
                key = "show_model",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.ChatModel),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_show_model),
                subtitle = processHint,
                checked = prefs.showModelName,
                onCheckedChange = updateModelName,
                icon = MuseIcons.switch,
            )
            continuation(key = "show_model_preview") { modelPreview() }
            switchItem(
                key = "show_reasoning_receipt",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.chat_show_reasoning_receipt),
                subtitle = processHint,
                checked = prefs.showReasoningReceipt,
                onCheckedChange = { visible -> update { it.copy(showReasoningReceipt = visible) } },
            )
        }
        CardGroup(footer = { Text(stringResource(R.string.settings141_chat_group_hint)) }) {
            switchItem(
                key = "group_show_mood",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_group_show_mood),
                checked = prefs.groupShowMoodBlock,
                onCheckedChange = { v -> update { it.copy(groupShowMoodBlock = v) } },
                icon = MuseIcons.moodSmile,
            )
            switchItem(
                key = "group_show_reasoning",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.GroupThinking),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_group_show_reasoning),
                checked = prefs.groupShowReasoning,
                onCheckedChange = { v -> update { it.copy(groupShowReasoning = v) } },
                icon = MuseIcons.brain,
            )
        }
    }
}

@Composable
private fun ChatInputSettings(
    settings: SettingsRepository,
    prefs: ChatPreferences,
    controls: ChatControlValues,
    update: UpdateChatPreferences,
    scope: CoroutineScope,
    enterWrite: VerifiedSettingWrite,
    onOpenQuickActions: () -> Unit,
) {
    val pasteAsFileThreshold = controls.pasteAsFileThreshold
    val pasteAsFileEnabled = controls.pasteAsFileEnabled
    val notificationPolicy = controls.notificationPolicy
    CardGroup(title = { Text(stringResource(R.string.settings141_chat_input)) }) {
        switchItem(
            key = "enter_send",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.EnterSend),
            title = stringResource(R.string.settings_chat_enter_send),
            checked = prefs.enterToSend,
            enabled = !enterWrite.pending,
            onCheckedChange = { value ->
                enterWrite.submit(value, write = {
                    settings.updateChatPreferences { it.copy(enterToSend = value) }
                }) {
                    settings.chatPreferencesFlow.first().enterToSend
                }
            },
            icon = MuseIcons.handFinger,
        )
        enterWrite.message?.let { message ->
            continuation(key = "enter_send_status") {
                Text(
                    text = stringResource(message),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.settingFailure(message).padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.xs),
                )
            }
        }
        switchItem(
            key = "show_expand_btn",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_expand_button),
            checked = prefs.showExpandButton,
            onCheckedChange = { v -> update { it.copy(showExpandButton = v) } },
            icon = MuseIcons.expand,
        )
        switchItem(
            key = "paste_as_file",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_paste_as_file),
            checked = pasteAsFileEnabled,
            onCheckedChange = { v -> scope.launch { settings.savePasteAsFileEnabled(v) } },
            icon = MuseIcons.clipboard,
        )
        if (pasteAsFileEnabled) {
            val thresholds = listOf(1000, 2000, 5000, pasteAsFileThreshold).distinct().sorted()
            val selectedIndex = thresholds.indexOf(pasteAsFileThreshold)
            chatNote("paste_boundary", stringResource(R.string.settings_chat_paste_prompt_boundary))
            content(key = "paste_threshold") {
                SettingsSegmentedRow(
                    icon = MuseIcons.clipboard,
                    title = stringResource(R.string.settings_chat_paste_as_file_threshold),
                    options = thresholds.map { pluralStringResource(R.plurals.settings_chat_paste_prompt_characters, it, it) },
                    selectedIndex = selectedIndex,
                    onSelectedChange = { index ->
                        scope.launch { settings.savePasteAsFileThreshold(thresholds[index]) }
                    },
                )
            }
        }
        switchItem(
            key = "composer_send_disclosure_visible",
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.SendNotice),
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_show_composer_send_disclosure),
            checked = prefs.showComposerSendDisclosure,
            onCheckedChange = { visible -> update { it.copy(showComposerSendDisclosure = visible) } },
        )
        chatNote("composer_send_disclosure_visible_hint", stringResource(R.string.settings141_chat_disclosure_hint))
        switchItem(
            key = "auto_scroll",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.AutoScroll),
            title = stringResource(R.string.settings_chat_auto_scroll),
            checked = prefs.autoScrollToBottom,
            onCheckedChange = { v -> update { it.copy(autoScrollToBottom = v) } },
            icon = MuseIcons.arrowRight,
        )
        switchItem(
            key = "volume_scroll",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_volume_scroll),
            checked = prefs.volumeKeyScroll,
            onCheckedChange = { v -> update { it.copy(volumeKeyScroll = v) } },
            icon = MuseIcons.volume,
        )
        switchItem(
            key = "haptic",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Haptic),
            title = stringResource(R.string.settings_chat_haptic),
            checked = prefs.hapticFeedback,
            onCheckedChange = { v -> update { it.copy(hapticFeedback = v) } },
            icon = MuseIcons.bolt,
        )
        switchItem(
            key = "predictive_back",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.PredictiveBack),
            title = stringResource(R.string.settings_chat_predictive_back),
            checked = prefs.predictiveBackEnabled,
            onCheckedChange = { v -> update { it.copy(predictiveBackEnabled = v) } },
            icon = MuseIcons.handFinger,
        )
        navigationItem(
            key = "quick_actions_entry",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.QuickActions),
            title = stringResource(R.string.settings_chat_quick_customize),
            icon = MuseIcons.copy,
            onClick = onOpenQuickActions,
        )
        switchItem(
            key = "message_quick_actions_visible",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_show_quick_actions),
            checked = prefs.showMessageQuickActions,
            onCheckedChange = { visible -> update { it.copy(showMessageQuickActions = visible) } },
        )
        content(key = "notification_policy") {
            Box(Modifier.settingsSearchTarget(SettingsSearchFocus.ReplyNotification)) {
                NotificationPolicyRow(
                    current = notificationPolicy,
                    onChange = { v -> scope.launch { settings.saveNotificationPolicy(v) } },
                )
            }
        }
    }
}

@Composable
private fun ChatReplySettings(
    settings: SettingsRepository,
    prefs: ChatPreferences,
    update: UpdateChatPreferences,
    scope: CoroutineScope,
    customTitlePrompt: String?,
    onChooseReasoning: () -> Unit,
    onEditTitle: () -> Unit,
) {
    val temperature = rememberSettingsDraft(prefs.globalTemperature, 400) { value ->
        settings.updateChatPreferences { it.copy(globalTemperature = value) }
    }
    val temperatureDraft = temperature.value
    val styleOptions =
        listOf(
            stringResource(R.string.settings_chat_style_concise),
            stringResource(R.string.settings_chat_style_balanced),
            stringResource(R.string.settings_chat_style_detailed),
        )
    val selectedStyleIndex =
        when (prefs.responseStyle) {
            "concise" -> 0
            "detailed" -> 2
            else -> 1
        }
    val toneOptions =
        listOf(
            stringResource(R.string.settings_chat_tone_neutral),
            stringResource(R.string.settings_chat_tone_friendly),
            stringResource(R.string.settings_chat_tone_formal),
            stringResource(R.string.settings_chat_tone_humorous),
        )
    val selectedToneIndex =
        when (prefs.responseTone) {
            "neutral" -> 0
            "friendly" -> 1
            "formal" -> 2
            "humorous" -> 3
            else -> 0
        }
    val context = LocalContext.current
    val guide = remember(context) { SpeechGuideStore.of(context) }
    val style by guide.snapshot.collectAsStateWithLifecycle()
    val findLevel = !prefs.forceReasoning && LocalSettingsSearchFocus.current == SettingsSearchFocus.ReasoningLevel
    val titlePromptSubtitle = customTitlePrompt?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.settings_chat_custom_title_prompt_default)
    CardGroup(title = { Text(stringResource(R.string.settings141_chat_replies)) }) {
        switchItem(
            key = "reply_user_lang",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_reply_language),
            checked = prefs.replyInUserLanguageEnabled,
            onCheckedChange = { v -> update { it.copy(replyInUserLanguageEnabled = v) } },
            icon = MuseIcons.languages,
        )
        content(key = "global_temp") {
            SettingsSliderRow(
                icon = MuseIcons.temperature,
                title = stringResource(R.string.settings_chat_randomness),
                value = temperatureDraft,
                valueRange = 0f..2f,
                steps = 19,
                valueText = "%.1f".format(temperatureDraft),
                onValueChange = { temperature.value = it },
            )
        }
        chatNote("temperature_state", stringResource(temperatureHint(temperatureDraft)))
        content(key = "response_style") {
            SettingsSegmentedRow(
                icon = MuseIcons.typography,
                title = stringResource(R.string.settings141_chat_detail),
                options = styleOptions,
                selectedIndex = selectedStyleIndex,
                onSelectedChange = { idx ->
                    val value = when (idx) {
                        0 -> "concise"
                        2 -> "detailed"
                        else -> "balanced"
                    }
                    update { it.copy(responseStyle = value) }
                },
            )
        }
        content(key = "response_tone") {
            SettingsSegmentedRow(
                icon = MuseIcons.switch,
                title = stringResource(R.string.settings_chat_tone),
                options = toneOptions,
                selectedIndex = selectedToneIndex,
                onSelectedChange = { idx ->
                    val value = when (idx) {
                        0 -> "neutral"
                        1 -> "friendly"
                        2 -> "formal"
                        3 -> "humorous"
                        else -> "neutral"
                    }
                    update { it.copy(responseTone = value) }
                },
            )
        }
        switchItem(
            key = "speech_guide_enabled",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.speech_guide_section),
            checked = style == SpeechGuideStyle.CONVERSATIONAL,
            onCheckedChange = { enabled ->
                scope.launch {
                    guide.set(if (enabled) SpeechGuideStyle.CONVERSATIONAL else SpeechGuideStyle.OFF)
                        .onError { _, _ ->
                            MuseToast.show(context.getString(R.string.output_setting_save_failed), 2500)
                        }
                }
            },
        )
        switchItem(
            key = "stream_resp",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Streaming, requestKeyboardFocus = true),
            title = stringResource(R.string.settings_chat_streaming),
            checked = prefs.streamResponse,
            onCheckedChange = { v -> update { it.copy(streamResponse = v) } },
            icon = MuseIcons.chat,
        )
        switchItem(
            key = "fast_reply",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.FastReply, requestKeyboardFocus = true),
            title = stringResource(R.string.settings_chat_fast_reply),
            checked = prefs.fastReplyMode,
            onCheckedChange = { v -> update { it.copy(fastReplyMode = v) } },
            icon = MuseIcons.arrowRight,
        )
        switchItem(
            key = "force_reasoning",
            modifier = Modifier.settingsSearchTarget(
                if (findLevel) SettingsSearchFocus.ReasoningLevel else SettingsSearchFocus.ForceReasoning,
            ),
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_force_reasoning),
            subtitle = stringResource(
                if (findLevel) R.string.settings141_chat_level_hint else R.string.settings141_chat_request_hint,
            ),
            checked = prefs.forceReasoning,
            onCheckedChange = { v -> update { it.copy(forceReasoning = v) } },
            icon = MuseIcons.brain,
        )
        if (prefs.forceReasoning) {
            navigationItem(
                key = "force_reasoning_level",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.ReasoningLevel),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.thinking_global_level),
                value = stringResource(io.zer0.muse.ui.assistant.reasoningLevelLabelRes(prefs.forceReasoningLevel)),
                onClick = onChooseReasoning,
            )
        }
        switchItem(
            key = "carry_over_toggle",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_carry_over),
            checked = prefs.carryOverEnabled,
            onCheckedChange = { v -> update { it.copy(carryOverEnabled = v) } },
            icon = MuseIcons.chat,
        )
        if (prefs.carryOverEnabled) {
            content(key = "carry_over_slider") {
                SettingsSliderRow(
                    title = stringResource(R.string.settings_chat_carry_over_count, prefs.carryOverMessageCount),
                    value = prefs.carryOverMessageCount.toFloat(),
                    valueRange = 4f..40f,
                    steps = 17,
                    valueText = "${prefs.carryOverMessageCount}",
                    onValueChange = { v ->
                        val snapped = (v.toInt() / 2 * 2).coerceIn(4, 40)
                        update { it.copy(carryOverMessageCount = snapped) }
                    },
                )
            }
            chatNote("carry_over_count", stringResource(R.string.settings_chat_carry_over_count_hint, prefs.carryOverMessageCount / 2))
        }
        navigationItem(
            key = "custom_title_prompt",
            enabled = customTitlePrompt != null,
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_custom_title_prompt),
            value = titlePromptSubtitle,
            icon = MuseIcons.edit,
            onClick = onEditTitle,
        )
    }
}

@Composable
private fun ChatToolSettings(
    settings: SettingsRepository,
    prefs: ChatPreferences,
    controls: ChatControlValues,
    update: UpdateChatPreferences,
    scope: CoroutineScope,
    onOpenToolsSettings: () -> Unit,
) {
    val toolLoopMaxRounds = controls.toolLoopMaxRounds
    val permissionMode = controls.permissionMode
    val (modeLabelRes, modeDescRes) = when (permissionMode) {
        SessionPermissionMode.TRUSTED ->
            R.string.settings_chat_tool_approval_trusted to R.string.tools_settings_default_approval_trusted_rule
        SessionPermissionMode.ASK ->
            R.string.settings_chat_tool_approval_ask to R.string.tools_settings_default_approval_ask_rule
        SessionPermissionMode.STRICT ->
            R.string.settings_chat_tool_approval_strict to R.string.tools_settings_default_approval_strict_rule
    }
    val findCard = !prefs.generativeUiEnabled && LocalSettingsSearchFocus.current == SettingsSearchFocus.CardOutput
    val roundOptions =
        listOf(
            stringResource(R.string.settings_chat_tool_rounds_unlimited),
            "100",
            "50",
            "25",
        )
    val roundIndex = when (toolLoopMaxRounds) {
        100 -> 1
        50 -> 2
        25 -> 3
        else -> 0
    }
    CardGroup(title = { Text(stringResource(R.string.settings141_chat_tools)) }) {
        navigationItem(
            key = "tool_approval_mode_nav",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(SettingsDirectory.title(SettingsEntryId.TOOL_APPROVAL)),
            value = stringResource(modeLabelRes),
            onClick = onOpenToolsSettings,
            icon = MuseIcons.shieldCheck,
        )
        chatNote("tool_approval_scope", stringResource(modeDescRes))
        switchItem(
            key = "pause_tools",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_pause_tool_execution),
            checked = prefs.pauseToolExecution,
            onCheckedChange = { v -> update { it.copy(pauseToolExecution = v) } },
            icon = MuseIcons.pause,
        )
        chatNote("pause_tools_hint", stringResource(R.string.settings141_chat_pause_hint))
        content(key = "tool_loop_rounds") {
            Box(Modifier.settingsSearchTarget(SettingsSearchFocus.ToolRounds)) {
                SettingsSegmentedRow(
                    icon = MuseIcons.refresh,
                    title = stringResource(R.string.settings_chat_tool_rounds),
                    options = roundOptions,
                    selectedIndex = roundIndex,
                    onSelectedChange = { idx ->
                        val limit = when (idx) {
                            1 -> 100
                            2 -> 50
                            3 -> 25
                            else -> 0
                        }
                        scope.launch { settings.saveToolLoopMaxRounds(limit) }
                    },
                )
            }
        }
        switchItem(
            key = "gen_ui_enabled",
            modifier = if (findCard) Modifier.settingsSearchTarget(SettingsSearchFocus.CardOutput) else Modifier,
            subtitle = if (findCard) stringResource(R.string.settings141_chat_card_hint) else null,
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_generative_ui),
            checked = prefs.generativeUiEnabled,
            onCheckedChange = { v -> update { it.copy(generativeUiEnabled = v) } },
            icon = MuseIcons.sparkle,
        )
        if (prefs.generativeUiEnabled) {
            switchItem(
                key = "gen_ui_prefer_card",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.CardOutput),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_prefer_card_output),
                checked = prefs.preferCardOutput,
                onCheckedChange = { v -> update { it.copy(preferCardOutput = v) } },
                icon = MuseIcons.sparkle,
            )
        }
    }
}

@Composable
private fun ChatResourceSettings(
    onOpenStickers: (() -> Unit)?,
    onOpenShareTemplate: (() -> Unit)?,
    onOpenSessionTerms: (() -> Unit)?,
) {
    if (onOpenStickers == null && onOpenShareTemplate == null && onOpenSessionTerms == null) return
    CardGroup(title = { Text(stringResource(R.string.settings141_chat_resources)) }) {
        onOpenStickers?.let { open ->
            navigationItem(
                key = "stickers_entry",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(R.string.settings_chat_sticker_section),
                icon = MuseIcons.sticker,
                onClick = open,
            )
        }
        onOpenShareTemplate?.let { open ->
            navigationItem(
                key = "share_template_entry",
                title = stringResource(SettingsDirectory.title(SettingsEntryId.SHARE)),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                icon = MuseIcons.share,
                onClick = open,
            )
        }
        onOpenSessionTerms?.let { open ->
            navigationItem(
                key = "session_terms_entry",
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                title = stringResource(SettingsDirectory.title(SettingsEntryId.SESSION_TERMS)),
                icon = MuseIcons.bookOpen,
                onClick = open,
            )
        }
    }
}

@Composable
private fun ChatPerformanceSettings(
    settings: SettingsRepository,
    prefs: ChatPreferences,
    controls: ChatControlValues,
    update: UpdateChatPreferences,
    scope: CoroutineScope,
) {
    val tokenEstimateEnabled = controls.tokenEstimateEnabled
    CardGroup(title = { Text(stringResource(R.string.settings141_chat_performance)) }) {
        switchItem(
            key = "perf_mode",
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Preferences),
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_performance_mode),
            checked = prefs.performanceMode,
            onCheckedChange = { v -> update { it.copy(performanceMode = v) } },
            icon = MuseIcons.gauge,
        )
        content(key = "session_cache_size") {
            SessionCacheSizeRow(settings = settings, scope = scope, current = controls.cacheSize)
        }
        switchItem(
            key = "token_estimate",
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.TokenEstimate),
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_token_estimate),
            checked = tokenEstimateEnabled,
            onCheckedChange = { v -> scope.launch { settings.saveTokenEstimateEnabled(v) } },
            icon = MuseIcons.chartBar,
        )
        if (!prefs.showProcess) chatNote("token_estimate_hint", stringResource(R.string.settings141_chat_token_hint))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotificationPolicyRow(current: String, onChange: (String) -> Unit) {
    val replyNotificationTitle = stringResource(R.string.settings_memory_reply_notification)
    val replyNotificationSubtitle = stringResource(R.string.settings_memory_reply_notification_subtitle)
    val policies =
        listOf(
            "never" to R.string.settings_memory_policy_never,
            "when_unfocused" to R.string.settings_memory_policy_when_unfocused,
            "always" to R.string.settings_memory_policy_always,
        )
    Column(
        modifier =
        Modifier
            .fillMaxWidth()
            .padding(MusePaddings.cardInner),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
            Icon(
                imageVector = MuseIcons.cloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = replyNotificationTitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = replyNotificationSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        FlowRow(
            modifier = Modifier
                .selectableGroup()
                .fillMaxWidth()
                .padding(top = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            policies.forEach { (value, labelRes) ->
                MuseChip(
                    chipRole = MuseChipRole.RadioButton,
                    selected = current == value,
                    onClick = { onChange(value) },
                    label = stringResource(labelRes),
                )
            }
        }
    }
}

/** 把温度值转成可读提示的资源 ID(0=确定 1=平衡 2=创造性)。 */
private fun temperatureHint(value: Float): Int = when {
    value <= 0.3f -> R.string.settings_chat_temp_hint_certain
    value <= 0.7f -> R.string.settings_chat_temp_hint_balanced_low
    value <= 1.2f -> R.string.settings_chat_temp_hint_balanced
    value <= 1.6f -> R.string.settings_chat_temp_hint_creative_low
    else -> R.string.settings_chat_temp_hint_creative
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionCacheSizeRow(settings: SettingsRepository, scope: CoroutineScope, current: Int) {
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .padding(MusePaddings.cardInner),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        Icon(
            imageVector = MuseIcons.stack,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconMedium),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_chat_session_cache),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_chat_session_cache_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.selectableGroup().padding(top = MuseSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                listOf(3, 5, 8, 12).forEach { size ->
                    MuseChip(
                        chipRole = MuseChipRole.RadioButton,
                        selected = current == size,
                        onClick = { scope.launch { settings.saveSessionCacheSize(size) } },
                        label = size.toString(),
                    )
                }
            }
        }
    }
}

@Composable
internal fun CardGroupScope.replyProcessLayoutSetting(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    switchItem(
        key = "combine_thinking_and_operations",
        modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Combine),
        title = stringResource(R.string.ux91_fallback_combine_thinking_and_operations),
        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
    chatNote("combine_thinking_and_operations_hint", stringResource(R.string.ux91_fallback_separate_process_description))
}
