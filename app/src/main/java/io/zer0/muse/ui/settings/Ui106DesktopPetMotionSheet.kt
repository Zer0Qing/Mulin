package io.zer0.muse.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.desktoppet.DesktopPetSettings
import io.zer0.muse.desktoppet.DesktopPetState
import io.zer0.muse.desktoppet.PET_DEFAULT_DP
import io.zer0.muse.desktoppet.PetIdleMode
import io.zer0.muse.desktoppet.PetMotion
import io.zer0.muse.desktoppet.PetMotionOptions
import io.zer0.muse.desktoppet.PetSpriteView
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors

@Composable
internal fun Ui106DesktopPetMotionSheet(
    state: DesktopPetState,
    store: DesktopPetSettings,
    onDismiss: () -> Unit,
) {
    val options = state.motionOptions
    val previewOrder = listOf(PetMotion.WAVE, PetMotion.LISTEN) + PetMotion.entries
    val motions = previewOrder.distinct().filter { it in state.appearance.selectableMotions }
    var preview by remember { mutableStateOf<PetSpriteView?>(null) }
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    val description = state.appearance.description(LocalResources.current)

    fun update(change: (PetMotionOptions) -> PetMotionOptions) {
        if (!store.update { it.copy(motionOptions = change(it.motionOptions)) }) MuseToast.show(saveFailure)
    }

    MuseBottomSheet(
        onDismissRequest = onDismiss,
        scrollContent = false,
        headerContent = {
            Text(stringResource(R.string.ui106_looks_pet_motion), style = MaterialTheme.typography.titleMedium)
        },
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val previewSize = minOf(PET_DEFAULT_DP.dp + MuseSpacing.md, maxWidth, maxHeight / 3)
            Column {
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .padding(bottom = MuseSpacing.sm)
                        .clip(MuseShapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable(
                            enabled = preview != null,
                            role = Role.Button,
                            onClickLabel = stringResource(R.string.desktop_pet_try_motion),
                        ) {
                            preview?.clickMotion(feedbackIfQuiet = true)
                        }
                        .semantics { contentDescription = description }
                        .padding(MuseSpacing.sm),
                    contentAlignment = Alignment.Center,
                ) {
                    PetPreviewImage(state, Modifier.size(previewSize)) { preview = it }
                }
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    item(key = "idle_mode") {
                        CardGroup {
                            content {
                                SettingsSegmentedRow(
                                    title = stringResource(R.string.desktop_pet_idle_motion),
                                    options = PetIdleMode.entries.map { stringResource(it.ui106LooksLabel()) },
                                    selectedIndex = options.mode.ordinal,
                                    onSelectedChange = { index -> update { it.copy(mode = PetIdleMode.entries[index]) } },
                                )
                            }
                        }
                    }
                    if (motions.isEmpty()) {
                        item(key = "no_art") {
                            Text(stringResource(R.string.desktop_pet_no_motion_art), Modifier.padding(MusePaddings.cardInner))
                        }
                    }
                    items(motions, key = { it.key }) { motion ->
                        val play = preview?.let { view -> { view.previewMotion(motion) } }
                        Ui106PetMotionRow(
                            motion = motion,
                            options = options,
                            onPlay = play,
                            update = ::update,
                        )
                    }
                    item(key = "motion_triggers") {
                        CardGroup {
                            switchItem(
                                title = stringResource(R.string.desktop_pet_enable_blink),
                                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                                checked = options.blink,
                                enabled = PetMotion.BLINK in motions,
                                onCheckedChange = { checked -> update { it.copy(blink = checked) } },
                            )
                            switchItem(
                                title = stringResource(R.string.desktop_pet_click_wave),
                                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                                checked = options.clickWave,
                                enabled = PetMotion.WAVE in motions,
                                onCheckedChange = { checked -> update { it.copy(clickWave = checked) } },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Ui106PetMotionRow(
    motion: PetMotion,
    options: PetMotionOptions,
    onPlay: (() -> Unit)?,
    update: ((PetMotionOptions) -> PetMotionOptions) -> Unit,
) {
    val label = stringResource(motion.ui106LooksLabel())
    val selected = when (options.mode) {
        PetIdleMode.QUIET -> false
        PetIdleMode.RANDOM -> motion in options.pool
        PetIdleMode.FIXED -> options.fixed == motion
    }
    val choose = when (options.mode) {
        PetIdleMode.QUIET -> Modifier.clickable(enabled = onPlay != null, role = Role.Button) { onPlay?.invoke() }
        PetIdleMode.RANDOM -> Modifier.toggleable(value = selected, role = Role.Checkbox) { include ->
            update { it.copy(pool = if (include) it.pool + motion else it.pool - motion) }
        }
        PetIdleMode.FIXED -> Modifier.selectable(selected = selected, role = Role.RadioButton) {
            update { it.copy(fixed = motion) }
        }
    }
    MuseListItem(
        modifier = choose,
        minHeight = MusePaddings.touchTarget,
        headlineContent = { Text(label) },
        leadingContent = {
            Box(Modifier.size(MuseIconSizes.iconMedium), contentAlignment = Alignment.Center) {
                when (options.mode) {
                    PetIdleMode.QUIET -> Icon(MuseIcons.play, contentDescription = null)
                    PetIdleMode.RANDOM -> MuseCheckbox(selected, onCheckedChange = null)
                    PetIdleMode.FIXED -> if (selected) {
                        Icon(MuseIcons.check, contentDescription = null, tint = MaterialTheme.accentColors.accent)
                    }
                }
            }
        },
        trailingContent = if (options.mode == PetIdleMode.QUIET) null else {
            {
                MuseTactileButton(
                    icon = MuseIcons.play,
                    enabled = onPlay != null,
                    onClick = { onPlay?.invoke() },
                    contentDescription = stringResource(R.string.desktop_pet_preview_motion_name, label),
                )
            }
        },
    )
}

internal fun PetIdleMode.ui106LooksLabel(): Int = when (this) {
    PetIdleMode.QUIET -> R.string.desktop_pet_idle_quiet
    PetIdleMode.RANDOM -> R.string.desktop_pet_idle_random
    PetIdleMode.FIXED -> R.string.desktop_pet_idle_fixed
}

private fun PetMotion.ui106LooksLabel(): Int = when (this) {
    PetMotion.BLINK -> R.string.desktop_pet_pose_blink
    PetMotion.WAVE -> R.string.desktop_pet_pose_wave
    PetMotion.LISTEN -> R.string.desktop_pet_pose_listen
    PetMotion.IDEA -> R.string.desktop_pet_pose_idea
    PetMotion.STRETCH -> R.string.desktop_pet_pose_stretch
    PetMotion.TIPTOE -> R.string.desktop_pet_pose_tiptoe
}
