package io.zer0.muse.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.desktoppet.DesktopPetSettings
import io.zer0.muse.desktoppet.DesktopPetState
import io.zer0.muse.desktoppet.PET_DEFAULT_DP
import io.zer0.muse.desktoppet.PetArtResult
import io.zer0.muse.desktoppet.PetArtStore
import io.zer0.muse.desktoppet.PetIdleMode
import io.zer0.muse.desktoppet.PetMotion
import io.zer0.muse.desktoppet.PetMotionOptions
import io.zer0.muse.desktoppet.PetSpriteView
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PetPreviewImage(state: DesktopPetState, modifier: Modifier, onReady: (PetSpriteView) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var view by remember { mutableStateOf<PetSpriteView?>(null) }
    LifecycleStartEffect(lifecycle) {
        view?.setHostVisible(true)
        onStopOrDispose { view?.setHostVisible(false) }
    }
    AndroidView(
        factory = { context ->
            PetSpriteView(context).apply {
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setHostVisible(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
                configure(state)
            }.also {
                view = it
                onReady(it)
            }
        },
        modifier = modifier,
        update = { it.configure(state) },
    )
}

@Composable
internal fun PetMotionCard(state: DesktopPetState, store: DesktopPetSettings) {
    var showMotions by rememberSaveable { mutableStateOf(false) }
    fun update(change: (PetMotionOptions) -> PetMotionOptions) {
        store.update { it.copy(motionOptions = change(it.motionOptions)) }
    }
    CardGroup {
        navigationItem(
            title = stringResource(R.string.desktop_pet_idle_motion),
            subtitle = stringResource(state.motionOptions.mode.labelRes()),
            onClick = { showMotions = true },
        )
        switchItem(
            title = stringResource(R.string.desktop_pet_enable_blink),
            checked = state.motionOptions.blink,
            enabled = PetMotion.BLINK in state.appearance.selectableMotions,
            onCheckedChange = { checked -> update { it.copy(blink = checked) } },
        )
        switchItem(
            title = stringResource(R.string.desktop_pet_click_wave),
            checked = state.motionOptions.clickWave,
            enabled = PetMotion.WAVE in state.appearance.selectableMotions,
            onCheckedChange = { checked -> update { it.copy(clickWave = checked) } },
        )
    }
    if (showMotions) PetMotionSheet(state, ::update, onDismiss = { showMotions = false })
}

@Composable
private fun PetMotionSheet(
    state: DesktopPetState,
    update: ((PetMotionOptions) -> PetMotionOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = state.motionOptions
    val available = PetMotion.entries.filter { it in state.appearance.selectableMotions }
    var preview by remember { mutableStateOf<PetSpriteView?>(null) }
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        scrollContent = false,
        headerContent = {
            Text(stringResource(R.string.desktop_pet_idle_motion), style = MaterialTheme.typography.titleMedium)
            Box(
                Modifier.fillMaxWidth().padding(top = MuseSpacing.sm)
                    .clip(MuseShapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                PetPreviewImage(state, Modifier.size(PET_DEFAULT_DP.dp + MuseSpacing.md)) { preview = it }
            }
        },
    ) {
        LazyColumn {
            items(PetIdleMode.entries, key = { it.key }) { mode ->
                PetChoiceRow(stringResource(mode.labelRes()), options.mode == mode) {
                    update { it.copy(mode = mode) }
                }
            }
            if (available.isEmpty()) {
                item {
                    Text(stringResource(R.string.desktop_pet_no_motion_art), Modifier.padding(MusePaddings.cardInner))
                }
            }
            items(available, key = { it.key }) { motion ->
                val label = stringResource(motion.labelRes())
                val choose = when (options.mode) {
                    PetIdleMode.QUIET -> Modifier.clickable { preview?.previewMotion(motion) }
                    PetIdleMode.RANDOM -> Modifier.toggleable(
                        value = motion in options.pool,
                        role = Role.Checkbox,
                        onValueChange = { include -> update { it.copy(pool = if (include) it.pool + motion else it.pool - motion) } },
                    )
                    PetIdleMode.FIXED -> Modifier.selectable(selected = options.fixed == motion, role = Role.RadioButton) {
                        update { it.copy(fixed = motion) }
                    }
                }
                val selected = when (options.mode) {
                    PetIdleMode.QUIET -> false
                    PetIdleMode.RANDOM -> motion in options.pool
                    PetIdleMode.FIXED -> options.fixed == motion
                }
                MuseListItem(
                    modifier = choose,
                    headlineContent = { Text(label) },
                    leadingContent = if (selected) {
                        { Icon(MuseIcons.check, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium)) }
                    } else {
                        null
                    },
                    trailingContent = {
                        MuseTactileButton(
                            icon = MuseIcons.play,
                            onClick = { preview?.previewMotion(motion) },
                            contentDescription = stringResource(R.string.desktop_pet_preview_motion_name, label),
                        )
                    },
                )
            }
        }
    }
}

@Composable
internal fun PetAppearanceCard(state: DesktopPetState, store: DesktopPetSettings) {
    var restorePrompt by rememberSaveable { mutableStateOf(false) }
    var frameToRemove by remember { mutableStateOf<PetMotion?>(null) }
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val art = remember(context) { PetArtStore(context.applicationContext) }
    var showFrames by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var targetMotion by rememberSaveable { mutableStateOf<PetMotion?>(null) }
    var expectedBase by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val motion = targetMotion
        val base = expectedBase
        picking = false
        targetMotion = null
        expectedBase = null
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val outcome = withContext(Dispatchers.IO) { art.importImage(uri, motion, base, store) }
                    val error = when (outcome) {
                        PetArtResult.SAVED -> null
                        PetArtResult.TOO_LARGE -> R.string.desktop_pet_art_too_large
                        PetArtResult.UNSUPPORTED -> R.string.desktop_pet_art_format
                        PetArtResult.UNAVAILABLE -> R.string.desktop_pet_art_unavailable
                    }
                    error?.let { MuseToast.show(resources.getString(it)) }
                } finally {
                    busy = false
                }
            }
        }
    }

    fun choose(motion: PetMotion?) {
        if (picking || busy) return
        targetMotion = motion
        expectedBase = state.appearance.base
        picking = true
        try {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (exception: RuntimeException) {
            picking = false
            targetMotion = null
            expectedBase = null
            Logger.w("DesktopPet", "The system image picker could not open", exception)
            MuseToast.show(resources.getString(R.string.desktop_pet_art_unavailable))
        }
    }

    CardGroup(title = { Text(stringResource(R.string.desktop_pet_appearance)) }) {
        navigationItem(
            title = stringResource(R.string.desktop_pet_choose_art),
            subtitle = stringResource(R.string.desktop_pet_art_format),
            enabled = !busy && !picking,
            onClick = { choose(null) },
        )
        if (state.appearance.base != null) {
            navigationItem(
                title = stringResource(R.string.desktop_pet_art_frames),
                subtitle = stringResource(R.string.desktop_pet_art_frame_count, state.appearance.frames.size),
                enabled = !busy && !picking,
                onClick = { showFrames = true },
            )
        }
        if (busy) content { MuseSpinner(Modifier.padding(MusePaddings.cardInner)) }
    }

    if (state.appearance.base != null) {
        CardGroup(modifier = Modifier.padding(top = MusePaddings.cardGap)) {
            destructiveItem(
                title = stringResource(R.string.desktop_pet_restore_art),
                enabled = !busy && !picking,
                onClick = { restorePrompt = true },
            )
        }
    }
    if (restorePrompt) {
        MuseDialog(
            title = stringResource(R.string.desktop_pet_restore_art),
            content = { Text(stringResource(R.string.settings_pet_restore_art_consequence)) },
            onDismissRequest = { restorePrompt = false },
            onDismiss = { restorePrompt = false },
            dismissText = stringResource(R.string.common_cancel),
            confirmText = stringResource(R.string.desktop_pet_restore_art),
            destructive = true,
            onConfirm = {
                restorePrompt = false
                scope.launch {
                    if (!withContext(Dispatchers.IO) { art.restore(store) }) {
                        MuseToast.show(resources.getString(R.string.desktop_pet_art_save_failed))
                    }
                }
            },
        )
    }

    if (showFrames && state.appearance.base != null) {
        PetChoiceSheet(stringResource(R.string.desktop_pet_art_frames), onDismiss = { showFrames = false }) {
            items(PetMotion.entries, key = { it.key }) { motion ->
                val added = motion in state.appearance.frames
                val label = stringResource(motion.labelRes())
                MuseListItem(
                    onClick = if (busy || picking) null else { { choose(motion) } },
                    headlineContent = { Text(label) },
                    supportingContent = {
                        Text(stringResource(if (added) R.string.desktop_pet_art_frame_added else R.string.desktop_pet_art_frame_pick))
                    },
                    trailingContent = if (added) {
                        {
                            MuseTactileButton(
                                icon = MuseIcons.x,
                                contentDescription = stringResource(R.string.desktop_pet_art_frame_remove, label),
                                tint = MaterialTheme.colorScheme.error,
                                enabled = !busy && !picking,
                                onClick = { frameToRemove = motion },
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
    frameToRemove?.let { motion ->
        val title = stringResource(R.string.desktop_pet_art_frame_remove, stringResource(motion.labelRes()))
        MuseDialog(
            title = title,
            content = { Text(stringResource(R.string.settings_pet_remove_frame_consequence)) },
            onDismissRequest = { frameToRemove = null },
            onDismiss = { frameToRemove = null },
            dismissText = stringResource(R.string.common_cancel),
            confirmText = stringResource(R.string.common_delete),
            destructive = true,
            onConfirm = {
                frameToRemove = null
                scope.launch {
                    if (!withContext(Dispatchers.IO) { art.removeFrame(motion, store) }) {
                        MuseToast.show(resources.getString(R.string.desktop_pet_art_save_failed))
                    }
                }
            },
        )
    }
}

private fun PetIdleMode.labelRes(): Int = when (this) {
    PetIdleMode.QUIET -> R.string.desktop_pet_idle_quiet
    PetIdleMode.RANDOM -> R.string.desktop_pet_idle_random
    PetIdleMode.FIXED -> R.string.desktop_pet_idle_fixed
}

private fun PetMotion.labelRes(): Int = when (this) {
    PetMotion.BLINK -> R.string.desktop_pet_pose_blink
    PetMotion.WAVE -> R.string.desktop_pet_pose_wave
    PetMotion.LISTEN -> R.string.desktop_pet_pose_listen
    PetMotion.IDEA -> R.string.desktop_pet_pose_idea
    PetMotion.STRETCH -> R.string.desktop_pet_pose_stretch
    PetMotion.TIPTOE -> R.string.desktop_pet_pose_tiptoe
}
