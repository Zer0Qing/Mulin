package io.zer0.muse.ui.settings

import android.content.ComponentName
import android.content.Intent
import android.graphics.Point
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.desktoppet.DesktopPetService
import io.zer0.muse.desktoppet.DesktopPetSettings
import io.zer0.muse.desktoppet.DesktopPetState
import io.zer0.muse.desktoppet.PET_MAX_DP
import io.zer0.muse.desktoppet.PET_MAX_SHORTCUTS
import io.zer0.muse.desktoppet.PET_MIN_DP
import io.zer0.muse.desktoppet.PetAction
import io.zer0.muse.desktoppet.PetLauncherTarget
import io.zer0.muse.desktoppet.PetPlacement
import io.zer0.muse.desktoppet.PetSpriteView
import io.zer0.muse.desktoppet.petLauncherTargets
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal enum class DesktopPetSection { ENABLE, SIZE, ACTION, SHORTCUTS, APPEARANCE }

// Section ordinals are part of the existing route. The controls have independent stable anchors.
internal val DesktopPetSection.searchTarget: SettingsSearchFocus?
    get() = when (this) {
        DesktopPetSection.SIZE -> SettingsSearchFocus.PetSize
        DesktopPetSection.APPEARANCE -> SettingsSearchFocus.PetAppearance
        DesktopPetSection.SHORTCUTS -> SettingsSearchFocus.PetShortcuts
        DesktopPetSection.ENABLE, DesktopPetSection.ACTION -> null
    }

private enum class PermissionPurpose { ENABLE, PICK_APP }

