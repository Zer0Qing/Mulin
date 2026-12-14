package io.zer0.muse.miniphone.ui.moments

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.data.moment.MOMENT_MAX_IMAGES
import io.zer0.muse.miniphone.data.moment.MpMomentAudience
import io.zer0.muse.miniphone.ui.icons.MiniPhoneIcons
import io.zer0.muse.miniphone.ui.shell.characterChoiceNames
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme

/**
 * 发布页:整屏接管内容区,上半写正文,下半是已选图片的九宫格。
 *
 * 选图走系统选择器,一次最多九张;「发布」在两样都空时点不动 —— 空白动态没有意义。
 * 选中的 [Uri] 只在发布页活着:发布成功由 ViewModel 复制进私有目录并落库,
 * 失败(什么都没写)时这一页也不会留下半截草稿。
 */
@Composable
internal fun MomentPublishScreen(
    onClose: () -> Unit,
    onPublish: suspend (String, List<Uri>, MpMomentAudience) -> Unit,
    modifier: Modifier = Modifier,
    characters: List<MpCharacter> = emptyList(),
) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography
    var text by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val save = io.zer0.muse.miniphone.ui.rememberMiniWrite(R.string.mp_publish_failed)
    var picked by rememberSaveable { mutableStateOf(emptyList<Uri>()) }
    var audienceKey by rememberSaveable { mutableStateOf(AUDIENCE_PUBLIC) }
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val selectedCharacterIds = selectedIds.intersect(characters.map { it.id }.toSet())
    val pickImages = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MOMENT_MAX_IMAGES),
    ) { uris ->
        val merged = (picked + uris).distinct()
        if (merged.size > MOMENT_MAX_IMAGES) {
            Toast.makeText(context, R.string.mp_pick_limit, Toast.LENGTH_SHORT).show()
        } else {
            picked = merged
        }
    }
    val audience = when (audienceKey) {
        AUDIENCE_PRIVATE -> MpMomentAudience.Private
        AUDIENCE_SELECTED -> MpMomentAudience.Selected(selectedCharacterIds)
        else -> MpMomentAudience.Public
    }
    val canPublish = !save.busy && (text.isNotBlank() || picked.isNotEmpty()) &&
        (audienceKey != AUDIENCE_SELECTED || selectedCharacterIds.isNotEmpty())
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag(MiniPhoneMomentsTags.PUBLISH_SCREEN),
    ) {
        PublishTopBar(
            canPublish = canPublish,
            onClose = onClose,
            onConfirm = {
                val content = text
                val images = picked
                save { onPublish(content, images, audience) }
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = dimens.pageMargin, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PublishTextField(text = text, onTextChange = { if (!save.busy) text = it })
            PickedImageGrid(
                picked = picked,
                onRemove = { if (!save.busy) picked = picked - it },
                onPick = {
                    if (!save.busy) {
                        runCatching {
                            pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }.onFailure { error ->
                            Toast.makeText(context, R.string.mp_pick_failed, Toast.LENGTH_SHORT).show()
                            io.zer0.common.Logger.w("MomentPublishScreen", "打开图片选择器失败: ${error.message}", error)
                        }
                    }
                },
            )
            if (picked.isNotEmpty()) {
                Text(
                    text = "${picked.size}/$MOMENT_MAX_IMAGES",
                    style = typography.timestamp.copy(color = colors.textSecondary),
                )
            }
            AudiencePicker(
                mode = audienceKey,
                characters = characters,
                selectedCharacterIds = selectedCharacterIds,
                onModeChange = { mode -> if (!save.busy) audienceKey = mode },
                onToggleCharacter = { characterId ->
                    if (!save.busy) {
                        selectedIds = if (characterId in selectedCharacterIds) {
                            selectedIds - characterId
                        } else {
                            selectedIds + characterId
                        }
                    }
                },
            )
        }
    }
}

/** 顶栏:左关闭、中间标题、右发布。 */
@Composable
private fun PublishTopBar(canPublish: Boolean, onClose: () -> Unit, onConfirm: () -> Unit) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(dimens.pageHeaderHeight)
                .padding(horizontal = dimens.pageMargin),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(TopBarButton)
                    .clip(RoundedCornerShape(TopBarCorner))
                    .clickable(onClick = onClose)
                    .testTag(MiniPhoneMomentsTags.PUBLISH_CLOSE),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(CLOSE_LABEL_RES),
                    style = typography.caption.copy(color = colors.textSecondary),
                )
            }
            Text(
                text = stringResource(TITLE_RES),

                style = typography.title.copy(color = colors.textPrimary),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(TopBarCorner))
                    .clickable(enabled = canPublish, onClick = onConfirm)
                    .testTag(MiniPhoneMomentsTags.PUBLISH_CONFIRM)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = stringResource(CONFIRM_LABEL_RES),

                    style = typography.caption.copy(
                        color = if (canPublish) colors.accent else colors.textSecondary,
                    ),
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(dimens.hairline).background(colors.divider))
    }
}

