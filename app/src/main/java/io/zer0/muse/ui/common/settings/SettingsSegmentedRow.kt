package io.zer0.muse.ui.common.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.theme.MusePaddings

/**
 * 带分段控件的设置项行 — 左侧图标 + 标题 + 副标题,下方嵌入 [MusePropertyOptions]。
 *
 * 用于聊天风格、语气、主题模式等需要在分组卡片内做单选的场景,
 * 统一分段控件与卡片其他行的视觉间距。
 *
 * @param icon 左侧图标
 * @param title 主标题
 * @param subtitle 副标题
 * @param options 选项文本列表
 * @param selectedIndex 当前选中索引
 * @param onSelectedChange 选中变更回调
 */
@Composable
fun SettingsSegmentedRow(
    icon: ImageVector? = null,
    title: String,
    /** 说明文案；null 表示不显示（标题已足够自解释时不要加）。 */
    subtitle: String? = null,
    options: List<String>,
    selectedIndex: Int,
    contentPadding: PaddingValues = MusePaddings.cardInner,
    onSelectedChange: (Int) -> Unit,
) {
    require(options.size in 2..MuseSettingsSizes.maxInlineSegmentedOptions)
    Column(
        modifier = Modifier.fillMaxWidth().padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.auxGap),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseSettingsSizes.leadingIconSize),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        MusePropertyOptions(
            title = title,
            options = options,
            selectedIndex = selectedIndex,
            onSelect = onSelectedChange,
        )
    }
}
