package io.zer0.muse.ui.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui106PermissionsHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
internal fun Ui106PermissionsStatus(title: String, detail: String? = null, hasError: Boolean = false) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics {
                heading()
                if (hasError) liveRegion = LiveRegionMode.Polite
            },
        )
        if (detail != null) {
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun Ui106PermissionsAction(title: String, icon: ImageVector, onClick: (() -> Unit)?) {
    MuseListItem(
        onClick = onClick,
        modifier = if (onClick != null) Modifier else Modifier.alpha(MuseAlpha.disabledContent).semantics { disabled() },
        minHeight = MusePaddings.touchTarget,
        headlineContent = { Text(title) },
        trailingContent = { Icon(icon, contentDescription = null) },
    )
}

@Composable
internal fun Ui106PermissionsChoice(title: String, selected: Boolean, onClick: () -> Unit, detail: String? = null) {
    var focused by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = MusePaddings.touchTarget)
            .clip(MuseShapes.small)
            .then(if (selected) Modifier.background(scheme.surfaceContainer) else Modifier)
            .then(if (focused) Modifier.border(MuseBorderWidth.hairline, scheme.primary, MuseShapes.small) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        MuseRadioIndicator(selected)
    }
}

@Composable
internal fun Ui106PermissionsSystemRow(title: String, detail: String, granted: Boolean?, onClick: () -> Unit) {
    MuseListItem(
        onClick = onClick,
        minHeight = MusePaddings.touchTarget,
        headlineContent = { Text(title) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                Text(
                    stringResource(
                        when (granted) {
                            true -> R.string.notif_listener_authorized
                            false -> R.string.notif_listener_unauthorized
                            null -> R.string.permission_check_in_progress
                        },
                    ),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(detail, style = MaterialTheme.typography.bodyMedium)
            }
        },
        trailingContent = { Icon(MuseIcons.externalLink, contentDescription = null) },
    )
}

internal fun ui106OpenPermissionsSettings(context: Context, intent: Intent, failure: String) {
    runCatching { context.startActivity(intent) }.onFailure {
        Logger.w("PermissionSettings", "Could not open system settings", it)
        MuseToast.show(failure)
    }
}
