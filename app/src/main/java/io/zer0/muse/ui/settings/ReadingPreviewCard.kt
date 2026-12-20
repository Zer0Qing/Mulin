package io.zer0.muse.ui.settings

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.forReading
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill

/**
 * 阅读偏好预览：同一段文字、代码、引用与工具折叠在当前主题下如何呈现。
 * 动效关闭时用纯文本说明展开/折叠状态。
 */
@Composable
internal fun ReadingPreviewCard(prefs: ChatPreferences, modifier: Modifier = Modifier) {
    val reading = remember(prefs) { prefs.forReading() }
    val reducedMotion = MuseMotion.isReducedMotion()
    var toolExpanded by rememberSaveable { mutableStateOf(false) }
    var approved by rememberSaveable { mutableStateOf(false) }
    val expanded = toolExpanded && reading.showToolCallDetails
    val stateText = stringResource(
        when {
            !reading.showToolCallDetails -> R.string.settings141_chat_hidden_steps
            expanded -> R.string.reading_preview_tool_expanded
            else -> R.string.reading_preview_tool_collapsed
        },
    )
    CardGroup(modifier = modifier, title = { Text(stringResource(R.string.reading_preview_title)) }) {
        content(key = "reading_preview_body") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Text(
                    text = stringResource(R.string.reading_preview_paragraph),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    shape = MuseShapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.reading_preview_code),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(MusePaddings.tightGap),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(24.dp)
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)),
                    )
                    Text(
                        text = stringResource(R.string.reading_preview_quote),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = MusePaddings.tightGap),
                    )
                }
                Surface(
                    onClick = { toolExpanded = !toolExpanded },
                    enabled = reading.showToolCallDetails,
                    shape = MuseShapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            role = Role.Button
                            stateDescription = stateText
                        },
                ) {
                    Column(modifier = Modifier.padding(MusePaddings.tightGap)) {
                        Text(
                            text = stringResource(R.string.reading_preview_tool_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (reducedMotion) {
                                "${stringResource(R.string.reading_preview_motion_plain)} · $stateText"
                            } else {
                                stateText
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (reducedMotion) {
                            if (expanded) {
                                Text(
                                    text = stringResource(R.string.reading_preview_code),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            AnimatedVisibility(visible = expanded) {
                                Text(
                                    text = stringResource(R.string.reading_preview_code),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.reading_preview_device, Build.MODEL.orEmpty().ifBlank { "Android" }),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.settings141_chat_simulation),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    shape = MaterialTheme.shapes.pill,
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    MuseCapsuleButton(
                        text = stringResource(
                            if (approved) R.string.reading_preview_approval_done else R.string.settings141_chat_simulate,
                        ),
                        onClick = { approved = !approved },
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        labelMaxLines = Int.MAX_VALUE,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
    }
}
