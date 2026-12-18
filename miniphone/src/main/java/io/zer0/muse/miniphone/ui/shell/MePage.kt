package io.zer0.muse.miniphone.ui.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.api.MpProfile
import io.zer0.muse.miniphone.data.db.MINI_PHONE_DB_VERSION
import io.zer0.muse.miniphone.data.settings.MpMomentQuietHours
import io.zer0.muse.miniphone.ui.chat.MiniPhoneChatAvatar
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme

@Composable
internal fun MePage(
    profile: MpProfile,
    appVersionName: String = "",
    schedulingEnabled: Boolean = false,
    autoMomentEnabled: Boolean = true,
    chatProactiveEnabled: Boolean = false,
    quietHours: MpMomentQuietHours = MpMomentQuietHours(),
    interactiveCharacterIds: Set<String>? = null,
    characters: List<MpCharacter> = emptyList(),
    actions: MePageActions = MePageActions(),
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    // 清空是覆盖全部会话的动作,点一下就弹确认
    var confirmingClear by remember { mutableStateOf(false) }
    var editingQuietHours by remember { mutableStateOf(false) }
    var editingCharacters by remember { mutableStateOf(false) }
    val selectedCharacterCount = interactiveCharacterIds?.let { ids -> characters.count { it.id in ids } } ?: characters.size
    Column(
        modifier = modifier
            .fillMaxSize()
            // 卡片一多就装不下一屏:整页可滚,底部两行(清空 / 版本)才不会被裁掉
            .verticalScroll(rememberScrollState())
            .padding(dimens.pageMargin),
        verticalArrangement = Arrangement.spacedBy(dimens.pageMargin),
    ) {
        MeProfileHeader(profile)
        Column {
            Ui106MiniSectionTitle(stringResource(R.string.ui106_mini_messages_and_moments))
            Ui106MiniPanel {
                if (schedulingEnabled) {
                    MeSettingRow(
                        title = stringResource(R.string.mp_me_proactive),
                        description = stringResource(
                            if (quietHours == MpMomentQuietHours()) {
                                R.string.mp_me_proactive_desc
                            } else {
                                R.string.ui106_mini_proactive_hint
                            },
                        ),
                        checked = chatProactiveEnabled,
                        onCheckedChange = actions.onToggleChatProactive,
                        switchTag = MiniPhoneTags.CHAT_PROACTIVE_SWITCH,
                    )
                    MiniPhoneSettingsDivider()
                    MeSettingRow(
                        title = stringResource(R.string.mp_me_auto_moments),
                        description = stringResource(R.string.mp_me_auto_moments_desc),
                        checked = autoMomentEnabled,
                        onCheckedChange = actions.onToggleAutoMoment,
                        switchTag = MiniPhoneTags.AUTO_MOMENT_SWITCH,
                    )
                    MiniPhoneSettingsDivider()
                    MeEntryRow(
                        title = stringResource(R.string.mp_me_quiet_hours),
                        description = stringResource(R.string.mp_me_quiet_hours_desc, quietHours.startHour, quietHours.endHour),
                        tag = MiniPhoneTags.QUIET_HOURS_ROW,
                        onClick = { editingQuietHours = true },
                    )
                    MiniPhoneSettingsDivider()
                    MeEntryRow(
                        title = stringResource(R.string.mp_me_interactive_characters),
                        description = stringResource(R.string.mp_me_interactive_characters_desc, selectedCharacterCount, characters.size),
                        tag = MiniPhoneTags.INTERACTIVE_CHARACTERS_ROW,
                        onClick = { editingCharacters = true },
                    )
                    MiniPhoneSettingsDivider()
                } else {
                    MeEntryRow(
                        title = stringResource(R.string.mp_chat_schedule_off),
                        description = null,
                        tag = "mp-schedule-unavailable",
                        onClick = null,
                    )
                    MiniPhoneSettingsDivider()
                }
                MeEntryRow(
                    title = stringResource(R.string.mp_me_my_moments),
                    description = null,
                    tag = MiniPhoneTags.MY_MOMENTS_ROW,
                    onClick = actions.onOpenMyMoments,
                )
            }
        }
        Column {
            Ui106MiniSectionTitle(stringResource(R.string.ui106_mini_management))
            Ui106MiniPanel {
                MeEntryRow(
                    title = stringResource(R.string.mp_me_version),
                    description = miniPhoneVersionLabel(context, dbVersion = MINI_PHONE_DB_VERSION, appVersion = appVersionName),
                    tag = MiniPhoneTags.VERSION_ROW,
                    labelTag = MiniPhoneTags.VERSION_LABEL,
                    onClick = null,
                )
                MiniPhoneSettingsDivider()
                MeEntryRow(
                    title = stringResource(R.string.mp_me_clear_chats),
                    description = null,
                    tag = MiniPhoneTags.CLEAR_CHATS_ROW,
                    titleColor = colors.unreadDot,
                    onClick = { confirmingClear = true },
                )
            }
        }
    }
    if (confirmingClear) {
        ClearChatsConfirmDialog(
            onDismiss = { confirmingClear = false },
            onConfirm = {
                actions.onClearConversations()
                confirmingClear = false
            },
        )
    }
    if (schedulingEnabled && editingQuietHours) {
        QuietHoursDialog(
            current = quietHours,
            onDismiss = { editingQuietHours = false },
            onConfirm = { startHour, endHour ->
                actions.onSetQuietHours(startHour, endHour)
                editingQuietHours = false
            },
        )
    }
    if (schedulingEnabled && editingCharacters) {
        InteractiveCharactersDialog(
            characters = characters,
            current = interactiveCharacterIds,
            onDismiss = { editingCharacters = false },
            onConfirm = { ids ->
                actions.onSetInteractiveCharacters(ids)
                editingCharacters = false
            },
        )
    }
}

