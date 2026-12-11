package io.zer0.muse.miniphone.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.api.MpProfile
import io.zer0.muse.miniphone.data.db.MINI_PHONE_DB_VERSION
import io.zer0.muse.miniphone.data.settings.MpMomentQuietHours
import io.zer0.muse.miniphone.ui.icons.MiniPhoneIcons
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme

/**
 * 我页:本机用户的名片 + 入口 + 手机设置。
 *
 * 昵称与签名来自 [MpProfile];任一项缺失就给一句兜底文案,不留空白行。
 * 入口三项:我的朋友圈(只看自己发的)、清空聊天记录(二次确认)、版本信息。
 * 设置区两项:「自动发朋友圈」与「角色主动私信」,开关状态由外壳状态带进来。
 *
 * @param appVersionName 宿主版本名;空串表示宿主没报,版本信息里就只写模块自己的版本
 */
@Composable
internal fun MePage(
    profile: MpProfile,
    appVersionName: String = "",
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
    val selectedCharacterCount = interactiveCharacterIds?.size ?: characters.size
    Column(
        modifier = modifier
            .fillMaxSize()
            // 卡片一多就装不下一屏:整页可滚,底部两行(清空 / 版本)才不会被裁掉
            .verticalScroll(rememberScrollState())
            .padding(dimens.pageMargin),
        verticalArrangement = Arrangement.spacedBy(dimens.pageMargin),
    ) {
        MeProfileHeader(profile)
        MiniPhoneSettingsGroup {
            MeEntryRow(
                title = stringResource(R.string.mp_me_my_moments),
                description = stringResource(R.string.mp_me_my_moments_desc),
                tag = MiniPhoneTags.MY_MOMENTS_ROW,
                onClick = actions.onOpenMyMoments,
            )
        }
        MiniPhoneSettingsGroup {
            MeSettingRow(
                title = stringResource(R.string.mp_me_auto_moments),
                description = stringResource(R.string.mp_me_auto_moments_desc),
                checked = autoMomentEnabled,
                onCheckedChange = actions.onToggleAutoMoment,
                switchTag = MiniPhoneTags.AUTO_MOMENT_SWITCH,
            )
            MiniPhoneSettingsDivider()
            MeSettingRow(
                title = stringResource(R.string.mp_me_proactive),
                description = stringResource(R.string.mp_me_proactive_desc),
                checked = chatProactiveEnabled,
                onCheckedChange = actions.onToggleChatProactive,
                switchTag = MiniPhoneTags.CHAT_PROACTIVE_SWITCH,
            )
            MiniPhoneSettingsDivider()
            MeEntryRow(
                title = stringResource(R.string.mp_me_quiet_hours),
                description = stringResource(
                    R.string.mp_me_quiet_hours_desc,
                    quietHours.startHour,
                    quietHours.endHour,
                ),
                tag = MiniPhoneTags.QUIET_HOURS_ROW,
                onClick = { editingQuietHours = true },
            )
            MiniPhoneSettingsDivider()
            MeEntryRow(
                title = stringResource(R.string.mp_me_interactive_characters),
                description = stringResource(
                    R.string.mp_me_interactive_characters_desc,
                    selectedCharacterCount,
                    characters.size,
                ),
                tag = MiniPhoneTags.INTERACTIVE_CHARACTERS_ROW,
                onClick = { editingCharacters = true },
            )
        }
        MiniPhoneSettingsGroup {
            MeEntryRow(
                title = stringResource(R.string.mp_me_version),
                description = miniPhoneVersionLabel(context, dbVersion = MINI_PHONE_DB_VERSION, appVersion = appVersionName),
                tag = MiniPhoneTags.VERSION_ROW,
                labelTag = MiniPhoneTags.VERSION_LABEL,
                onClick = null,
            )
        }
        MiniPhoneSettingsGroup {
            MeEntryRow(
                title = stringResource(R.string.mp_me_clear_chats),
                description = stringResource(R.string.mp_me_clear_chats_desc),
                tag = MiniPhoneTags.CLEAR_CHATS_ROW,
                titleColor = colors.unreadDot,
                onClick = { confirmingClear = true },
            )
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
    if (editingQuietHours) {
        QuietHoursDialog(
            current = quietHours,
            onDismiss = { editingQuietHours = false },
            onConfirm = { startHour, endHour ->
                actions.onSetQuietHours(startHour, endHour)
                editingQuietHours = false
            },
        )
    }
    if (editingCharacters) {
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
    val typography = MiniPhoneTheme.typography
    val shape = RoundedCornerShape(dimens.settingsCardRadius)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(dimens.settingsHairline, colors.divider, shape)
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiniPhoneAvatar(name = profile.nickname, size = dimens.avatarLarge)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = profile.nickname.ifBlank { stringResource(R.string.mp_me_empty_nickname) },
                style = typography.title.copy(color = colors.textPrimary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = profile.signature.orEmpty().ifBlank { stringResource(R.string.mp_me_empty_signature) },
                style = typography.caption.copy(color = colors.textSecondary),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 版本信息那一行显示什么。
 *
 * 模块自己的库版本写在常量里,宿主版本是运行时的值 —— 两边都不在这里写死,
 * 宿主没报版本时只留前半段,不补一个假版本号。
 */
internal fun miniPhoneVersionLabel(context: android.content.Context, dbVersion: Int, appVersion: String): String {
    val module = context.getString(R.string.mp_me_version_module, dbVersion)
    val app = appVersion.trim()
    if (app.isEmpty()) return module
    return context.getString(R.string.mp_me_version_label, dbVersion, app)
}

/** 设置区的一行:左边标题 + 说明,右边开关。两张设置卡长得一样,只是文案与回调不同。 */
@Composable
private fun MiniPhoneSettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    val dimens = MiniPhoneTheme.dimens
    val colors = MiniPhoneTheme.colors
    val shape = RoundedCornerShape(dimens.settingsCardRadius)
    Column(
        modifier = Modifier.fillMaxWidth().clip(shape).background(colors.surface)
            .border(dimens.settingsHairline, colors.divider, shape),
        content = content,
    )
}

@Composable
private fun MiniPhoneSettingsDivider() {
    val dimens = MiniPhoneTheme.dimens
    Spacer(
        Modifier.fillMaxWidth()
            .padding(start = dimens.settingsRowInset)
            .height(dimens.settingsHairline)
            .background(MiniPhoneTheme.colors.divider),
    )
}

@Composable
private fun MeSettingRow(title: String, description: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, switchTag: String) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = dimens.settingsRowHeight)
            .padding(horizontal = dimens.settingsRowInset, vertical = dimens.settingsRowInset / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(color = colors.textPrimary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = description,
                style = typography.caption.copy(color = colors.textSecondary),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedTrackColor = colors.switchAccent),
            modifier = Modifier.testTag(switchTag),
        )
    }
}

/**
 * 入口行:标题 + 说明,右侧一个指向下一页的箭头。
 *
 * [onClick] 为 null 时整行不可点(版本信息就是纯展示),右侧也不再画箭头 ——
 * 画了箭头点不动,比不画更让人困惑。
 */
@Composable
private fun MeEntryRow(
    title: String,
    description: String,
    tag: String,
    onClick: (() -> Unit)?,
    titleColor: Color? = null,
    labelTag: String? = null,
) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { base -> if (onClick != null) base.clickable(onClick = onClick) else base }
            .testTag(tag)
            .heightIn(min = dimens.settingsRowHeight)
            .padding(horizontal = dimens.settingsRowInset, vertical = dimens.settingsRowInset / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(color = titleColor ?: colors.textPrimary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = description,
                style = typography.caption.copy(color = colors.textSecondary),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = if (labelTag != null) Modifier.testTag(labelTag) else Modifier,
            )
        }
        if (onClick != null) {
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = MiniPhoneIcons.Chevron,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** 清空聊天记录前的确认:说清删的是什么、不能恢复、朋友圈不受影响。 */
@Composable
private fun ClearChatsConfirmDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography
    val shape = RoundedCornerShape(dimens.cardRadius)
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .testTag(MiniPhoneTags.CLEAR_CHATS_DIALOG)
                .width(DialogWidth)
                .clip(shape)
                .background(colors.surface)
                .border(dimens.hairline, colors.divider, shape)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = stringResource(R.string.mp_me_clear_dialog_title),
                style = typography.title.copy(color = colors.textPrimary),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.mp_me_clear_dialog_hint),
                style = typography.caption.copy(color = colors.textSecondary),
            )
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = stringResource(R.string.mp_cancel),
                    style = typography.body.copy(color = colors.textSecondary),
                    modifier = Modifier
                        .testTag(MiniPhoneTags.CLEAR_CHATS_CANCEL)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss)
                        .heightIn(min = DialogActionHeight)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.mp_clear),
                    style = typography.body.copy(color = colors.unreadDot),
                    modifier = Modifier
                        .testTag(MiniPhoneTags.CLEAR_CHATS_CONFIRM)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onConfirm)
                        .heightIn(min = DialogActionHeight)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** 静默时段设置:起止各用一对加减按钮调小时,跨零点合法。 */
