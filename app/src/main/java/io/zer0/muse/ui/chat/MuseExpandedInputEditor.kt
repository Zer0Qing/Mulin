package io.zer0.muse.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_NAME
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill

/** B7-07: 输入栏全屏编辑页,从 [InputBar] 拆出以降低主文件行数。 */
@Composable
internal fun MuseExpandedInputEditor(
    text: String,
    assistantName: String = BUILT_IN_ASSISTANT_NAME,
    canSend: Boolean,
    readOnly: Boolean = false,
    onTextChanged: (String) -> Unit,
    onTextEdit: ((TextFieldValue, TextFieldValue) -> TextFieldValue)? = null,
    onSend: () -> Unit,
    onClose: () -> Unit,
    placeholderText: String = stringResource(
        R.string.chat_placeholder_send,
        assistantName.ifBlank { BUILT_IN_ASSISTANT_NAME },
    ),
) {
    BackHandler(onBack = onClose)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.97f))
            // v2.6.0 (AUD-UI-F14): 补 imePadding —— 本页由 InputBar 内直接组合
            // (非 Dialog 独立窗口),edge-to-edge 下软键盘 inset 不会自动顶起内容,
            // 键盘弹出时输入框/发送按钮会被遮住。
            .systemBarsPadding()
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(MusePaddings.screen)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                MuseTactileButton(
                    icon = MuseIcons.arrowLeft,
                    onClick = onClose,
                    contentDescription = stringResource(R.string.common_cancel),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.chat_expand_input_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.size(MuseIconSizes.touchTarget))
            }
            Spacer(Modifier.height(MusePaddings.itemGap))
            MuseTextField(
                value = text,
                onValueChange = onTextChanged,
                onTextEdit = onTextEdit,
                readOnly = readOnly,
                modifier = Modifier.fillMaxWidth().weight(1f),
                minLines = 10,
                maxLines = 100,
                placeholder = {
                    Text(placeholderText)
                },
            )
            Spacer(Modifier.height(MusePaddings.itemGap))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    onClick = {
                        onSend()
                        onClose()
                    },
                    enabled = canSend,
                    shape = MuseShapes.pill,
                    color = if (canSend) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = MusePaddings.inputHorizontal, vertical = MusePaddings.itemGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = MuseIcons.send,
                            contentDescription = null,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                            tint = if (canSend) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            },
                        )
                        Spacer(Modifier.width(MusePaddings.labelVerticalGap))
                        Text(
                            text = stringResource(R.string.action_send),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (canSend) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            },
                        )
                    }
                }
            }
        }
    }
}