@Composable
private fun MeProfileHeader(profile: MpProfile) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val nickname = profile.nickname.ifBlank { stringResource(R.string.mp_me_empty_nickname) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = dimens.pageMargin / 2),
        horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiniPhoneChatAvatar(name = nickname, avatarUri = profile.avatarUri, size = dimens.avatarLarge)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(dimens.pageMargin / 4)) {
            Text(nickname, color = colors.textPrimary, style = MaterialTheme.typography.headlineSmall)
            val signature = profile.signature.orEmpty()
            if (signature.isNotBlank()) {
                Text(signature, color = colors.textSecondary, style = MiniPhoneTheme.typography.caption)
            }
        }
    }
}

internal fun miniPhoneVersionLabel(context: android.content.Context, dbVersion: Int, appVersion: String): String {
    val module = context.getString(R.string.mp_me_version_module, dbVersion)
    val app = appVersion.trim()
    if (app.isEmpty()) return module
    return context.getString(R.string.mp_me_version_label, dbVersion, app)
}

@Composable
private fun MiniPhoneSettingsDivider() {
    val dimens = MiniPhoneTheme.dimens
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = dimens.settingsRowInset),
        thickness = dimens.settingsHairline,
        color = MiniPhoneTheme.colors.divider,
    )
}

@Composable
private fun MeSettingRow(title: String, description: String?, checked: Boolean, onCheckedChange: (Boolean) -> Unit, switchTag: String) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(switchTag)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = dimens.settingsRowHeight)
            .padding(horizontal = dimens.settingsRowInset, vertical = dimens.settingsRowInset / 2),
        horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MeRowText(title, description, Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(checkedTrackColor = colors.switchAccent),
        )
    }
}

@Composable
private fun MeEntryRow(
    title: String,
    description: String?,
    tag: String,
    onClick: (() -> Unit)?,
    titleColor: Color? = null,
    labelTag: String? = null,
) {
    val dimens = MiniPhoneTheme.dimens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { base -> if (onClick != null) base.clickable(onClick = onClick) else base }
            .testTag(tag)
            .heightIn(min = dimens.settingsRowHeight)
            .padding(horizontal = dimens.settingsRowInset, vertical = dimens.settingsRowInset / 2),
        horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MeRowText(title, description, Modifier.weight(1f), titleColor, labelTag)
        if (onClick != null) Ui106MiniChevron()
    }
}

@Composable
private fun MeRowText(
    title: String,
    description: String?,
    modifier: Modifier = Modifier,
    titleColor: Color? = null,
    labelTag: String? = null,
) {
    val colors = MiniPhoneTheme.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(MiniPhoneTheme.dimens.pageMargin / 4)) {
        Text(title, color = titleColor ?: colors.textPrimary, style = MaterialTheme.typography.titleSmall)
        if (description != null) {
            Text(
                text = description,
                color = colors.textSecondary,
                style = MiniPhoneTheme.typography.caption,
                modifier = if (labelTag != null) Modifier.testTag(labelTag) else Modifier,
            )
        }
    }
}

@Composable
private fun ClearChatsConfirmDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        modifier = Modifier.testTag(MiniPhoneTags.CLEAR_CHATS_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mp_me_clear_dialog_title)) },
        text = {
            Text(
                text = stringResource(R.string.mp_me_clear_dialog_hint),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag(MiniPhoneTags.CLEAR_CHATS_CANCEL)) {
                Text(stringResource(R.string.mp_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag(MiniPhoneTags.CLEAR_CHATS_CONFIRM)) {
                Text(stringResource(R.string.mp_clear), color = MiniPhoneTheme.colors.unreadDot)
            }
        },
    )
}