/** 正文输入:最小高度一屏四分之一,写完再多也不顶着图片区。 */
@Composable
private fun PublishTextField(text: String, onTextChange: (String) -> Unit) {
    val colors = MiniPhoneTheme.colors
    val typography = MiniPhoneTheme.typography
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(TextAreaHeight)
            .clip(RoundedCornerShape(TextAreaCorner))
            .background(colors.surface)
            .border(MiniPhoneTheme.dimens.hairline, colors.divider, RoundedCornerShape(TextAreaCorner))
            .padding(12.dp),
    ) {
        if (text.isEmpty()) {
            Text(
                text = stringResource(PLACEHOLDER_RES),

                style = typography.body.copy(color = colors.textSecondary),
            )
        }
        BasicTextField(
            value = text,
            onValueChange = onTextChange,
            textStyle = typography.body.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier
                .fillMaxSize()
                .testTag(MiniPhoneMomentsTags.PUBLISH_INPUT),
        )
    }
}

/** 已选图片:三列方格,末尾一格是选图入口,选满九张后不再显示。 */
@Composable
private fun PickedImageGrid(picked: List<Uri>, onRemove: (Uri) -> Unit, onPick: () -> Unit) {
    val cellCount = picked.size + if (picked.size < MOMENT_MAX_IMAGES) 1 else 0
    val rows = (0 until cellCount).chunked(PICKED_COLUMNS)
    Column(verticalArrangement = Arrangement.spacedBy(PickedGap)) {
        for (row in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(PickedGap)) {
                for (index in row) {
                    if (index < picked.size) PickedThumb(uri = picked[index], onRemove = onRemove) else PickerTile(onPick = onPick)
                }
            }
        }
    }
}

