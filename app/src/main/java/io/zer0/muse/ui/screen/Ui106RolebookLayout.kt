package io.zer0.muse.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard

@Composable
internal fun Ui106RolebookSummary(
    title: String,
    detail: String? = null,
    action: @Composable (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.largeCard,
        color = colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            action?.invoke()
        }
    }
}

@Composable
internal fun Ui106RolebookHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(start = MuseSpacing.md, top = MuseSpacing.lg, bottom = MuseSpacing.sm)
            .semantics { heading() },
    )
}

@Composable
internal fun Ui106RolebookResourceRow(
    title: String,
    onOpen: () -> Unit,
    openLabel: String,
    enabled: Boolean,
    detail: @Composable () -> Unit,
    controls: @Composable () -> Unit,
) {
    Column {
        MuseSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RectangleShape,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Row(
                modifier = Modifier.padding(end = MuseSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f)
                        .heightIn(min = MusePaddings.touchTarget)
                        .clickable(enabled = enabled, onClickLabel = openLabel, role = Role.Button, onClick = onOpen)
                        .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs, Alignment.CenterVertically),
                ) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    detail()
                }
                controls()
            }
        }
        MuseDivider(startIndent = MuseSettingsSizes.dividerIndentNoIcon)
    }
}
