package io.zer0.muse.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.zer0.common.FileSizeFormatter
import io.zer0.muse.R
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill

@Composable
internal fun Ui106StorageUsage(database: Long?, cache: Long?, measuring: Boolean) {
    val total = if (database != null && cache != null) database + cache else null
    val unavailable = stringResource(R.string.ui106_safety_unavailable)
    CardGroup {
        content {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MuseSpacing.lg)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(stringResource(R.string.ui106_safety_measured_storage), style = MaterialTheme.typography.titleSmall)
                if (measuring && total == null) {
                    Text(stringResource(R.string.ui106_safety_reading_storage), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(
                        total?.let { FileSizeFormatter.format(it) } ?: unavailable,
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    if (total != null && total > 0L && database != null && cache != null) {
                        Row(Modifier.fillMaxWidth().height(MuseSpacing.sm).clip(MuseShapes.pill)) {
                            if (database > 0L) {
                                Box(Modifier.weight((database.toDouble() / total).toFloat())
                                    .height(MuseSpacing.sm).background(MaterialTheme.colorScheme.onSurface))
                            }
                            if (cache > 0L) {
                                Box(Modifier.weight((cache.toDouble() / total).toFloat())
                                    .height(MuseSpacing.sm).background(MaterialTheme.colorScheme.outline))
                            }
                        }
                    }
                    Ui106StorageStat(
                        stringResource(R.string.storage_db_size),
                        database?.let { FileSizeFormatter.format(it) } ?: unavailable,
                        marker = MaterialTheme.colorScheme.onSurface.takeIf { total != null && total > 0L },
                    )
                    Ui106StorageStat(
                        stringResource(R.string.storage_cache_size),
                        cache?.let { FileSizeFormatter.format(it) } ?: unavailable,
                        marker = MaterialTheme.colorScheme.outline.takeIf { total != null && total > 0L },
                    )
                }
            }
        }
    }
}

@Composable
internal fun Ui106StorageStat(label: String, value: String, marker: Color? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (marker != null) {
            Box(Modifier.size(MuseSpacing.sm).clip(MuseShapes.pill).background(marker))
        }
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.titleSmall,
        )
    }
}
