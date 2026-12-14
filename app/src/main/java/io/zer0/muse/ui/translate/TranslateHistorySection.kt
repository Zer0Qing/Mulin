@file:Suppress("FunctionNaming", "LongMethod")

package io.zer0.muse.ui.translate

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseIconContainer
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.screen.favoriteStarTint
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill
import java.util.Date

@Suppress("LongParameterList")
@Composable
internal fun TranslateHistorySection(
    hasHistory: Boolean,
    favoritesOnly: Boolean,
    onFavoritesOnlyChange: (Boolean) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    canPrepareDeletion: Boolean,
    onDeleteRequest: (TranslateHistoryDeletionScope) -> Unit,
) {
    var showDeleteMenu by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                Icon(
                    imageVector = MuseIcons.history,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
                Text(
                    text = stringResource(R.string.translate_page_history_section),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                if (hasHistory || favoritesOnly) {
                    MuseTactileButton(
                        icon = MuseIcons.star,
                        onClick = { onFavoritesOnlyChange(!favoritesOnly) },
                        modifier = Modifier.semantics { selected = favoritesOnly },
                        contentDescription = stringResource(
                            if (favoritesOnly) {
                                R.string.ux89_trans_exit_favorites
                            } else {
                                R.string.translate_page_history_favorites_only
                            },
                        ),
                        tint = favoriteStarTint(favoritesOnly),
                        container = if (favoritesOnly) MuseIconContainer.Tonal else MuseIconContainer.None,
                    )
                }
                if (hasHistory) {
                    Box {
                        MuseTactileButton(
                            icon = MuseIcons.trash,
                            onClick = { showDeleteMenu = true },
                            enabled = canPrepareDeletion,
                            contentDescription = stringResource(R.string.ux89_trans_delete_menu),
                        )
                        MuseAnchoredMenu(
                            expanded = showDeleteMenu,
                            onDismissRequest = { showDeleteMenu = false },
                        ) {
                            TranslateHistoryDeletionScope.entries.forEach { scope ->
                                MuseListItem(
                                    onClick = {
                                        showDeleteMenu = false
                                        onDeleteRequest(scope)
                                    },
                                    headlineContent = { Text(stringResource(scope.actionLabel())) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (hasHistory || query.isNotEmpty()) {
            MuseTextField(
                value = query,
                onValueChange = onQueryChange,
                label = { Text(stringResource(R.string.ux89_trans_search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                leadingIcon = { Icon(MuseIcons.search, contentDescription = null) },
                trailingIcon = if (query.isEmpty()) {
                    null
                } else {
                    {
                        MuseTactileButton(
                            icon = MuseIcons.x,
                            onClick = { onQueryChange("") },
                            contentDescription = stringResource(R.string.ux89_trans_clear_search),
                        )
                    }
                },
            )
        }
    }
}

@Composable
internal fun TranslateHistoryEmpty(searching: Boolean, favoritesOnly: Boolean) {
    MuseEmptyState(
        title = stringResource(
            when {
                searching -> R.string.ux89_trans_no_matches
                favoritesOnly -> R.string.translate_page_history_no_favorites
                else -> R.string.translate_page_history_empty
            },
        ),
        modifier = Modifier.padding(vertical = MusePaddings.itemGap),
    )
}

private fun TranslateHistoryDeletionScope.actionLabel(): Int = when (this) {
    TranslateHistoryDeletionScope.Unstarred -> R.string.ux89_trans_clear_unstarred
    TranslateHistoryDeletionScope.All -> R.string.ux89_trans_delete_all
}

@Composable
internal fun TranslateHistoryDeletionDialog(
    deletion: TranslateHistoryDeletion,
    onConfirm: (TranslateHistoryDeletion.Preview) -> Unit,
    onDismiss: () -> Unit,
) {
    val preview = when (deletion) {
        TranslateHistoryDeletion.Idle, TranslateHistoryDeletion.Loading -> return
        is TranslateHistoryDeletion.Preview -> deletion
        is TranslateHistoryDeletion.Submitting -> deletion.preview
    }
    val submitting = deletion is TranslateHistoryDeletion.Submitting
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(preview.scope.actionLabel()),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                if (preview.refreshed) {
                    Text(
                        text = stringResource(R.string.ux89_trans_delete_changed),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                Text(
                    text = stringResource(
                        if (preview.scope.includesFavorites) {
                            R.string.ux89_trans_delete_all_counts
                        } else {
                            R.string.ux89_trans_clear_unstarred_counts
                        },
                        preview.deletionCount,
                        preview.favoriteCount,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.ux89_trans_delete_scope),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmText = stringResource(R.string.common_delete),
        onConfirm = { onConfirm(preview) },
        confirmEnabled = !submitting && preview.deletionCount > 0,
        dismissText = if (submitting) null else stringResource(R.string.common_cancel),
        destructive = true,
    )
}

/**
 * 单条翻译历史卡片 — 设计图风格。
 *
 * 顶部:语言流向 chip + 相对时间 + 收藏星标
 * 中部:原 + 原文(单行省略)
 * 底部:译 + 译文(单行省略)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TranslateHistoryItemCard(
    item: TranslateViewModel.TranslateHistoryItem,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onReuseSource: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val timeText = formatHistoryTime(item.timestamp)

    Surface(
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
                onLongClick = {
                    copyToClipboard(
                        context,
                        localizedResources.getString(
                            R.string.translate_history_copy_format,
                            item.sourceText,
                            item.translatedText,
                        ),
                        R.string.translate_history_copied,
                    )
                },
            ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = MusePaddings.itemGap, vertical = MusePaddings.auxGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // 源 → 目标语言 chip
                Surface(
                    shape = MuseShapes.pill,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        // LAYOUT-01: 卡片内语言胶囊是行内短文本(行宽由内容决定,不取宽),限 1 行防逐字换行。
                        Text(
                            text = translateLanguageDisplay(item.sourceLanguage, stringResource(R.string.translate_source_auto)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                        Icon(
                            imageVector = MuseIcons.swapHorizontal,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconTiny),
                        )
                        Text(
                            text = translateLanguageDisplay(item.targetLanguage, stringResource(R.string.translate_source_auto)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    // LAYOUT-01: 时间标注是行尾定宽短文本,限 1 行,防止被收藏按钮挤成一列。
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    MuseTactileButton(
                        // §11-8: 单枚 star 图标 + tint + 底色三档表达选中态（无 starOutline 可用）。
                        icon = MuseIcons.star,
                        onClick = onToggleFavorite,
                        contentDescription = stringResource(
                            if (item.favorite) {
                                R.string.translate_page_favorite_remove
                            } else {
                                R.string.translate_page_favorite_add
                            },
                        ),
                        tint = favoriteStarTint(item.favorite),
                        // 已收藏给实心圆底，未收藏无底，色块差异比颜色差异更抗深浅主题漂移。
                        container = if (item.favorite) MuseIconContainer.Tonal else MuseIconContainer.None,
                        size = MuseIconSizes.touchTarget,
                        iconSize = MuseIconSizes.iconSmall,
                    )
                }
            }
            // 原 + 原文
            HistoryTextLine(
                label = stringResource(R.string.translate_page_history_source_short),
                text = item.sourceText,
            )
            // 译 + 译文
            HistoryTextLine(
                label = stringResource(R.string.translate_page_history_translated_short),
                text = item.translatedText,
            )
            Box(modifier = Modifier.align(Alignment.End)) {
                Ui107TranslationHistoryActions(onReuseSource, onDelete)
            }
        }
    }
}

/** 历史卡片内的"标签 + 内容"单行。 */
@Composable
private fun Ui107TranslationHistoryActions(onReuseSource: () -> Unit, onDelete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    MuseTactileButton(
        icon = MuseIcons.moreVertical,
        onClick = { expanded = true },
        contentDescription = stringResource(R.string.ui107_notes_translation_actions),
        size = MuseIconSizes.touchTarget,
    )
    MuseAnchoredMenu(expanded, { expanded = false }, alignEnd = true) {
        MuseListItem(
            headlineContent = { Text(stringResource(R.string.ui107_notes_translation_reuse)) },
            onClick = {
                expanded = false
                onReuseSource()
            },
        )
        MuseListItem(
            headlineContent = {
                Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
            },
            onClick = {
                expanded = false
                onDelete()
            },
        )
    }
}

@Composable
private fun HistoryTextLine(label: String, text: String) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        // LAYOUT-01: 「原文/译文」标签是行首定宽短词(剩余宽度归正文的 weight),限 1 行。
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
            maxLines = 1,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 格式化历史时间戳为相对时间。 */
@Composable
private fun formatHistoryTime(timestamp: Long): String {
    val now = System.currentTimeMillis()
    val diff = now - timestamp
    return when {
        diff < 60_000 -> stringResource(R.string.chat_list_time_just_now)
        diff < 60 * 60_000 -> stringResource(R.string.chat_list_time_minutes_ago, diff / 60_000)
        diff < 24 * 60 * 60_000 -> stringResource(R.string.chat_list_time_hours_ago, diff / (60 * 60_000))
        else -> MuseDateFormats.dateTimeShort().format(Date(timestamp))
    }
}
