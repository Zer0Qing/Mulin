@file:Suppress("FunctionNaming", "LongMethod", "LongParameterList", "UnusedParameter")

package io.zer0.muse.ui.translate

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.readableTextColor
import io.zer0.muse.ui.theme.semiLarge

@Composable
internal fun StylePickerDialog(
    currentStyle: String,
    customStyles: List<TranslateViewModel.CustomStyle>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onManageCustomStyles: () -> Unit,
) {
    val styles = remember(customStyles) {
        TranslateViewModel.TRANSLATION_STYLES + customStyles.map { it.name }
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.translate_page_style_label),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                styles.forEach { style ->
                    val selected = style == currentStyle
                    val labelResId = TranslateViewModel.translationStyleLabelResId(style)
                    Surface(
                        onClick = { onSelect(style) },
                        shape = MuseShapes.semiLarge,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = labelResId?.let { stringResource(it) } ?: style,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            if (selected) {
                                Icon(
                                    imageVector = MuseIcons.check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                                )
                            }
                        }
                    }
                }
                MuseDivider(
                    startIndent = 0.dp,
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
                Surface(
                    onClick = {
                        onDismiss()
                        onManageCustomStyles()
                    },
                    shape = MuseShapes.semiLarge,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    ) {
                        Icon(
                            imageVector = MuseIcons.plus,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                        Text(
                            text = stringResource(R.string.translate_page_custom_style_add),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

// ── 批量翻译对话框 ──

/**
 * 批量翻译对话框 — 输入多段文本(每行一段),一次性翻译并展示结果。
 */
@Composable
internal fun BatchTranslateDialog(
    translating: Boolean,
    results: List<TranslateViewModel.BatchResult>,
    error: String?,
    targetLanguage: String,
    onDismiss: () -> Unit,
    onCancel: () -> Unit,
    onInputChange: () -> Unit,
    onTranslate: (List<String>) -> Unit,
    onCopyResults: (List<TranslateViewModel.BatchResult>) -> Unit,
) {
    var inputText by rememberSaveable { mutableStateOf("") }
    val texts = remember(inputText) { inputText.lineSequence().map(String::trim).filter(String::isNotEmpty).toList() }
    val colors = MaterialTheme.colorScheme
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        maxHeightFraction = 0.9f,
        scrollContent = false,
        headerContent = {
            Text(
                stringResource(R.string.translate_page_batch_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface,
            )
        },
        footerContent = {
            MuseDivider(startIndent = MuseElevation.none)
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = MuseSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                val canCopy = results.isNotEmpty()
                MuseCapsuleButton(
                    text = stringResource(if (canCopy) R.string.translate_page_copy else R.string.common_close),
                    onClick = { if (canCopy) onCopyResults(results) else onDismiss() },
                    modifier = Modifier.weight(1f),
                    variant = IosCapsuleButtonVariant.Secondary,
                )
                MuseCapsuleButton(
                    text = stringResource(if (translating) R.string.common_cancel else R.string.translate_page_batch_run),
                    onClick = { if (translating) onCancel() else onTranslate(texts) },
                    modifier = Modifier.weight(1f),
                    enabled = translating || texts.isNotEmpty(),
                )
            }
        },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(bottom = MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            item(key = "translation_input") {
                Text(
                    translateLanguageDisplay(targetLanguage, stringResource(R.string.translate_source_auto)),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = MuseSpacing.sm),
                )
                MuseTextField(
                    value = inputText,
                    onValueChange = {
                        inputText = it
                        onInputChange()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.translate_page_batch_input_hint)) },
                    enabled = !translating,
                    minLines = 3,
                    maxLines = 7,
                )
            }
            if (translating) {
                item(key = "translation_progress") {
                    MuseIndeterminateProgressBar()
                    Text(
                        stringResource(R.string.translate_page_batch_translating),
                        modifier = Modifier.padding(top = MuseSpacing.xs),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (error != null) {
                item(key = "translation_failure") {
                    Surface(shape = MuseShapes.large, color = colors.errorContainer) {
                        Text(
                            text = error,
                            color = readableTextColor(colors.onErrorContainer, colors.errorContainer),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
                                .padding(MuseSpacing.md),
                        )
                    }
                }
            }
            if (results.isNotEmpty()) {
                item(key = "translation_result_count") {
                    MuseDivider(Modifier.padding(bottom = MuseSpacing.sm), startIndent = MuseElevation.none)
                    Text(
                        stringResource(R.string.translate_page_batch_results_title, results.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurface,
                    )
                }
            }
            items(results) { result ->
                val fill = colors.surfaceContainerHigh
                Surface(shape = MuseShapes.large, color = fill, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(MuseSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            result.original,
                            style = MaterialTheme.typography.labelMedium,
                            color = readableTextColor(colors.onSurfaceVariant, fill),
                        )
                        Text(result.translated, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
                    }
                }
            }
        }
    }
}

// ── 自定义风格管理对话框 ──

/**
 * 自定义风格管理对话框 — 添加/删除自定义风格。
 */
@Composable
internal fun CustomStyleDialog(
    customStyles: List<TranslateViewModel.CustomStyle>,
    onDismiss: () -> Unit,
    onAdd: (name: String, prompt: String) -> Unit,
    onRemove: (name: String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var prompt by rememberSaveable { mutableStateOf("") }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.translate_page_custom_style_add),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                if (customStyles.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        customStyles.forEach { cs ->
                            Surface(
                                shape = MuseShapes.large,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = cs.name,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        if (cs.prompt.isNotEmpty()) {
                                            Text(
                                                text = cs.prompt,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    MuseTactileButton(
                                        icon = MuseIcons.trash,
                                        onClick = { onRemove(cs.name) },
                                        contentDescription = stringResource(
                                            R.string.common_delete,
                                        ),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        size = MuseIconSizes.touchTarget,
                                        iconSize = MuseIconSizes.iconSmall,
                                    )
                                }
                            }
                        }
                    }
                    MuseDivider(
                        startIndent = 0.dp,
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                }
                MuseTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.translate_page_custom_style_name)) },
                    singleLine = true,
                )
                MuseTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.translate_page_custom_style_prompt)) },
                    minLines = 2,
                    maxLines = 4,
                )
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = name.isNotBlank(),
        onConfirm = {
            if (name.isBlank()) return@MuseDialog
            onAdd(name.trim(), prompt.trim())
            name = ""
            prompt = ""
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

// ── 术语表管理对话框 ──

/**
 * 术语表管理对话框 — 添加/删除原文→译文映射。
 */
@Composable
internal fun GlossaryDialog(
    glossary: Map<String, String>,
    onDismiss: () -> Unit,
    onAdd: (original: String, translated: String) -> Boolean,
    onRemove: (original: String) -> Unit,
) {
    var original by rememberSaveable { mutableStateOf("") }
    var translated by rememberSaveable { mutableStateOf("") }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.translate_page_glossary_title),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Text(
                    text = stringResource(R.string.translate_page_glossary_count, glossary.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (glossary.isEmpty()) {
                    Text(
                        text = stringResource(R.string.translate_page_glossary_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        glossary.forEach { (src, dst) ->
                            Surface(
                                shape = MuseShapes.large,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = src,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Icon(
                                            imageVector = MuseIcons.swapHorizontal,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconTiny),
                                        )
                                        Text(
                                            text = dst,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    MuseTactileButton(
                                        icon = MuseIcons.trash,
                                        onClick = { onRemove(src) },
                                        contentDescription = stringResource(
                                            R.string.common_delete,
                                        ),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        size = MuseIconSizes.touchTarget,
                                        iconSize = MuseIconSizes.iconSmall,
                                    )
                                }
                            }
                        }
                    }
                    MuseDivider(
                        startIndent = 0.dp,
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MuseTextField(
                        value = original,
                        onValueChange = { original = it },
                        modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.translate_page_glossary_original)) },
                        singleLine = true,
                    )
                    MuseTextField(
                        value = translated,
                        onValueChange = { translated = it },
                        modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.translate_page_glossary_translated)) },
                        singleLine = true,
                    )
                }
            }
        },
        confirmText = stringResource(R.string.translate_page_glossary_add),
        confirmEnabled = original.isNotBlank() && translated.isNotBlank(),
        onConfirm = {
            if (original.isBlank() || translated.isBlank()) return@MuseDialog
            if (!onAdd(original.trim(), translated.trim())) return@MuseDialog
            original = ""
            translated = ""
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}
