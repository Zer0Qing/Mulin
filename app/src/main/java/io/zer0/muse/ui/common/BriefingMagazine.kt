package io.zer0.muse.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.labelSmallStrong

/** 杂志式栏目标签：小号、加粗、克制，用于「首篇」「导读」等编辑角色。 */
@Composable
internal fun BriefingOverline(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelSmallStrong,
        color = color,
    )
}

/** 墨色与浅灰两道细线，分隔报头与正文，给页面留出呼吸。 */
@Composable
internal fun BriefingDoubleRule(strong: Color, soft: Color, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        BriefingRule(strong)
        BriefingRule(soft)
    }
}

/** 未读圆点；未读状态仍由所在行的 stateDescription 表达。 */
@Composable
internal fun BriefingUnreadDot(modifier: Modifier = Modifier) {
    Box(modifier.size(MuseSpacing.smTight).background(MaterialTheme.accentColors.accent, CircleShape))
}

/** 署名与时间等元信息，空间不足时自然换行，不挤压标题。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BriefingByline(items: List<String>, color: Color, modifier: Modifier = Modifier) {
    val visible = items.filter { it.isNotBlank() }
    if (visible.isEmpty()) return
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
    ) {
        visible.forEachIndexed { index, item ->
            if (index > 0) {
                Text("·", style = MaterialTheme.typography.labelMedium, color = color)
            }
            Text(item, style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}