@Composable
private fun QuietHoursDialog(current: MpMomentQuietHours, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography
    val shape = RoundedCornerShape(dimens.cardRadius)
    var startHour by remember { mutableIntStateOf(current.startHour) }
    var endHour by remember { mutableIntStateOf(current.endHour) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .testTag(MiniPhoneTags.QUIET_HOURS_DIALOG)
                .width(DialogWidth)
                .clip(shape)
                .background(colors.surface)
                .border(dimens.hairline, colors.divider, shape)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = stringResource(R.string.mp_me_quiet_hours),
                style = typography.title.copy(color = colors.textPrimary),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.mp_me_quiet_hours_dialog_hint),
                style = typography.caption.copy(color = colors.textSecondary),
            )
            Spacer(Modifier.height(12.dp))
            HourStepper(
                label = stringResource(R.string.mp_me_quiet_start),
                hour = startHour,
                minusTag = MiniPhoneTags.QUIET_HOURS_START_MINUS,
                plusTag = MiniPhoneTags.QUIET_HOURS_START_PLUS,
                onMinus = { startHour = previousHour(startHour) },
                onPlus = { startHour = nextHour(startHour) },
            )
            Spacer(Modifier.height(6.dp))
            HourStepper(
                label = stringResource(R.string.mp_me_quiet_end),
                hour = endHour,
                minusTag = MiniPhoneTags.QUIET_HOURS_END_MINUS,
                plusTag = MiniPhoneTags.QUIET_HOURS_END_PLUS,
                onMinus = { endHour = previousHour(endHour) },
                onPlus = { endHour = nextHour(endHour) },
            )
            Spacer(Modifier.height(18.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    text = stringResource(R.string.mp_cancel),
                    style = typography.body.copy(color = colors.textSecondary),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss)
                        .heightIn(min = DialogActionHeight)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.mp_me_settings_done),
                    style = typography.body.copy(color = colors.accent),
                    modifier = Modifier
                        .testTag(MiniPhoneTags.QUIET_HOURS_CONFIRM)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onConfirm(startHour, endHour) }
                        .heightIn(min = DialogActionHeight)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** 一行「开始/结束 + 减一 + 当前小时 + 加一」。 */