/** 已选的一张图。 */
@Composable
private fun PickedThumb(uri: Uri, onRemove: (Uri) -> Unit) {
    val colors = MiniPhoneTheme.colors
    Box(
        modifier = Modifier
            .size(PickedCell)
            .clip(RoundedCornerShape(PickedCorner))
            .background(colors.divider)
            .clickable { onRemove(uri) },
    ) {
        AsyncImage(
            model = uri,
            contentDescription = stringResource(R.string.mp_remove_photo),
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** 选图入口:一枚相框图标占一格。 */
@Composable
private fun PickerTile(onPick: () -> Unit) {
    val colors = MiniPhoneTheme.colors
    Box(
        modifier = Modifier
            .size(PickedCell)
            .clip(RoundedCornerShape(PickedCorner))
            .background(colors.surface)
            .border(MiniPhoneTheme.dimens.hairline, colors.divider, RoundedCornerShape(PickedCorner))
            .clickable(onClick = onPick)
            .testTag(MiniPhoneMomentsTags.PUBLISH_PICK),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = MiniPhoneIcons.Image,
            contentDescription = stringResource(PICK_LABEL_RES),

            tint = colors.textSecondary,
            modifier = Modifier.size(PickIconSize),
        )
    }
}

/**
 * 可见范围:公开 / 仅自己 / 指定角色三态。
 *
 * 选「指定角色」时把通讯录里的角色逐个列出来,只有选中的角色能看到这条动态。
 * 发布前至少选一个角色,否则按钮点不动 —— 一个空选择不能被编码成公开。
 */
@Composable
private fun AudiencePicker(
    mode: String,
    characters: List<MpCharacter>,
    selectedCharacterIds: Set<String>,
    onModeChange: (String) -> Unit,
    onToggleCharacter: (String) -> Unit,
) {
    val colors = MiniPhoneTheme.colors
    val typography = MiniPhoneTheme.typography
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(VisibilityCorner))
            .background(colors.surface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = stringResource(AUDIENCE_TITLE_RES),
            style = typography.caption.copy(color = colors.textSecondary),
        )
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AudienceOption(
                label = stringResource(AUDIENCE_PUBLIC_RES),
                selected = mode == AUDIENCE_PUBLIC,
                tag = MiniPhoneMomentsTags.PUBLISH_VISIBLE_PUBLIC,
                onClick = { onModeChange(AUDIENCE_PUBLIC) },
                modifier = Modifier.weight(1f),
            )
            AudienceOption(
                label = stringResource(ONLY_SELF_LABEL_RES),
                selected = mode == AUDIENCE_PRIVATE,
                tag = MiniPhoneMomentsTags.PUBLISH_VISIBLE_SELF,
                onClick = { onModeChange(AUDIENCE_PRIVATE) },
                modifier = Modifier.weight(1f),
            )
            AudienceOption(
                label = stringResource(AUDIENCE_SELECTED_RES),
                selected = mode == AUDIENCE_SELECTED,
                tag = MiniPhoneMomentsTags.PUBLISH_VISIBLE_SELECTED,
                onClick = { onModeChange(AUDIENCE_SELECTED) },
                modifier = Modifier.weight(1f),
            )
        }
        if (mode == AUDIENCE_SELECTED) {
            Spacer(Modifier.height(8.dp))
            if (characters.isEmpty()) {
                Text(
                    text = stringResource(AUDIENCE_NO_CHARACTER_RES),
                    style = typography.timestamp.copy(color = colors.textSecondary),
                )
            } else {
                val fallback = stringResource(AUDIENCE_UNNAMED_RES)
                val names = remember(characters, fallback) { characterChoiceNames(characters, fallback) }
                characters.chunked(AUDIENCE_COLUMNS).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { character ->
                            AudienceOption(
                                label = names.getValue(character.id),
                                multiple = true,
                                selected = character.id in selectedCharacterIds,
                                tag = MiniPhoneMomentsTags.publishCharacter(character.id),
                                onClick = { onToggleCharacter(character.id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(AUDIENCE_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}

/** 一个可见范围选项:选中时用强调色描边与文字。 */
@Composable
private fun AudienceOption(
    label: String,
    selected: Boolean,
    multiple: Boolean = false,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiniPhoneTheme.colors
    val typography = MiniPhoneTheme.typography
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(VisibilityCorner))
            .background(if (selected) colors.accent.copy(alpha = SELECTED_ALPHA) else colors.background)
            .border(MiniPhoneTheme.dimens.hairline, if (selected) colors.accent else colors.divider, RoundedCornerShape(VisibilityCorner))
            .then(
                if (multiple) {
                    Modifier.toggleable(value = selected, role = Role.Checkbox) { onClick() }
                } else {
                    Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                },
            )
            .heightIn(min = TopBarButton)
            .testTag(tag)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = typography.timestamp.copy(color = if (selected) colors.accent else colors.textPrimary),
        )
    }
}

private val TopBarButton = 44.dp
private val TopBarCorner = 8.dp
private val TextAreaHeight = 160.dp
private val TextAreaCorner = 12.dp
private val PickedCell = 76.dp
private val PickedGap = 6.dp
private val PickedCorner = 8.dp
private val PickIconSize = 22.dp
private val VisibilityCorner = 10.dp
private const val AUDIENCE_COLUMNS: Int = 2
private const val SELECTED_ALPHA: Float = 0.12f
private const val AUDIENCE_PUBLIC: String = "public"
private const val AUDIENCE_PRIVATE: String = "private"
private const val AUDIENCE_SELECTED: String = "selected"

private val TITLE_RES: Int = R.string.mp_publish_title
private val CLOSE_LABEL_RES: Int = R.string.mp_cancel
private val CONFIRM_LABEL_RES: Int = R.string.mp_publish_confirm
private val PLACEHOLDER_RES: Int = R.string.mp_publish_placeholder
private val PICK_LABEL_RES: Int = R.string.mp_chat_pick_image_cd
private val ONLY_SELF_LABEL_RES: Int = R.string.mp_moment_only_self
private val AUDIENCE_TITLE_RES: Int = R.string.mp_moment_audience_title
private val AUDIENCE_PUBLIC_RES: Int = R.string.mp_moment_audience_public
private val AUDIENCE_SELECTED_RES: Int = R.string.mp_moment_audience_selected
private val AUDIENCE_NO_CHARACTER_RES: Int = R.string.mp_moment_audience_no_character
private val AUDIENCE_UNNAMED_RES: Int = R.string.mp_moment_audience_unnamed_character

/** 选图网格的列数。 */
private const val PICKED_COLUMNS: Int = 3
