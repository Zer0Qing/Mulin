package io.zer0.muse.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.theme.CustomTheme
import io.zer0.muse.ui.theme.CustomThemeFile
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseListItemSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.forMuseAppearance
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal fun CustomThemeSection(appearance: AppearanceSettingsStore, selectedThemeId: String, isDark: Boolean, highContrast: Boolean) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    val customThemes by appearance.customThemesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var editSource by rememberSaveable(stateSaver = customThemeSaver) { mutableStateOf(CustomTheme()) }
    var editingExisting by rememberSaveable { mutableStateOf(false) }
    var deletingTheme by remember { mutableStateOf<CustomTheme?>(null) }
    var pendingImport by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var readingFile by remember { mutableStateOf(false) }
    val importCandidate = remember(pendingImport) { pendingImport?.let(CustomThemeFile::parse) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || readingFile) return@rememberLauncherForActivityResult
        readingFile = true
        scope.launch {
            try {
                val theme = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("No theme input stream")
                    stream.use { CustomThemeFile.parse(readAppearanceJson(it)) }
                }
                if (theme != null) {
                    pendingImport = AppJson.encodeToString(CustomTheme.serializer(), theme)
                } else {
                    MuseToast.show(localizedResources.getString(R.string.settings_theme_custom_invalid_file))
                }
            } catch (oversized: AppearanceJsonTooLarge) {
                MuseToast.show(localizedResources.getString(R.string.settings_theme_custom_file_too_large, APPEARANCE_JSON_LIMIT_KIB))
            } catch (error: IOException) {
                Logger.w("CustomThemeSection", "Could not read the selected theme file", error)
                MuseToast.show(localizedResources.getString(R.string.settings_theme_custom_read_failed))
            } catch (error: SecurityException) {
                Logger.w("CustomThemeSection", "Could not access the selected theme file", error)
                MuseToast.show(localizedResources.getString(R.string.settings_theme_custom_read_failed))
            } finally {
                readingFile = false
            }
        }
    }

    CardGroup(
        title = { Text(stringResource(R.string.settings_theme_custom_section)) },
        modifier = Modifier.padding(top = MusePaddings.cardGap),
    ) {
        actionItem(
            key = "custom_theme_add",
            title = stringResource(R.string.settings_theme_custom_add),
            onClick = {
                editSource = CustomTheme()
                editingExisting = false
                editorOpen = true
            },
        )
        actionItem(
            key = "custom_theme_import",
            title = stringResource(R.string.settings_theme_custom_import),
            enabled = !readingFile,
            loading = readingFile,
            onClick = { importLauncher.launchSafely(arrayOf("application/json", "text/plain", "application/octet-stream"), context) },
        )
        customThemes.forEach { theme ->
            content(key = "custom_theme_${theme.id}") {
                CustomThemeItemRow(
                    theme = theme,
                    isSelected = theme.id == selectedThemeId,
                    isDark = isDark,
                    onSelect = { persistAppearanceChoice(scope, saveFailure) { appearance.selectManualTheme(theme.id) } },
                    onEdit = {
                        editSource = theme
                        editingExisting = true
                        editorOpen = true
                    },
                    onDelete = { deletingTheme = theme },
                    onExport = {
                        val json = AppJson.encodeToString(CustomTheme.serializer(), theme)
                        io.zer0.muse.util.ShareIntentHelper.shareTextOrFileSafely(
                            context = context,
                            mime = "text/plain",
                            content = json,
                            subject = "Mulin Theme: ${theme.name}",
                            chooserTitle = localizedResources.getString(R.string.settings_theme_custom_export),
                            filePrefix = "Mulin-theme",
                            fileExtension = "json",
                        )
                    },
                )
            }
        }
    }

    if (editorOpen) {
        CustomThemeEditDialog(
            initialTheme = editSource,
            editingExisting = editingExisting,
            isDark = isDark,
            highContrast = highContrast,
            saving = busy,
            onDismiss = { if (!busy) editorOpen = false },
            onSave = { theme ->
                if (!busy) {
                    busy = true
                    persistAppearanceChoice(scope, saveFailure, onSettled = { busy = false }) {
                        appearance.upsertCustomTheme(theme)
                        editorOpen = false
                        MuseToast.show(localizedResources.getString(R.string.settings_theme_custom_saved))
                    }
                }
            },
        )
    }

    importCandidate?.let { theme ->
        val save: (Boolean) -> Unit = { apply ->
            if (!busy) {
                busy = true
                persistAppearanceChoice(scope, saveFailure, onSettled = { busy = false }) {
                    appearance.importCustomTheme(theme, apply)
                    pendingImport = null
                    val message = if (apply) R.string.settings_theme_custom_applied else R.string.settings_theme_custom_import_success
                    MuseToast.show(localizedResources.getString(message))
                }
            }
        }
        val dismiss = { if (!busy) pendingImport = null }
        MuseDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.settings_theme_custom_preview),
            content = {
                Text(
                    text = theme.name.ifBlank { stringResource(R.string.settings_theme_custom_unnamed) },
                    style = MaterialTheme.typography.titleMedium,
                )
                if (CustomThemeFile.conflictsWith(theme, customThemes)) {
                    Text(
                        text = stringResource(R.string.settings_theme_custom_import_copy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MuseTextAction(
                    text = stringResource(R.string.settings_theme_custom_import_only),
                    enabled = !busy,
                    onClick = { save(false) },
                )
                ThemeColorPreview(theme, isDark, highContrast)
            },
            confirmText = stringResource(R.string.settings_theme_custom_apply_import),
            onConfirm = { save(true) },
            confirmEnabled = !busy,
            onDismiss = dismiss,
        )
    }

    deletingTheme?.let { theme ->
        val dismiss = { if (!busy) deletingTheme = null }
        MuseDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.settings_theme_custom_delete_confirm),
            content = {
                Text(
                    text = stringResource(R.string.settings_theme_custom_delete_confirm_msg),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !busy,
            onConfirm = {
                if (!busy) {
                    busy = true
                    persistAppearanceChoice(scope, saveFailure, onSettled = { busy = false }) {
                        appearance.deleteCustomTheme(theme.id)
                        deletingTheme = null
                    }
                }
            },
            onDismiss = dismiss,
            destructive = true,
        )
    }
}