@Composable
private fun QuietHoursDialog(current: MpMomentQuietHours, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    val dimens = MiniPhoneTheme.dimens
    var startHour by remember { mutableIntStateOf(current.startHour) }
    var endHour by remember { mutableIntStateOf(current.endHour) }
    AlertDialog(
        modifier = Modifier.testTag(MiniPhoneTags.QUIET_HOURS_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mp_me_quiet_hours)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2),
            ) {
                Text(stringResource(R.string.mp_me_quiet_hours_dialog_hint))
                HourStepper(
                    label = stringResource(R.string.mp_me_quiet_start),
                    hour = startHour,
                    minusTag = MiniPhoneTags.QUIET_HOURS_START_MINUS,
                    plusTag = MiniPhoneTags.QUIET_HOURS_START_PLUS,
                    onMinus = { startHour = previousHour(startHour) },
                    onPlus = { startHour = nextHour(startHour) },
                )
                HourStepper(
                    label = stringResource(R.string.mp_me_quiet_end),
                    hour = endHour,
                    minusTag = MiniPhoneTags.QUIET_HOURS_END_MINUS,
                    plusTag = MiniPhoneTags.QUIET_HOURS_END_PLUS,
                    onMinus = { endHour = previousHour(endHour) },
                    onPlus = { endHour = nextHour(endHour) },
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mp_cancel)) } },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(startHour, endHour) },
                modifier = Modifier.testTag(MiniPhoneTags.QUIET_HOURS_CONFIRM),
            ) {
                Text(stringResource(R.string.mp_me_settings_done))
            }
        },
    )
}

@Composable
private fun HourStepper(label: String, hour: Int, minusTag: String, plusTag: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    val dimens = MiniPhoneTheme.dimens
    Column {
        Text(label, style = MiniPhoneTheme.typography.caption)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            val decrease = stringResource(R.string.ui106_mini_decrease_hour, label)
            val increase = stringResource(R.string.ui106_mini_increase_hour, label)
            TextButton(
                onClick = onMinus,
                contentPadding = PaddingValues(dimens.pageMargin / 2),
                modifier = Modifier
                    .widthIn(min = dimens.pageHeaderHeight)
                    .heightIn(min = dimens.pageHeaderHeight)
                    .testTag(minusTag)
                    .semantics { contentDescription = decrease },
            ) {
                Text("−")
            }
            Text(
                text = stringResource(R.string.mp_me_hour_value, hour),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MiniPhoneTheme.typography.body,
            )
            TextButton(
                onClick = onPlus,
                contentPadding = PaddingValues(dimens.pageMargin / 2),
                modifier = Modifier
                    .widthIn(min = dimens.pageHeaderHeight)
                    .heightIn(min = dimens.pageHeaderHeight)
                    .testTag(plusTag)
                    .semantics { contentDescription = increase },
            ) {
                Text("+")
            }
        }
    }
}

@Composable
private fun InteractiveCharactersDialog(
    characters: List<MpCharacter>,
    current: Set<String>?,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>?) -> Unit,
) {
    var selectedIds by remember(current) { mutableStateOf(current) }
    val characterIds = remember(characters) { characters.map { it.id }.toSet() }
    AlertDialog(
        modifier = Modifier.testTag(MiniPhoneTags.INTERACTIVE_CHARACTERS_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mp_me_interactive_characters)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.mp_me_interactive_characters_dialog_hint))
                if (characters.isEmpty()) {
                    Text(stringResource(R.string.mp_me_interactive_no_characters))
                } else {
                    characters.forEach { character ->
                        val selected = selectedIds ?: characterIds
                        MeSettingRow(
                            title = character.name.ifBlank { stringResource(R.string.mp_moments_character_name) },
                            description = null,
                            checked = character.id in selected,
                            onCheckedChange = { checked ->
                                val next = if (checked) selected + character.id else selected - character.id
                                // 全量用 null 保存，新增角色时自动纳入。
                                selectedIds = if (next.containsAll(characterIds)) null else next
                            },
                            switchTag = MiniPhoneTags.interactiveCharacter(character.id),
                        )
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mp_cancel)) } },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selectedIds) },
                modifier = Modifier.testTag(MiniPhoneTags.INTERACTIVE_CHARACTERS_CONFIRM),
            ) {
                Text(stringResource(R.string.mp_me_settings_done))
            }
        },
    )
}

/** 加减小时都按 24 小时环走:0 的前一小时是 23,23 的后一小时是 0。 */
private fun previousHour(hour: Int): Int = if (hour <= 0) 23 else hour - 1

private fun nextHour(hour: Int): Int = if (hour >= 23) 0 else hour + 1