@Composable
private fun HourStepper(
    label: String,
    hour: Int,
    minusTag: String,
    plusTag: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    val colors = MiniPhoneTheme.colors
    val typography = MiniPhoneTheme.typography
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = typography.caption.copy(color = colors.textSecondary),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "−",
            style = typography.title.copy(color = colors.textPrimary),
            modifier = Modifier
                .testTag(minusTag)
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onMinus)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
        Text(
            text = stringResource(R.string.mp_me_hour_value, hour),
            style = typography.body.copy(color = colors.textPrimary),
            modifier = Modifier.width(HourValueWidth),
        )
        Text(
            text = "+",
            style = typography.title.copy(color = colors.textPrimary),
            modifier = Modifier
                .testTag(plusTag)
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onPlus)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/** 主动互动角色多选:不选任何一项 = 全部角色。 */
@Composable
private fun InteractiveCharactersDialog(
    characters: List<MpCharacter>,
    current: Set<String>?,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>?) -> Unit,
) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography
    val shape = RoundedCornerShape(dimens.cardRadius)
    var selectedIds by remember(current) { mutableStateOf(current) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .testTag(MiniPhoneTags.INTERACTIVE_CHARACTERS_DIALOG)
                .width(DialogWidth)
                .clip(shape)
                .background(colors.surface)
                .border(dimens.hairline, colors.divider, shape)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = stringResource(R.string.mp_me_interactive_characters),
                style = typography.title.copy(color = colors.textPrimary),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.mp_me_interactive_characters_dialog_hint),
                style = typography.caption.copy(color = colors.textSecondary),
            )
            Spacer(Modifier.height(10.dp))
            if (characters.isEmpty()) {
                Text(
                    text = stringResource(R.string.mp_me_interactive_no_characters),
                    style = typography.caption.copy(color = colors.textSecondary),
                )
            } else {
                val allSelected = selectedIds == null
                characters.forEach { character ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = character.name.ifBlank { stringResource(R.string.mp_moments_character_name) },
                            style = typography.body.copy(color = colors.textPrimary),
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = allSelected || character.id in selectedIds.orEmpty(),
                            onCheckedChange = { checked ->
                                val base = if (allSelected) characters.map { it.id }.toSet() else selectedIds.orEmpty()
                                val next = if (checked) base + character.id else base - character.id
                                // 全部选中时回到 null(默认全量),避免白名单里塞一份会过期的完整名单
                                selectedIds = if (next.containsAll(characters.map { it.id })) null else next
                            },
                            modifier = Modifier.testTag(MiniPhoneTags.interactiveCharacter(character.id)),
                        )
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    text = stringResource(R.string.mp_cancel),
                    style = typography.body.copy(color = colors.textSecondary),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss)
                        .heightIn(min = DialogActionHeight)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.mp_me_settings_done),
                    style = typography.body.copy(color = colors.accent),
                    modifier = Modifier
                        .testTag(MiniPhoneTags.INTERACTIVE_CHARACTERS_CONFIRM)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onConfirm(selectedIds) }
                        .heightIn(min = DialogActionHeight)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** 加减小时都按 24 小时环走:0 的前一小时是 23,23 的后一小时是 0。 */
private fun previousHour(hour: Int): Int = if (hour <= 0) 23 else hour - 1

private fun nextHour(hour: Int): Int = if (hour >= 23) 0 else hour + 1

private val DialogWidth = 280.dp
private val DialogActionHeight = 36.dp
private val HourValueWidth = 58.dp
