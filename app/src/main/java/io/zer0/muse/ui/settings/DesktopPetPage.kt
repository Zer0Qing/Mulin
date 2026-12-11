package io.zer0.muse.ui.settings

import android.content.Intent
import android.graphics.Point
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.desktoppet.DesktopPetService
import io.zer0.muse.desktoppet.DesktopPetSettings
import io.zer0.muse.desktoppet.DesktopPetState
import io.zer0.muse.desktoppet.PET_MAX_DP
import io.zer0.muse.desktoppet.PET_MAX_SHORTCUTS
import io.zer0.muse.desktoppet.PET_MIN_DP
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.desktoppet.PetAction
import io.zer0.muse.desktoppet.label
import io.zer0.muse.desktoppet.petChatName
import kotlinx.coroutines.flow.flowOf
import org.koin.core.context.GlobalContext
import io.zer0.muse.desktoppet.PetLauncherTarget
import io.zer0.muse.desktoppet.PetPlacement
import io.zer0.muse.desktoppet.PetSpriteView
import io.zer0.muse.desktoppet.petLauncherTargets
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class DesktopPetSection { ENABLE, SIZE, ACTION, SHORTCUTS }

private enum class PermissionPurpose { ENABLE, PICK_APP }

@Composable
internal fun DesktopPetPage(section: DesktopPetSection?, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val xiaoling = stringResource(R.string.assistant_repo_default_name)
    val store = remember(context) { DesktopPetSettings.get(context) }
    val state by store.state.collectAsStateWithLifecycle()
    val isActive by DesktopPetService.isActive.collectAsStateWithLifecycle()
    var hasPermission by remember(context) { mutableStateOf(Settings.canDrawOverlays(context)) }
    var permissionPurpose by rememberSaveable { mutableStateOf<PermissionPurpose?>(null) }
    var showActions by rememberSaveable { mutableStateOf(false) }
    var showApps by rememberSaveable { mutableStateOf(false) }
    var appQueries by remember { mutableIntStateOf(0) }
    var targets by remember { mutableStateOf<List<PetLauncherTarget>?>(null) }

    fun enablePet() {
        if (!DesktopPetService.enable(context)) MuseToast.show(resources.getString(R.string.desktop_pet_start_failed))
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
            permissionLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.packageName, null)))
        } catch (exception: RuntimeException) {
            permissionPurpose = null
            Logger.w("DesktopPet", "Could not open the overlay permission settings", exception)
            MuseToast.show(resources.getString(R.string.desktop_pet_permission_unavailable))
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasPermission = Settings.canDrawOverlays(context)
        if (!hasPermission && store.state.value.enabled) DesktopPetService.disable(context)
        appQueries++
    }
    LaunchedEffect(hasPermission, showApps, state.target, appQueries, resources) {
        targets = if (hasPermission && (showApps || state.target != null)) {
            withContext(Dispatchers.IO) { context.petLauncherTargets() }
        } else {
            null
        }
    }

    val appSummary = targets?.firstOrNull { it.component == state.target }?.label
        ?: if (targets != null) stringResource(R.string.desktop_pet_target_unavailable) else null
    val shortcutsTitle = stringResource(R.string.desktop_pet_shortcuts)

    SettingsSubPageScaffold(
        title = stringResource(R.string.desktop_pet_title),
        onBack = onBack,
        focusItemIndex = section?.let { if (it == DesktopPetSection.SHORTCUTS) DesktopPetSection.ACTION.ordinal else it.ordinal },
    ) {
        item(key = DesktopPetSection.ENABLE) {
            CardGroup {
                switchItem(
                    title = stringResource(R.string.desktop_pet_show, xiaoling),
                    subtitle = if (hasPermission) null else stringResource(R.string.desktop_pet_permission, stringResource(R.string.app_name)),
                    checked = state.enabled && hasPermission && isActive,
                    onCheckedChange = { enabled ->
                        if (enabled) requestPermission(PermissionPurpose.ENABLE) else DesktopPetService.disable(context)
                    },
                )
            }
        }
        item(key = DesktopPetSection.SIZE) {
            PetSizeCard(state, onSize = { size -> store.update { it.copy(sizeDp = size) } }, onPlacement = { placement ->
                store.update { it.copy(placement = placement) }
            })
        }
        item(key = DesktopPetSection.SHORTCUTS) {
            CardGroup {
                navigationItem(
                    title = shortcutsTitle,
                    subtitle = stringResource(R.string.desktop_pet_shortcut_count, state.shortcuts.size, PET_MAX_SHORTCUTS),
                    onClick = { showActions = true },
                )
                if (PetAction.APP in state.shortcuts) {
                    navigationItem(
                        title = stringResource(R.string.desktop_pet_choose_app),
                        subtitle = appSummary,
                        onClick = { requestPermission(PermissionPurpose.PICK_APP) },
                    )
                }
            }
        }
        item(key = "pet_motion") { PetMotionCard(state, store) }
        item(key = "pet_appearance") { PetAppearanceCard(state, store) }
    }

    if (showActions) {
        val builtInAssistant by remember {
            GlobalContext.getOrNull()?.getOrNull<AssistantRepository>()
                ?.observeById(AssistantRepository.BUILT_IN_ASSISTANT_ID) ?: flowOf(null)
        }.collectAsStateWithLifecycle(initialValue = null)
        PetChoiceSheet(
            shortcutsTitle,
            onDismiss = { showActions = false },
            detail = stringResource(R.string.desktop_pet_shortcut_limit, PET_MAX_SHORTCUTS),
        ) {
            items(PetAction.entries, key = { it.key }) { action ->
                val checked = action in state.shortcuts
                val enabled = if (checked) state.shortcuts.size > 1 else state.shortcuts.size < PET_MAX_SHORTCUTS
                val label = action.label(context, builtInAssistant?.petChatName())
                MuseListItem(
                    modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Checkbox) { include ->
                        if (action == PetAction.APP && include && state.target == null) {
                            showActions = false
                            requestPermission(PermissionPurpose.PICK_APP)
                        } else {
                            store.setShortcut(action, include)
                        }
                    },
                    headlineContent = {
                        Text(label, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    trailingContent = { MuseCheckbox(checked, onCheckedChange = null, enabled = enabled) },
                )
            }
        }
    }
    if (showApps && hasPermission) {
        PetChoiceSheet(stringResource(R.string.desktop_pet_choose_app), onDismiss = { showApps = false }) {
            val apps = targets
            when {
                apps == null -> item { MuseSpinner(modifier = Modifier.padding(MusePaddings.cardInner)) }
                apps.isEmpty() -> item { Text(stringResource(R.string.desktop_pet_no_apps), Modifier.padding(MusePaddings.cardInner)) }
                else -> {
                    val labelCounts = apps.groupingBy { it.label }.eachCount()
                    items(apps, key = { it.component.flattenToString() }) { target ->
                        val disambiguation = target.component.packageName.takeIf { labelCounts.getValue(target.label) > 1 }
                        PetChoiceRow(target.label, state.target == target.component, disambiguation) {
                            store.setLauncherTarget(target.component)
                            showApps = false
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
private fun PetSizeCard(state: DesktopPetState, onSize: (Int) -> Unit, onPlacement: (PetPlacement) -> Unit) {
    val title = stringResource(R.string.desktop_pet_size)
    val localizedSize = stringResource(R.string.desktop_pet_size_value, state.sizeDp)
    CardGroup {
        content {
            SettingsSliderRow(
                title = title,
                value = state.sizeDp.toFloat(),
                valueRange = PET_MIN_DP.toFloat()..PET_MAX_DP.toFloat(),
                steps = PET_MAX_DP - PET_MIN_DP - 1,
                valueText = localizedSize,
                onValueChange = { onSize(it.roundToInt().coerceIn(PET_MIN_DP, PET_MAX_DP)) },
            )
        }
        content {
            Column(Modifier.padding(MusePaddings.cardInner), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                PetPreview(state, onPlacement)
                Text(
                    stringResource(R.string.desktop_pet_preview_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PetPreview(state: DesktopPetState, onPlacement: (PetPlacement) -> Unit) {
    val leftLabel = stringResource(R.string.desktop_pet_move_left)
    val rightLabel = stringResource(R.string.desktop_pet_move_right)
    val description = if (state.appearance.base == null) {
        stringResource(R.string.desktop_pet_character, stringResource(R.string.assistant_repo_default_name))
    } else {
        stringResource(R.string.desktop_pet_custom_art)
    }
    var sprite by remember { mutableStateOf<PetSpriteView?>(null) }
    val latestSprite by rememberUpdatedState(sprite)
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(PET_MAX_DP.dp + MuseSpacing.xl * 2)
            .clip(MuseShapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHigh)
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
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.desktop_pet_try_motion)) {
                    sprite?.clickMotion(feedbackIfQuiet = true)
                }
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
                            drag?.let { point -> savePlacement(PetPlacement.fromPosition(point.x.roundToInt(), point.y.roundToInt(), travelX, travelY, placement)) }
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
}

