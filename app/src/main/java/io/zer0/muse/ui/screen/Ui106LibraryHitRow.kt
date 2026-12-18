package io.zer0.muse.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.R
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui106LibraryHitRow(hit: LibraryHit, onClick: () -> Unit) {
    val icon = when (hit.kind) {
        LibraryHitKind.MATERIAL -> MuseIcons.inbox
        LibraryHitKind.RECEIPT -> MuseIcons.note
        LibraryHitKind.CHECKLIST -> MuseIcons.check
        LibraryHitKind.KNOWLEDGE -> MuseIcons.book
        LibraryHitKind.SCHEDULED_TASK -> MuseIcons.clock
        LibraryHitKind.EXTERNAL_PLUGIN, LibraryHitKind.PROVIDER_PLUGIN -> MuseIcons.puzzle
        LibraryHitKind.TOOL -> MuseIcons.wand
        LibraryHitKind.MEMORY -> MuseIcons.book
        LibraryHitKind.FILE -> MuseIcons.folder
        LibraryHitKind.PLAN -> MuseIcons.check
        LibraryHitKind.FAVORITE -> MuseIcons.star
        LibraryHitKind.FEATURE -> MuseIcons.wand
    }
    MuseSurface(
        onClick = onClick,
        shape = MuseShapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget)
                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Text(
                    highlightKnowledgeTerms(hit.title.ifBlank { stringResource(hit.kind.label) }, hit.terms),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hit.preview.isNotBlank()) {
                    Text(
                        highlightKnowledgeTerms(hit.preview, hit.terms),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (hit.path.isNotBlank() || hit.source.isNotBlank()) {
                    val location = if (hit.source.isNotBlank() && hit.path.isNotBlank()) {
                        stringResource(R.string.material_archive_source_entry, hit.source, hit.path)
                    } else {
                        hit.path.ifBlank { hit.source }
                    }
                    Text(
                        location,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                MuseIcons.chevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
        }
    }
}
