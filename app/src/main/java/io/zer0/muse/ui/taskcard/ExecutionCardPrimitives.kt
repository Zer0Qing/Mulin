package io.zer0.muse.ui.taskcard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes

/**
 * 任务进度、委派链路、子任务列表与团队回执共享的统一卡片原语。
 *
 * 收口外框圆角、发丝描边、标题行与窄屏自适应审批按钮行，避免多套执行卡片各自漂移。
 */
@Composable
internal fun ExecutionCardSurface(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
        color = colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            content = content,
        )
    }
}

@Composable
internal fun ExecutionCardHeader(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconMedium),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke(this)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExecutionApprovalButtonRow(
    rejectText: String,
    approveText: String,
    onReject: () -> Unit,
    onApprove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        MuseCapsuleButton(
            text = rejectText,
            onClick = onReject,
            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
            variant = IosCapsuleButtonVariant.Secondary,
            fillWidth = false,
        )
        MuseCapsuleButton(
            text = approveText,
            onClick = onApprove,
            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
            variant = IosCapsuleButtonVariant.Primary,
            fillWidth = false,
        )
    }
}
