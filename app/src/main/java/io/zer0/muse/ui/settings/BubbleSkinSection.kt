package io.zer0.muse.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import io.zer0.muse.ui.common.form.MuseTextAction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.BubbleSkin
import io.zer0.muse.ui.theme.BubbleSkinCatalog
import io.zer0.muse.ui.theme.BubbleSkinImportResult
import io.zer0.muse.ui.theme.BubbleSkinLibrary
import io.zer0.muse.ui.theme.BubbleSkinResolver
import io.zer0.muse.ui.theme.BubbleSkinStore
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseListItemSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.PluginSkinSource
import io.zer0.muse.ui.theme.bubbleOutline
import io.zer0.muse.ui.theme.bubblePadding
import io.zer0.muse.ui.theme.bubbleShape
import io.zer0.muse.ui.theme.rememberMusePreviewColorScheme
import io.zer0.muse.util.launchSafely
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BubbleSkinSection(chatPrefs: ChatPreferences, defaultDark: Boolean) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val pluginSkinSource: PluginSkinSource = org.koin.compose.koinInject()
    val store = remember(context, pluginSkinSource) { BubbleSkinStore(context, pluginSkinSource) }
    val library by store.libraryFlow.collectAsStateWithLifecycle(initialValue = BubbleSkinLibrary())
    val (customSkins, pluginSkins, selectedId, selectedSkin) = library
    var deletingSkin by remember { mutableStateOf<BubbleSkin?>(null) }
    var pendingImport by rememberSaveable { mutableStateOf<String?>(null) }
    var readingFile by remember { mutableStateOf(false) }
    var savingImport by remember { mutableStateOf(false) }
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    val importCandidate = remember(pendingImport) { BubbleSkinCatalog.parseSkin(pendingImport) }

    val selectSkin: (String) -> Unit = { id ->
        persistAppearanceChoice(scope, saveFailure) { store.saveSelectedSkinId(id) }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || readingFile) return@rememberLauncherForActivityResult
        readingFile = true
        scope.launch {
            try {
                val skin = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openInputStream(uri)
                        ?: throw IOException("No bubble skin input stream")
                    stream.use { BubbleSkinCatalog.parseSkin(readAppearanceJson(it)) }
                }
                if (skin == null) {
                    MuseToast.show(context.getString(R.string.settings_bubble_skin_invalid_file))
                } else {
                    pendingImport = AppJson.encodeToString(BubbleSkin.serializer(), skin)
                }
            } catch (oversized: AppearanceJsonTooLarge) {
                MuseToast.show(context.getString(R.string.settings_bubble_skin_file_too_large, APPEARANCE_JSON_LIMIT_KIB))
            } catch (error: IOException) {
                Logger.w("BubbleSkinSection", "Could not read the selected skin file", error)
                MuseToast.show(context.getString(R.string.settings_bubble_skin_read_failed))
            } catch (error: SecurityException) {
                Logger.w("BubbleSkinSection", "Could not access the selected skin file", error)
                MuseToast.show(localizedResources.getString(R.string.settings_bubble_skin_read_failed))
            } finally {
                readingFile = false
            }
        }
    }

    val shareSkin: (BubbleSkin) -> Unit = { skin ->
        val json = AppJson.encodeToString(BubbleSkin.serializer(), skin)
        io.zer0.muse.util.ShareIntentHelper.shareTextOrFileSafely(
            context = context,
            mime = "text/plain",
            content = json,
            subject = "Mulin Bubble Skin: ${skin.name}",
            chooserTitle = localizedResources.getString(R.string.settings_bubble_skin_export),
            filePrefix = "Mulin-bubble-skin",
            fileExtension = "json",
        )
    }

    CardGroup(
        title = { Text(stringResource(R.string.settings_bubble_skin_section)) },
        modifier = Modifier.padding(top = MusePaddings.cardGap),
    ) {
        content(key = "bubble_skin_builtin") {
            BubbleSkinRow(
                name = stringResource(R.string.settings_bubble_skin_builtin),
                isSelected = selectedSkin == null,
                onClick = { selectSkin(BubbleSkinCatalog.DEFAULT_SKIN_ID) },
                onExport = null,
                onDelete = null,
            )
        }
        customSkins.forEach { skin ->
            content(key = "bubble_skin_${skin.id}") {
                BubbleSkinRow(
                    name = skin.name,
                    subtitle = skin.author.ifBlank {
                        stringResource(R.string.settings_bubble_skin_custom_desc)
                    },
                    isSelected = skin.id == selectedSkin?.id,
                    onClick = { selectSkin(skin.id) },
                    onExport = { shareSkin(skin) },
                    onDelete = { deletingSkin = skin },
                )
            }
        }
        actionItem(
            key = "bubble_skin_import",
            title = stringResource(R.string.settings_bubble_skin_import),
            enabled = !readingFile && !savingImport,
            loading = readingFile,
            onClick = {
                importLauncher.launchSafely(
                    arrayOf("application/json", "text/plain", "application/octet-stream"),
                    context,
                )
            },
        )
    }

    if (pluginSkins.isNotEmpty()) {
        CardGroup(
            title = { Text(stringResource(R.string.settings_bubble_skin_plugin_section)) },
            modifier = Modifier.padding(top = MusePaddings.cardGap),
        ) {
            pluginSkins.forEach { installed ->
                content(key = "plugin_skin_${installed.skin.id}") {
                    val shadowed = customSkins.any { it.id == installed.skin.id }
                    BubbleSkinRow(
                        name = installed.skin.name,
                        subtitle = stringResource(
                            R.string.settings_bubble_skin_plugin_source,
                            installed.pluginName,
                            installed.version,
                        ),
                        isSelected = !shadowed && installed.enabled && installed.skin.id == selectedSkin?.id,
                        onClick = { selectSkin(installed.skin.id) },
                        onExport = null,
                        onDelete = null,
                        enabled = installed.enabled && !shadowed,
                        note = when {
                            !installed.enabled -> stringResource(R.string.settings_bubble_skin_plugin_disabled)
                            shadowed -> stringResource(R.string.settings_bubble_skin_plugin_shadowed)
                            else -> null
                        },
                    )
                }
            }
        }
    }

    // 选中 id 存在但皮肤非法/已丢失(旧版本写入、校验规则收紧)→ 明确提示已回退默认;
    // 命中已安装但不可用的插件皮肤时给出插件维度原因,避免用户误以为皮肤损坏。
    if (selectedId != BubbleSkinCatalog.DEFAULT_SKIN_ID && selectedSkin == null) {
        val pluginEntry = pluginSkins.firstOrNull { it.skin.id == selectedId }
        Text(
            text = stringResource(
                if (pluginEntry != null && !pluginEntry.enabled) {
                    R.string.settings_bubble_skin_plugin_unavailable_fallback
                } else {
                    R.string.settings_bubble_skin_invalid_fallback
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(start = MusePaddings.screen, top = MuseSpacing.smTight, end = MusePaddings.screen),
        )
    }

    CardGroup(
        title = { Text(stringResource(R.string.settings_bubble_skin_preview)) },
        modifier = Modifier.padding(top = MusePaddings.cardGap),
    ) {
        content(key = "bubble_skin_preview_body") {
            BubbleSkinPreview(selectedSkin, chatPrefs, defaultDark)
        }
    }

    importCandidate?.let { skin ->
        val dismiss = { if (!savingImport) pendingImport = null }
        val save: (Boolean) -> Unit = { select ->
            if (!savingImport) {
                savingImport = true
                persistAppearanceChoice(scope, saveFailure, onSettled = { savingImport = false }) {
                    val result = store.confirmImport(skin, select)
                    val message = when (result) {
                        is BubbleSkinImportResult.Saved -> {
                            pendingImport = null
                            localizedResources.getString(
                                when {
                                    select -> R.string.settings_bubble_skin_import_applied
                                    result.alreadySaved -> R.string.settings_bubble_skin_already_saved
                                    else -> R.string.settings_bubble_skin_import_saved
                                },
                            )
                        }
                        BubbleSkinImportResult.Invalid -> localizedResources.getString(R.string.settings_bubble_skin_invalid_file)
                        BubbleSkinImportResult.LibraryFull -> localizedResources.getString(
                            R.string.settings_bubble_skin_library_full,
                            BubbleSkinCatalog.MAX_CUSTOM_SKINS,
                        )
                    }
                    MuseToast.show(message)
                }
            }
        }
        MuseDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.settings_bubble_skin_preview),
            confirmText = stringResource(R.string.settings_bubble_skin_import_apply),
            onConfirm = { save(true) },
            confirmEnabled = !savingImport,
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = dismiss,
            content = {
                Text(
                    text = skin.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = MuseSpacing.sm),
                )
                if (customSkins.any { it.id == skin.id && it != skin } || pluginSkins.any { it.skin.id == skin.id }) {
                    Text(
                        text = stringResource(R.string.settings_bubble_skin_import_copy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MuseTextAction(
                    text = stringResource(R.string.settings_bubble_skin_import_only),
                    onClick = { save(false) },
                    enabled = !savingImport,
                )
                BubbleSkinPreview(skin, chatPrefs, defaultDark)
            },
        )
    }

    deletingSkin?.let { skin ->
        MuseDialog(
            onDismissRequest = { deletingSkin = null },
            title = stringResource(R.string.settings_bubble_skin_delete_confirm),
            content = {
                Text(
                    text = stringResource(R.string.settings_bubble_skin_delete_confirm_msg),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.settings_bubble_skin_delete),
            onConfirm = {
                persistAppearanceChoice(scope, saveFailure) { store.deleteSkin(skin.id) }
                deletingSkin = null
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { deletingSkin = null },
            destructive = true,
        )
    }
}

/**
 * 单张皮肤行 — 名称 + 作者/说明 + 选中态 + 导出/删除。
 *
 * [enabled] = false(插件未确认/已禁用/信任失效)时不可点击,并用 [note] 说明不可用原因;
 * 该状态下既不能选中,也不会改变当前生效皮肤。
 */
@Composable
private fun BubbleSkinRow(
    name: String,
    subtitle: String? = null,
    isSelected: Boolean,
    onClick: () -> Unit,
    onExport: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    enabled: Boolean = true,
    note: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseListItemSizes.minHeight)
            .selectable(selected = isSelected, enabled = enabled, onClick = onClick)
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.mdTight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                color = when {
                    !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    isSelected -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            subtitle?.let { sub ->
                Text(
                    text = sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (note != null) {
                Text(
                    text = note,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isSelected) {
            Icon(
                imageVector = MuseIcons.check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        }
        if (onExport != null || onDelete != null) {
            var menuExpanded by remember { mutableStateOf(false) }
            Box {
                MuseTactileButton(
                    icon = MuseIcons.moreHorizontal,
                    contentDescription = stringResource(R.string.settings_mcp_more),
                    onClick = { menuExpanded = true },
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    compact = true,
                )
                MuseAnchoredMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    alignEnd = true,
                ) {
                    if (onExport != null) {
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
                            headlineContent = { Text(stringResource(R.string.settings_bubble_skin_export)) },
                        )
                    }
                    if (onDelete != null) {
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
                                    text = stringResource(R.string.settings_bubble_skin_delete),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BubbleSkinPreview(skin: BubbleSkin?, chatPrefs: ChatPreferences, defaultDark: Boolean) {
    var dark by rememberSaveable(defaultDark) { mutableStateOf(defaultDark) }
    val colors = rememberMusePreviewColorScheme(dark)
    Column {
        MusePropertyOptions(
            title = stringResource(R.string.settings_theme_appearance),
            options = listOf(
                stringResource(R.string.settings_theme_light),
                stringResource(R.string.settings_theme_dark),
            ),
            selectedIndex = if (dark) 1 else 0,
            onSelect = { dark = it == 1 },
            modifier = Modifier.padding(MusePaddings.cardInner),
        )
        MaterialTheme(colorScheme = colors, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
            Surface(
                color = colors.background,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    BubbleSkinPreviewBubble(skin, dark, BubbleRole.USER, chatPrefs)
                    BubbleSkinPreviewBubble(skin, dark, BubbleRole.ASSISTANT, chatPrefs)
                    BubbleSkinPreviewBubble(skin, dark, BubbleRole.GROUP_ASSISTANT, chatPrefs)
                }
            }
        }
    }
}

@Composable
private fun BubbleSkinPreviewBubble(skin: BubbleSkin?, dark: Boolean, role: BubbleRole, chatPrefs: ChatPreferences) {
    val style = remember(skin, dark, role) {
        skin?.let { BubbleSkinResolver.resolve(it, role, dark).style }
    }
    val isUser = role == BubbleRole.USER
    val radius = chatPrefs.bubbleRadius.coerceIn(0, 28).toFloat()
    val shape = style?.bubbleShape(role) ?: if (isUser) {
        MuseBubbleStyles.userBubbleShape(radius)
    } else {
        MuseBubbleStyles.assistantBubbleShape(radius)
    }
    val surfaceColor = style?.let { Color(it.surfaceArgb) } ?: if (isUser) {
        MuseBubbleStyles.userSurfaceColor()
    } else {
        MuseBubbleStyles.assistantSurfaceColor()
    }
    val contentColor = style?.let { Color(it.contentArgb) } ?: if (isUser) {
        MuseBubbleStyles.userContentColor()
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val border = if (style != null) {
        style.bubbleOutline()
    } else when (role) {
        BubbleRole.USER -> BorderStroke(MuseBorderWidth.thin, MuseBubbleStyles.userBorderColor())
        BubbleRole.ASSISTANT -> BorderStroke(MuseBorderWidth.thin, MuseBubbleStyles.assistantBorderColor())
        BubbleRole.GROUP_ASSISTANT, BubbleRole.SYSTEM, BubbleRole.TOOL -> null
    }
    Column(modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner)) {
        Text(
            text = stringResource(
                when (role) {
                    BubbleRole.USER -> R.string.settings_bubble_skin_role_user
                    BubbleRole.GROUP_ASSISTANT -> R.string.settings_bubble_skin_role_group_assistant
                    BubbleRole.ASSISTANT, BubbleRole.SYSTEM, BubbleRole.TOOL -> R.string.settings_bubble_skin_role_assistant
                },
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(MuseSpacing.smTight))
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Surface(
                color = surfaceColor,
                contentColor = contentColor,
                shape = shape,
                border = border,
                modifier = Modifier.widthIn(max = maxWidth * (style?.maxWidthFraction ?: 0.78f)),
            ) {
                Text(
                    text = stringResource(if (isUser) R.string.settings_theme_preview_hello else R.string.settings_theme_preview_reply),
                    style = ChatBodyTypography.style(MaterialTheme.typography.bodyMedium, chatPrefs, style?.fontScale ?: 1f),
                    modifier = Modifier.padding(style?.bubblePadding() ?: if (isUser) MusePaddings.bubbleInner else MusePaddings.cardInner),
                )
            }
        }
    }
}