private val customThemeSaver = Saver<CustomTheme, String>(
    save = { AppJson.encodeToString(CustomTheme.serializer(), it) },
    restore = { AppJson.decodeFromString(CustomTheme.serializer(), it) },
)

/**
 * gap7: 单个自定义主题行 — 左侧 4 色象限色板,中间名称,右侧编辑/删除按钮。
 *
 * 色板用 [Canvas] 绘制 2x2 网格:primaryContainer / secondaryContainer /
 * tertiaryContainer / 中心 primary 圆点(选中时圆点放大并叠加白色对勾)。
 * 圆角用本项目的 [MuseShapes] 令牌。
 */
@Composable
@Suppress(
    "LongParameterList",
    "LongMethod",
    // 单行含 4 个回调(选择/编辑/删除/导出)+ 主题与选中态,属屏幕级固有参数集合
)
private fun CustomThemeItemRow(
    theme: CustomTheme,
    isSelected: Boolean,
    isDark: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    /** E1: 导出该主题 JSON。 */
    onExport: () -> Unit,
) {
    val scheme = remember(theme, isDark) { theme.generateColorScheme(isDark) }
    val unnamedLabel = stringResource(R.string.settings_theme_custom_unnamed)
    // v2.x 统一化: 行内动作收敛为「更多」菜单(防止窄屏文本列被多个按钮挤压)
    val moreCd = stringResource(R.string.settings_mcp_more)
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseListItemSizes.minHeight)
            .selectable(selected = isSelected, onClick = onSelect)
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.mdTight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        // 4 色象限色板(40dp)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(MuseIconSizes.touchTarget),
        ) {
            Canvas(
                modifier = Modifier
                    .clip(CircleShape)
                    .size(MuseIconSizes.touchTarget),
            ) {
                // 左上:primaryContainer
                drawRect(color = scheme.primaryContainer, size = size)
                // 右上:secondaryContainer
                drawRect(
                    color = scheme.secondaryContainer,
                    size = size,
                    topLeft = Offset(x = size.width / 2f, y = 0f),
                )
                // 左下:tertiaryContainer
                drawRect(
                    color = scheme.tertiaryContainer,
                    size = size,
                    topLeft = Offset(x = 0f, y = size.height / 2f),
                )
                // 右下:surface(留白感)
                drawRect(
                    color = scheme.surface,
                    size = size,
                    topLeft = Offset(x = size.width / 2f, y = size.height / 2f),
                )
                // 中心 primary 圆点(选中时放大)
                drawCircle(
                    color = scheme.primary,
                    radius = if (isSelected) MuseSpacing.md.toPx() else MuseSpacing.smTight.toPx(),
                    center = Offset(x = size.width / 2f, y = size.height / 2f),
                )
            }
            // 选中时叠加白色对勾
            if (isSelected) {
                Icon(
                    imageVector = MuseIcons.check,
                    contentDescription = null,
                    tint = scheme.onPrimary,
                    modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                )
            }
        }
        // 主题名称(空名回退"未命名")
        Text(
            text = theme.name.ifEmpty { unnamedLabel },
            style = MaterialTheme.typography.titleMedium,
            color = if (isSelected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.weight(1f),
        )
        Box {
            MuseTactileButton(
                icon = MuseIcons.moreHorizontal,
                onClick = { menuExpanded = true },
                contentDescription = moreCd,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                compact = true,
            )
            MuseAnchoredMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                alignEnd = true,
            ) {
                MuseListItem(
                    onClick = {
                        menuExpanded = false
                        onExport()
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.share,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.settings_theme_custom_export)) },
                )
                MuseListItem(
                    onClick = {
                        menuExpanded = false
                        onEdit()
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.edit,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.settings_theme_custom_edit)) },
                )
                MuseListItem(
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.trash,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    },
                    headlineContent = {
                        Text(
                            text = stringResource(R.string.common_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun CustomThemeEditDialog(
    initialTheme: CustomTheme,
    editingExisting: Boolean,
    isDark: Boolean,
    highContrast: Boolean,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (CustomTheme) -> Unit,
) {
    var currentTheme by rememberSaveable(initialTheme.id, stateSaver = customThemeSaver) { mutableStateOf(initialTheme) }
    var primaryInput by rememberSaveable(initialTheme.id) { mutableStateOf<String?>(null) }
    var secondaryInput by rememberSaveable(initialTheme.id) { mutableStateOf<String?>(null) }
    var tertiaryInput by rememberSaveable(initialTheme.id) { mutableStateOf<String?>(null) }
    var presetRevision by rememberSaveable(initialTheme.id) { mutableIntStateOf(0) }
    val nameTooLong = currentTheme.name.trim().length > CustomThemeFile.MAX_NAME_LENGTH
    val invalidColor = listOfNotNull(primaryInput, secondaryInput, tertiaryInput).any { parseHslCode(it) == null }
    val scheme = remember(currentTheme, isDark) { currentTheme.generateColorScheme(isDark) }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (editingExisting) R.string.settings_theme_custom_edit else R.string.settings_theme_custom_create),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                MuseTextField(
                    value = currentTheme.name,
                    onValueChange = { currentTheme = currentTheme.copy(name = it) },
                    label = { Text(stringResource(R.string.settings_theme_custom_name)) },
                    placeholder = { Text(stringResource(R.string.settings_theme_custom_name_placeholder)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = nameTooLong,
                    supportingText = if (nameTooLong) {
                        { Text(stringResource(R.string.settings_theme_custom_name_limit, CustomThemeFile.MAX_NAME_LENGTH)) }
                    } else {
                        null
                    },
                )
                Text(
                    text = stringResource(R.string.settings_theme_custom_preview),
                    style = MaterialTheme.typography.titleSmall,
                )
                ThemeColorPreview(currentTheme, isDark, highContrast)
                Text(
                    text = stringResource(R.string.settings_theme_custom_presets),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    PRESET_COLOR_SCHEMES.forEach { preset ->
                        PresetColorChip(
                            name = stringResource(preset.nameRes),
                            primary = Color(preset.primary),
                            secondary = Color(preset.secondary),
                            tertiary = Color(preset.tertiary),
                            onClick = {
                                primaryInput = null
                                secondaryInput = null
                                tertiaryInput = null
                                presetRevision++
                                currentTheme = currentTheme.copy(
                                    primaryColorArgb = preset.primary.toLong() and 0xFFFFFFFFL,
                                    secondaryColorArgb = preset.secondary.toLong() and 0xFFFFFFFFL,
                                    tertiaryColorArgb = preset.tertiary.toLong() and 0xFFFFFFFFL,
                                )
                            },
                        )
                    }
                }

                // Presets replace every slot even when a slot's new color quantizes to its previous value.
                key(presetRevision) {
                    ThemeColorEditor(
                        label = stringResource(R.string.settings_theme_custom_primary_color),
                        color = Color(currentTheme.primaryColorArgb.toInt()),
                        input = primaryInput,
                        onInputChange = { primaryInput = it },
                        onColorChange = { currentTheme = currentTheme.copy(primaryColorArgb = it.toArgb().toLong() and 0xFFFFFFFFL) },
                    )
                    ThemeColorEditor(
                        label = stringResource(R.string.settings_theme_custom_secondary_color),
                        color = currentTheme.secondaryColorArgb?.let { Color(it.toInt()) } ?: scheme.secondary,
                        input = secondaryInput,
                        onInputChange = { secondaryInput = it },
                        onColorChange = { currentTheme = currentTheme.copy(secondaryColorArgb = it.toArgb().toLong() and 0xFFFFFFFFL) },
                        automatic = currentTheme.secondaryColorArgb == null,
                        useAutomatic = {
                            secondaryInput = null
                            currentTheme = currentTheme.copy(secondaryColorArgb = null)
                        },
                    )
                    ThemeColorEditor(
                        label = stringResource(R.string.settings_theme_custom_tertiary_color),
                        color = currentTheme.tertiaryColorArgb?.let { Color(it.toInt()) } ?: scheme.tertiary,
                        input = tertiaryInput,
                        onInputChange = { tertiaryInput = it },
                        onColorChange = { currentTheme = currentTheme.copy(tertiaryColorArgb = it.toArgb().toLong() and 0xFFFFFFFFL) },
                        automatic = currentTheme.tertiaryColorArgb == null,
                        useAutomatic = {
                            tertiaryInput = null
                            currentTheme = currentTheme.copy(tertiaryColorArgb = null)
                        },
                    )
                }
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving && !nameTooLong && !invalidColor,
        onConfirm = { onSave(currentTheme.copy(name = currentTheme.name.trim())) },
        onDismiss = onDismiss,
    )
}

internal data class ThemePickerHsl(val hue: Float, val saturation: Float, val lightness: Float) {
    fun toArgb(): Int = ColorUtils.HSLToColor(floatArrayOf(hue, saturation, lightness))

    fun retainedFor(argb: Int): ThemePickerHsl? = takeIf { toArgb() == argb }

    companion object {
        fun fromArgb(argb: Int): ThemePickerHsl {
            val channels = FloatArray(3)
            ColorUtils.colorToHSL(argb, channels)
            return ThemePickerHsl(channels[0], channels[1], channels[2])
        }

        fun fromInput(input: String): ThemePickerHsl? =
            parseHslCode(input)?.let { (hue, saturation, lightness) -> ThemePickerHsl(hue, saturation, lightness) }
    }
}

internal val ThemePickerHslSaver = listSaver<ThemePickerHsl?, Float>(
    save = { draft -> draft?.let { listOf(it.hue, it.saturation, it.lightness) }.orEmpty() },
    restore = { channels -> channels.takeIf { it.size == 3 }?.let { ThemePickerHsl(it[0], it[1], it[2]) } },
)

@Composable
internal fun ThemeColorEditor(
    label: String?,
    color: Color,
    input: String?,
    onInputChange: (String?) -> Unit,
    onColorChange: (Color) -> Unit,
    automatic: Boolean = false,
    useAutomatic: (() -> Unit)? = null,
    automaticLabel: String = stringResource(R.string.settings_theme_custom_color_automatic),
    resetLabel: String = stringResource(R.string.settings_theme_custom_color_reset),
    stackSliderLabels: Boolean = false,
) {
    var draftHsl by rememberSaveable(stateSaver = ThemePickerHslSaver) { mutableStateOf<ThemePickerHsl?>(null) }
    val argb = color.toArgb()
    val currentDraft = draftHsl
    val retained = remember(currentDraft, argb) { currentDraft?.retainedFor(argb) }
    val colorHsl = remember(argb) { ThemePickerHsl.fromArgb(argb) }
    val hsl = retained ?: colorHsl
    val invalid = input != null && parseHslCode(input) == null

    // Only keep local channels while the parent reflects the color emitted by this slot.
    if (currentDraft != retained) {
        SideEffect { if (draftHsl == currentDraft) draftHsl = null }
    }

    fun publishHsl(next: ThemePickerHsl) {
        draftHsl = next
        onColorChange(Color(next.toArgb()))
    }

    fun moveSlider(change: ThemePickerHsl.() -> ThemePickerHsl) {
        onInputChange(null)
        publishHsl((draftHsl ?: colorHsl).change())
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        if (label != null) Text(text = label, style = MaterialTheme.typography.titleSmall)
        if (useAutomatic != null) {
            if (automatic) {
                Text(
                    text = automaticLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                MuseTextAction(
                    text = resetLabel,
                    onClick = {
                        draftHsl = null
                        useAutomatic()
                    },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            Canvas(Modifier.size(MuseIconSizes.iconLarge).clip(CircleShape)) { drawCircle(color = color) }
            Column(modifier = Modifier.weight(1f)) {
                ThemeColorSlider(R.string.settings_theme_custom_color_h, hsl.hue, 0f..360f, stackSliderLabels) { value ->
                    moveSlider { copy(hue = value) }
                }
                ThemeColorSlider(R.string.settings_theme_custom_color_s, hsl.saturation, 0f..1f, stackSliderLabels) { value ->
                    moveSlider { copy(saturation = value) }
                }
                ThemeColorSlider(R.string.settings_theme_custom_color_l, hsl.lightness, 0f..1f, stackSliderLabels) { value ->
                    moveSlider { copy(lightness = value) }
                }
            }
        }
        MuseTextField(
            value = input ?: formatHslCode(hsl.hue, hsl.saturation, hsl.lightness),
            onValueChange = { value ->
                onInputChange(value)
                ThemePickerHsl.fromInput(value)?.let(::publishHsl)
            },
            label = { Text("HSL") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            isError = invalid,
            supportingText = if (invalid) {
                { Text(stringResource(R.string.settings_theme_custom_hsl_error)) }
            } else {
                null
            },
        )
    }
}

@Composable
private fun ThemeColorSlider(
    labelRes: Int,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    stackLabel: Boolean,
    onChange: (Float) -> Unit,
) {
    val label = stringResource(labelRes)
    val slider: @Composable (Modifier) -> Unit = { modifier ->
        MuseSlider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            showValueLabel = false,
            accessibilityLabel = label,
            modifier = modifier,
        )
    }
    if (stackLabel) {
        Column {
            Text(text = label, style = MaterialTheme.typography.labelSmall)
            slider(Modifier.fillMaxWidth())
        }
        return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.weight(0.42f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        slider(Modifier.weight(0.58f))
    }
}

@Composable
private fun ThemeColorPreview(theme: CustomTheme, isDark: Boolean, highContrast: Boolean) {
    var previewDark by rememberSaveable(isDark) { mutableStateOf(isDark) }
    val preview = remember(theme, previewDark, highContrast) {
        val colors = theme.generateColorScheme(previewDark)
        colors.forMuseAppearance(previewDark, highContrast)
    }
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        MusePropertyOptions(
            title = stringResource(R.string.settings_theme_appearance),
            options = listOf(stringResource(R.string.settings_theme_light), stringResource(R.string.settings_theme_dark)),
            selectedIndex = if (previewDark) 1 else 0,
            onSelect = { previewDark = it == 1 },
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MuseShapes.medium,
            color = preview.background,
        ) {
            Column(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.settings_theme_preview_hello),
                    style = MaterialTheme.typography.bodyMedium,
                    color = preview.onPrimaryContainer,
                    modifier = Modifier.align(Alignment.End).clip(MuseShapes.medium).background(preview.primaryContainer)
                        .padding(MusePaddings.cardInner),
                )
                Text(
                    text = stringResource(R.string.settings_theme_preview_reply),
                    style = MaterialTheme.typography.bodyMedium,
                    color = preview.onSecondaryContainer,
                    modifier = Modifier.clip(MuseShapes.medium).background(preview.secondaryContainer).padding(MusePaddings.cardInner),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    listOf(preview.primary, preview.secondary, preview.tertiary).forEach { color ->
                        Box(Modifier.size(MuseIconSizes.iconSmall).clip(CircleShape).background(color))
                    }
                }
            }
        }
    }
}

/**
 * v1.97: 精选配色方案数据。
 * ARGB int 值,用于一键填充自定义主题的三色。
 */
private data class PresetColorScheme(
    val nameRes: Int,
    val primary: Int,
    val secondary: Int,
    val tertiary: Int,
)

/** v1.97: 8 套精选配色(色盲友好,覆盖暖/冷/中性色调)。 */
private val PRESET_COLOR_SCHEMES = listOf(
    PresetColorScheme(R.string.audit_color_laurel, 0xFF2E7D32.toInt(), 0xFF66BB6A.toInt(), 0xFFA5D6A7.toInt()),
    PresetColorScheme(R.string.audit_color_ocean, 0xFF1565C0.toInt(), 0xFF42A5F5.toInt(), 0xFF90CAF9.toInt()),
    PresetColorScheme(R.string.audit_color_dusk, 0xFF6A1B9A.toInt(), 0xFFAB47BC.toInt(), 0xFFCE93D8.toInt()),
    PresetColorScheme(R.string.audit_color_sunset, 0xFFC62828.toInt(), 0xFFEF5350.toInt(), 0xFFFFCDD2.toInt()),
    PresetColorScheme(R.string.audit_color_amber, 0xFFE65100.toInt(), 0xFFFF7043.toInt(), 0xFFFFCC80.toInt()),
    PresetColorScheme(R.string.audit_color_celadon, 0xFF00695C.toInt(), 0xFF26A69A.toInt(), 0xFF80CBC4.toInt()),
    PresetColorScheme(R.string.audit_color_ink, 0xFF424242.toInt(), 0xFF757575.toInt(), 0xFFBDBDBD.toInt()),
    PresetColorScheme(R.string.audit_color_cherry, 0xFFAD1457.toInt(), 0xFFEC407A.toInt(), 0xFFF8BBD0.toInt()),
)

/**
 * v1.97: 精选配色快捷芯片 — 显示三色小圆点 + 名称,点击一键填充。
 */
@Composable
private fun PresetColorChip(name: String, primary: Color, secondary: Color, tertiary: Color, onClick: () -> Unit) {
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.clip(MuseShapes.semiLarge).clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MuseSpacing.mdTight, vertical = MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Box(modifier = Modifier.size(MuseSpacing.md).clip(CircleShape).background(primary))
            Box(modifier = Modifier.size(MuseSpacing.md).clip(CircleShape).background(secondary))
            Box(modifier = Modifier.size(MuseSpacing.md).clip(CircleShape).background(tertiary))
            Text(
                text = name,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
