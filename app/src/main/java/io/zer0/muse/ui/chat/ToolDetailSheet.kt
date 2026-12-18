package io.zer0.muse.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.labelMediumStrong
import kotlinx.coroutines.launch

/** 工具详情视口尺寸。 */
internal object ToolDetailViewport {
    /** 气泡内展开结果的有界视口高度；超出后只组合可见分块。 */
    val inlineResultMaxHeight: Dp = 240.dp
}

/**
 * 有界高度内的惰性分块文本：每块是独立 Text 条目，LazyColumn 只组合可见分块。
 * 调用方必须给出有界高度（如 heightIn(max = ...)）。
 */
@Composable
internal fun ToolChunkedText(
    text: String,
    hasFailed: Boolean,
    modifier: Modifier = Modifier,
) {
    val chunks = remember(text) { ToolDetailChunks.chunk(text) }
    LazyColumn(modifier = modifier) {
        items(count = chunks.size, key = { index -> index }) { index ->
            ToolChunkText(
                chunk = chunks[index],
                hasFailed = hasFailed,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 各分块共用一张底卡，只有可见分组的首尾留白、收圆与描边。 */
private fun Modifier.chunkPanel(index: Int, lastIndex: Int, color: Color, borderColor: Color): Modifier {
    val corners = MuseShapes.medium
    val flat = CornerSize(0.dp)
    val shape = corners.copy(
        topStart = if (index == 0) corners.topStart else flat,
        topEnd = if (index == 0) corners.topEnd else flat,
        bottomStart = if (index == lastIndex) corners.bottomStart else flat,
        bottomEnd = if (index == lastIndex) corners.bottomEnd else flat,
    )
    return fillMaxWidth()
        .background(color, shape)
        .drawBehind {
            val strokePx = MuseBorderWidth.hairline.toPx()
            val half = strokePx / 2f
            drawLine(borderColor, Offset(half, 0f), Offset(half, size.height), strokePx)
            drawLine(borderColor, Offset(size.width - half, 0f), Offset(size.width - half, size.height), strokePx)
            if (index == 0) drawLine(borderColor, Offset(0f, half), Offset(size.width, half), strokePx)
            if (index == lastIndex) drawLine(borderColor, Offset(0f, size.height - half), Offset(size.width, size.height - half), strokePx)
        }
        .padding(
            start = MuseSpacing.md,
            end = MuseSpacing.md,
            top = if (index == 0) MuseSpacing.sm else 0.dp,
            bottom = if (index == lastIndex) MuseSpacing.sm else 0.dp,
        )
}

/** 单个分块文本；等宽字体，失败态用 error 色。 */
@Composable
internal fun ToolChunkText(
    chunk: String,
    hasFailed: Boolean,
    modifier: Modifier = Modifier,
) {
    SelectionContainer(modifier = modifier) {
        Text(
            text = chunk,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = if (hasFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(ToolDetailTags.CHUNK),
        )
    }
}

/** 展开态里打开完整参数/结果面板的入口。 */
@Composable
internal fun ToolDetailEntry(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.chat_tool_detail_open)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MusePaddings.touchTarget)
            .clip(MuseShapes.small)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(horizontal = MuseSpacing.xs)
            .testTag(ToolDetailTags.DETAIL_ENTRY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = MuseIcons.chevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconTiny),
        )
    }
}

/**
 * 工具详情底部面板：完整脱敏参数与完整结果。
 *
 * 两个分区共用一条 LazyColumn（有界于面板高度），每个分块独立组合并可单独复制全文；
 * 传入的 [arguments] / [result] 必须已脱敏。
 */
@Composable
internal fun ToolDetailSheet(
    title: String,
    arguments: String,
    result: String,
    hasFailed: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val argChunks = remember(arguments) {
        if (arguments.isBlank()) emptyList() else ToolDetailChunks.chunk(arguments)
    }
    val resultChunks = remember(result) {
        if (result.isBlank()) emptyList() else ToolDetailChunks.chunk(result)
    }
    val chunkBackground = MaterialTheme.colorScheme.surfaceContainer
    val chunkBorder = MaterialTheme.colorScheme.outlineVariant
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        scrollContent = false,
        paneTitle = title,
        headerContent = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = MuseSpacing.sm)
                    .semantics { heading() }
                    .testTag(ToolDetailTags.SHEET_TITLE),
            )
        },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            contentPadding = PaddingValues(bottom = MuseSpacing.sm),
        ) {
            if (argChunks.isNotEmpty()) {
                item(key = "receipt-args-header") {
                    ToolDetailSectionHeader(
                        title = stringResource(R.string.chat_tool_detail_args),
                        copyDescription = stringResource(R.string.chat_tool_detail_copy_args),
                        copyTag = ToolDetailTags.COPY_ARGS,
                        onCopy = { scope.launch { copyChatText(context, arguments) } },
                        modifier = Modifier.padding(top = MuseSpacing.xs),
                    )
                }
                items(count = argChunks.size, key = { index -> "receipt-args-$index" }) { index ->
                    ToolChunkText(
                        chunk = argChunks[index],
                        hasFailed = false,
                        modifier = Modifier.chunkPanel(index, argChunks.lastIndex, chunkBackground, chunkBorder),
                    )
                }
            }
            if (resultChunks.isNotEmpty()) {
                item(key = "receipt-result-header") {
                    ToolDetailSectionHeader(
                        title = stringResource(R.string.chat_tool_result),
                        copyDescription = stringResource(R.string.chat_tool_detail_copy_result),
                        copyTag = ToolDetailTags.COPY_RESULT,
                        onCopy = { scope.launch { copyChatText(context, result) } },
                        modifier = Modifier.padding(top = MuseSpacing.md),
                    )
                }
                items(count = resultChunks.size, key = { index -> "receipt-result-$index" }) { index ->
                    ToolChunkText(
                        chunk = resultChunks[index],
                        hasFailed = hasFailed,
                        modifier = Modifier.chunkPanel(index, resultChunks.lastIndex, chunkBackground, chunkBorder),
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolDetailSectionHeader(
    title: String,
    copyDescription: String,
    copyTag: String,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMediumStrong,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        io.zer0.muse.ui.common.form.MuseTextAction(
            text = stringResource(R.string.common_copy),
            onClick = onCopy,
            modifier = Modifier.heightIn(min = MusePaddings.touchTarget)
                .semantics { contentDescription = copyDescription }
                .testTag(copyTag),
        )
    }
}