@Composable
internal fun DesktopPetPage(section: DesktopPetSection?, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val store = remember(context) { DesktopPetSettings.get(context) }
    val state by store.state.collectAsStateWithLifecycle()
    val serviceStart by DesktopPetService.startState.collectAsStateWithLifecycle()
    var hasPermission by remember(context) { mutableStateOf(Settings.canDrawOverlays(context)) }
    var permissionPurpose by rememberSaveable { mutableStateOf<PermissionPurpose?>(null) }
    var showActions by rememberSaveable { mutableStateOf(false) }
    var draftActions by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var draftTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var draftTargetLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var showApps by rememberSaveable { mutableStateOf(false) }
    var showMotion by rememberSaveable { mutableStateOf(false) }
    var appQueryFailed by remember { mutableStateOf(false) }
    var appQueries by remember { mutableIntStateOf(0) }
    var targets by remember { mutableStateOf<List<PetLauncherTarget>?>(null) }

    fun enablePet() {
        DesktopPetService.enable(context)
        hasPermission = Settings.canDrawOverlays(context)
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        hasPermission = Settings.canDrawOverlays(context)
        val purpose = permissionPurpose
        permissionPurpose = null
        if (hasPermission) {
            when (purpose) {
                PermissionPurpose.ENABLE -> enablePet()
                PermissionPurpose.PICK_APP -> showApps = true
                null -> Unit
            }
        }
    }

    fun requestPermission(purpose: PermissionPurpose) {
        if (permissionPurpose != null) return
        if (Settings.canDrawOverlays(context)) {
            hasPermission = true
            when (purpose) {
                PermissionPurpose.ENABLE -> enablePet()
                PermissionPurpose.PICK_APP -> showApps = true
            }
            return
        }
        permissionPurpose = purpose
        try {
            permissionLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.packageName, null)),
            )
        } catch (exception: RuntimeException) {
            permissionPurpose = null
            Logger.w("DesktopPet", "Could not open the overlay permission settings", exception)
            MuseToast.show(resources.getString(R.string.desktop_pet_permission_unavailable))
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasPermission = Settings.canDrawOverlays(context)
        if (!hasPermission) {
            showApps = false
            if (store.state.value.enabled) DesktopPetService.disable(context)
        }
        appQueries++
    }
    LaunchedEffect(hasPermission, showApps, state.target, appQueries, resources) {
        appQueryFailed = false
        targets = if (hasPermission && (showApps || state.target != null)) {
            try {
                withContext(Dispatchers.IO) { context.petLauncherTargets() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: RuntimeException) {
                Logger.w("DesktopPet", "Could not list launchable apps", exception)
                appQueryFailed = true
                null
            }
        } else {
            null
        }
    }

    val appSummary = targets?.firstOrNull { it.component == state.target }?.label
        ?: if (targets != null || appQueryFailed) stringResource(R.string.desktop_pet_target_unavailable) else null
    val shortcutsTitle = stringResource(R.string.desktop_pet_shortcuts)
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    val updatePlacement: (PetPlacement) -> Unit = { placement ->
        if (!store.update { it.copy(placement = placement) }) MuseToast.show(saveFailure)
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.desktop_pet_title),
        onBack = onBack,
        focusItemIndex = when (section) {
            DesktopPetSection.ENABLE, DesktopPetSection.SIZE -> 0
            DesktopPetSection.APPEARANCE -> 1
            DesktopPetSection.ACTION, DesktopPetSection.SHORTCUTS -> 2
            null -> null
        },
    ) {
        item(key = "pet_display") {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSettingsSizes.groupGap)) {
                CardGroup {
                    content(key = "pet_stage") {
                        Column(
                            modifier = Modifier.padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            Text(
                                stringResource(state.appearance.nameRes),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            PetPreview(state, updatePlacement)
                        }
                    }
                }
                CardGroup(title = { Text(stringResource(R.string.settings_paper_display)) }) {
                    val startFailed = serviceStart == DesktopPetService.StartState.FAILED ||
                        (state.enabled && serviceStart == DesktopPetService.StartState.DEFERRED)
                    switchItem(
                        title = stringResource(R.string.desktop_pet_show),
                        icon = MuseIcons.sparkle,
                        subtitle = when {
                            !hasPermission -> stringResource(R.string.desktop_pet_permission, stringResource(R.string.app_name))
                            serviceStart == DesktopPetService.StartState.STARTING ->
                                stringResource(R.string.ui106_looks_pet_starting)
                            serviceStart == DesktopPetService.StartState.RUNNING && state.enabled ->
                                stringResource(R.string.ui106_looks_pet_running)
                            startFailed -> stringResource(R.string.desktop_pet_start_failed)
                            else -> null
                        },
                        checked = state.enabled && hasPermission,
                        enabled = serviceStart != DesktopPetService.StartState.STARTING && permissionPurpose == null,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                        onCheckedChange = { enabled ->
                            if (enabled) requestPermission(PermissionPurpose.ENABLE) else DesktopPetService.disable(context)
                        },
                    )
                    if (hasPermission && startFailed) {
                        actionItem(title = stringResource(R.string.common_retry), onClick = ::enablePet)
                    }
                    content(key = "pet_size") {
                        SettingsSliderRow(
                            title = stringResource(R.string.desktop_pet_size),
                            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.PetSize),
                            value = state.sizeDp.toFloat(),
                            valueRange = PET_MIN_DP.toFloat()..PET_MAX_DP.toFloat(),
                            steps = PET_MAX_DP - PET_MIN_DP - 1,
                            valueText = stringResource(R.string.desktop_pet_size_value, state.sizeDp),
                            onValueChange = { size ->
                                val selected = size.roundToInt().coerceIn(PET_MIN_DP, PET_MAX_DP)
                                if (!store.update { it.copy(sizeDp = selected) }) MuseToast.show(saveFailure)
                            },
                        )
                    }
                    content(key = "pet_dock") {
                        SettingsSegmentedRow(
                            title = stringResource(R.string.ui106_looks_pet_dock),
                            options = listOf(
                                stringResource(R.string.ui106_looks_left),
                                stringResource(R.string.ui106_looks_right),
                            ),
                            selectedIndex = if (state.placement.right) 1 else 0,
                            onSelectedChange = { index -> updatePlacement(state.placement.copy(right = index == 1)) },
                        )
                    }
                }
            }
        }
        item(key = "pet_appearance") { PetAppearanceCard(state, store) }
        item(key = "pet_shortcuts") {
            CardGroup(title = { Text(stringResource(R.string.ui106_looks_pet_interaction)) }) {
                navigationItem(
                    key = "pet_motion",
                    title = stringResource(R.string.ui106_looks_pet_motion),
                    subtitle = stringResource(state.motionOptions.mode.ui106LooksLabel()),
                    icon = MuseIcons.play,
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    onClick = { showMotion = true },
                )
                navigationItem(
                    title = shortcutsTitle,
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.PetShortcuts),
                    subtitle = stringResource(R.string.desktop_pet_shortcut_count, state.shortcuts.size, PET_MAX_SHORTCUTS),
                    icon = MuseIcons.layoutColumns,
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    onClick = {
                        draftActions = ArrayList(state.shortcuts.map { it.key })
                        draftTarget = state.target?.flattenToString()
                        draftTargetLabel = appSummary
                        showActions = true
                    },
                )
                if (PetAction.APP in state.shortcuts) {
                    navigationItem(
                        title = stringResource(R.string.desktop_pet_choose_app),
                        subtitle = appSummary,
                        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                        onClick = { requestPermission(PermissionPurpose.PICK_APP) },
                    )
                }
            }
        }
    }

    if (showMotion) Ui106DesktopPetMotionSheet(state, store, onDismiss = { showMotion = false })

    if (showActions && !showApps) {
        val selected = PetAction.entries.filterTo(mutableSetOf()) { it.key in draftActions }
        val target = draftTarget?.let(ComponentName::unflattenFromString)
        val changed = selected != state.shortcuts || (PetAction.APP in selected && target != state.target)
        Ui106DesktopPetShortcutsSheet(
            title = shortcutsTitle,
            selected = selected,
            appSummary = draftTargetLabel,
            canSave = changed,
            onDismiss = { showActions = false },
            onChooseApp = { requestPermission(PermissionPurpose.PICK_APP) },
            onToggle = { action, include ->
                if (action == PetAction.APP && include && target == null) {
                    requestPermission(PermissionPurpose.PICK_APP)
                } else {
                    val next = if (include) selected + action else selected - action
                    draftActions = ArrayList(next.map { it.key })
                }
            },
            onSave = {
                val saved = store.update { current ->
                    current.copy(shortcuts = selected, target = if (PetAction.APP in selected) target else current.target)
                }
                if (saved) {
                    showActions = false
                } else {
                    MuseToast.show(saveFailure)
                }
            },
        )
    }
    if (showApps && hasPermission) {
        PetChoiceSheet(stringResource(R.string.desktop_pet_choose_app), onDismiss = { showApps = false }) {
            val apps = targets
            when {
                appQueryFailed -> item {
                    CardGroup {
                        item(headlineContent = { Text(stringResource(R.string.ui106_looks_pet_apps_failed)) })
                        actionItem(title = stringResource(R.string.common_retry), onClick = { appQueries++ })
                    }
                }
                apps == null -> item { MuseSpinner(modifier = Modifier.padding(MusePaddings.cardInner)) }
                apps.isEmpty() -> item { Text(stringResource(R.string.desktop_pet_no_apps), Modifier.padding(MusePaddings.cardInner)) }
                else -> {
                    val labelCounts = apps.groupingBy { it.label }.eachCount()
                    items(apps, key = { it.component.flattenToString() }) { target ->
                        val disambiguation = target.component.packageName.takeIf { labelCounts.getValue(target.label) > 1 }
                        val activeTarget = if (showActions) draftTarget else state.target?.flattenToString()
                        PetChoiceRow(target.label, activeTarget == target.component.flattenToString(), disambiguation) {
                            if (showActions) {
                                draftTarget = target.component.flattenToString()
                                draftTargetLabel = target.label
                                if (PetAction.APP.key !in draftActions) {
                                    draftActions = ArrayList(draftActions + PetAction.APP.key)
                                }
                                showApps = false
                            } else if (store.setLauncherTarget(target.component)) {
                                showApps = false
                            } else {
                                MuseToast.show(saveFailure)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PetChoiceSheet(
    title: String,
    onDismiss: () -> Unit,
    detail: String? = null,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        scrollContent = false,
        headerContent = {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    ) {
        LazyColumn(content = content)
    }
}

@Composable
internal fun PetChoiceRow(label: String, selected: Boolean, detail: String? = null, onClick: () -> Unit) {
    MuseChoiceRow(
        title = label,
        supportingText = detail,
        selected = selected,
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    )
}

@Composable
private fun PetPreview(state: DesktopPetState, onPlacement: (PetPlacement) -> Unit) {
    val leftLabel = stringResource(R.string.desktop_pet_move_left)
    val rightLabel = stringResource(R.string.desktop_pet_move_right)
    val description = state.appearance.description(LocalResources.current)
    var sprite by remember { mutableStateOf<PetSpriteView?>(null) }
    val latestSprite by rememberUpdatedState(sprite)
    val motionLabel = stringResource(R.string.desktop_pet_try_motion)
    var showingPlacementHelp by rememberSaveable { mutableStateOf(false) }
    val playMotion: () -> Unit = { sprite?.clickMotion(feedbackIfQuiet = true) }
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(PET_MAX_DP.dp + MuseSpacing.xl * 2)
            .clip(MuseShapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant, MuseShapes.medium)
            .padding(MuseSpacing.sm),
    ) {
        val size = minOf(state.sizeDp.dp, maxWidth, maxHeight)
        val travelX = with(LocalDensity.current) { (maxWidth - size).roundToPx() }.coerceAtLeast(0)
        val travelY = with(LocalDensity.current) { (maxHeight - size).roundToPx() }.coerceAtLeast(0)
        val placement by rememberUpdatedState(state.placement)
        val savePlacement by rememberUpdatedState(onPlacement)
        var drag by remember(travelX, travelY) { mutableStateOf<Offset?>(null) }
        val offset = drag?.let { Point(it.x.roundToInt(), it.y.roundToInt()) } ?: placement.position(travelX, travelY)
        PetPreviewImage(
            state = state,
            onReady = { sprite = it },
            modifier = Modifier.absoluteOffset { IntOffset(offset.x, offset.y) }.size(size)
                .clickable(role = Role.Button, onClickLabel = motionLabel, onClick = playMotion)
                .semantics {
                    contentDescription = description
                    customActions = listOf(
                        CustomAccessibilityAction(leftLabel) {
                            onPlacement(state.placement.copy(right = false))
                            true
                        },
                        CustomAccessibilityAction(rightLabel) {
                            onPlacement(state.placement.copy(right = true))
                            true
                        },
                    )
                }
                .pointerInput(travelX, travelY) {
                    var unbounded = Offset.Zero
                    detectDragGestures(
                        onDragStart = {
                            latestSprite?.dragMotion(true)
                            val point = placement.position(travelX, travelY)
                            unbounded = Offset(point.x.toFloat(), point.y.toFloat())
                        },
                        onDrag = { _, delta ->
                            unbounded += delta
                            drag = Offset(unbounded.x.coerceIn(0f, travelX.toFloat()), unbounded.y.coerceIn(0f, travelY.toFloat()))
                        },
                        onDragEnd = {
                            latestSprite?.dragMotion(false)
                            drag?.let { point ->
                                savePlacement(
                                    PetPlacement.fromPosition(point.x.roundToInt(), point.y.roundToInt(), travelX, travelY, placement),
                                )
                            }
                            drag = null
                        },
                        onDragCancel = {
                            latestSprite?.dragMotion(false)
                            drag = null
                        },
                    )
                },
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuseCapsuleButton(
            text = motionLabel,
            onClick = playMotion,
            modifier = Modifier.weight(1f),
            variant = IosCapsuleButtonVariant.Secondary,
            labelMaxLines = Int.MAX_VALUE,
        )
        MuseTactileButton(
            icon = MuseIcons.help,
            contentDescription = stringResource(
                if (showingPlacementHelp) R.string.desktop_pet_placement_hide_help else R.string.desktop_pet_placement_help,
            ),
            onClick = { showingPlacementHelp = !showingPlacementHelp },
        )
    }
    if (showingPlacementHelp) {
        Text(
            text = stringResource(R.string.desktop_pet_placement_drag),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
