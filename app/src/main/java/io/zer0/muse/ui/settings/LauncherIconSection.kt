package io.zer0.muse.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.zer0.muse.R
import io.zer0.muse.launcher.LauncherIcon
import io.zer0.muse.launcher.LauncherIconManager
import io.zer0.muse.launcher.LauncherIconSelection
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LauncherIconSection() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var selection by remember { mutableStateOf<LauncherIconSelection?>(null) }
    var updating by remember { mutableStateOf(false) }

    fun update(icon: LauncherIcon?) {
        if (updating || (icon != null && icon == selection?.icon && selection?.failed == false)) return
        updating = true
        scope.launch {
            try {
                selection = withContext(Dispatchers.IO) {
                    if (icon == null) LauncherIconManager.restore(context) else LauncherIconManager.select(context, icon)
                }
            } finally {
                updating = false
            }
        }
    }

    LifecycleResumeEffect(context) {
        update(icon = null)
        onPauseOrDispose {}
    }

    CardGroup(title = { Text(stringResource(R.string.settings_launcher_icon_title)) }) {
        content(key = "launcher_icon_options") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MuseSpacing.sm)
                    .selectableGroup(),
            ) {
                LauncherIcon.entries.sortedBy { it != LauncherIcon.OriginalLeaf }.chunked(2).forEach { icons ->
                    Row(Modifier.fillMaxWidth()) {
                        icons.forEach { icon ->
                            LauncherIconOption(
                                icon = icon,
                                selected = icon == selection?.icon,
                                enabled = !updating && selection != null,
                                onSelect = { update(icon) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }

    if (selection?.failed == true) {
        Text(
            text = stringResource(R.string.settings_launcher_icon_change_failed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun LauncherIconOption(
    icon: LauncherIcon,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (label, preview) = when (icon) {
        LauncherIcon.OriginalLeaf -> R.string.settings_launcher_icon_original_leaf to R.mipmap.ic_launcher_foreground
        LauncherIcon.MorningDew -> R.string.settings_launcher_icon_morning_dew to R.drawable.mulin_icon_morning_dew_preview
        LauncherIcon.ForestEar -> R.string.settings_launcher_icon_forest_ear to R.drawable.mulin_icon_forest_ear_preview
        LauncherIcon.XiaomuSilhouette ->
            R.string.settings_launcher_icon_xiaomu_silhouette to R.drawable.mulin_icon_xiaomu_silhouette_preview
        LauncherIcon.XiaomuPortrait ->
            R.string.settings_launcher_icon_xiaomu_portrait to R.drawable.mulin_icon_xiaomu_portrait_preview
    }

    Box(
        modifier = modifier
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(MuseSpacing.sm),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (icon == LauncherIcon.OriginalLeaf) {
                SettingsBrandMark(Modifier.size(MuseIconSizes.iconEmpty))
            } else {
                Image(painterResource(preview), contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconEmpty))
            }
            Text(
                text = stringResource(label),
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
            )
        }
        Box(Modifier.align(Alignment.TopEnd).clearAndSetSemantics {}) {
            MuseRadioIndicator(selected)
        }
    }
}
