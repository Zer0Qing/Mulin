package io.zer0.muse.ui.artifact

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.WORKSPACE_FILE_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.WorkspaceFileArtifact
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.screen.HtmlPreviewScreen
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard

@Composable
internal fun Ui106LibraryArtifactCard(
    artifact: ArtifactEntity,
    sessionTitle: String?,
    age: String,
    featured: Boolean,
    onClick: () -> Unit,
    trailingAction: @Composable () -> Unit,
) {
    val fileName = remember(artifact) {
        if (artifact.type == WORKSPACE_FILE_ARTIFACT_TYPE) {
            WorkspaceFileArtifact.decode(artifact.content)?.fileName?.takeUnless { it == artifact.title }
        } else {
            null
        }
    }
    val colors = MaterialTheme.colorScheme
    MuseSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = if (featured) MuseShapes.largeCard else MuseShapes.small,
        color = if (featured) colors.surfaceContainer else colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .padding(if (featured) MusePaddings.cardInnerSpaced else MusePaddings.cardInner),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Icon(
                imageVector = artifactTypeIcon(artifact.type, artifact.language),
                contentDescription = null,
                modifier = Modifier.size(if (featured) MuseIconSizes.iconLarge else MuseIconSizes.iconMedium),
                tint = colors.onSurfaceVariant,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                if (featured) {
                    Text(
                        text = stringResource(R.string.ui106_files_recent_artifact),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                Text(
                    text = artifact.title.ifBlank { stringResource(R.string.artifact_untitled) },
                    style = if (featured) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    maxLines = if (featured) 3 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(artifactMetaLabel(artifact.type, artifact.language), fileName, sessionTitle, age)
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            trailingAction()
        }
    }
}

@Composable
internal fun Ui106LibraryWebPreview(
    artifact: ArtifactEntity,
    language: String,
    onDismiss: () -> Unit,
    onOpenOrigin: (() -> Unit)?,
    versionLabel: String? = null,
    onOpenVersions: (() -> Unit)? = null,
    onUseDraft: (() -> Unit)? = null,
    creatingDraft: Boolean = false,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        HtmlPreviewScreen(
            html = artifact.content,
            title = artifact.title,
            language = language,
            onBack = onDismiss,
            onOpenOrigin = onOpenOrigin,
            versionLabel = versionLabel,
            onOpenVersions = onOpenVersions,
            onUseDraft = onUseDraft,
            creatingDraft = creatingDraft,
        )
    }
}
