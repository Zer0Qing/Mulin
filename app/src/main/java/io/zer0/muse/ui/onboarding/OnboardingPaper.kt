@file:Suppress("LongParameterList")

package io.zer0.muse.ui.onboarding

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.OnboardingProgress
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseSettingsIcon
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.settings.MuseClassicHomeLayoutSketch
import io.zer0.muse.ui.settings.labelResource
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.util.AppLocales

@Composable
internal fun OnboardingPaperPage(
    page: Int,
    enabled: Boolean,
    @StringRes error: Int?,
    onBack: () -> Unit,
    @StringRes primaryLabel: Int,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    @StringRes secondaryLabel: Int? = null,
    onSecondary: () -> Unit = {},
    @StringRes secondaryHint: Int? = null,
    primaryEnabled: Boolean = true,
    primaryLoading: Boolean = !enabled,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        // Make the whole page scroll when the keyboard or a short window leaves little room for the form.
        val compactHeight = maxHeight < MuseIconSizes.touchTarget * 7
        val scrollState = key(page) { rememberScrollState() }
        Column(
            Modifier.widthIn(max = MuseSpacing.xxxl * 16)
                .fillMaxWidth()
                .then(if (compactHeight) Modifier.verticalScroll(scrollState) else Modifier.fillMaxHeight()),
        ) {
            PaperProgress(page, enabled, onBack)
            PaperDivider()
            Column(
                Modifier.fillMaxWidth()
                    .then(if (compactHeight) Modifier else Modifier.weight(1f).verticalScroll(scrollState))
                    .padding(horizontal = MuseSettingsSizes.horizontalPadding, vertical = MuseSpacing.lg),
                content = content,
            )
            PaperDivider()
            Column(
                modifier = Modifier.fillMaxWidth().background(colors.surface).padding(
                    start = MuseSettingsSizes.horizontalPadding,
                    end = MuseSettingsSizes.horizontalPadding,
                    top = MuseSpacing.sm,
                    bottom = MuseSpacing.sm,
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (error != null) {
                    OnboardingError(error, Modifier.fillMaxWidth().padding(bottom = MuseSpacing.sm))
                }
                MuseCapsuleButton(
                    text = stringResource(primaryLabel),
                    onClick = onPrimary,
                    enabled = enabled && primaryEnabled,
                    fillWidth = false,
                    trailingIcon = MuseIcons.arrowRight,
                    loading = primaryLoading,
                    labelMaxLines = 3,
                    modifier = Modifier.align(Alignment.End),
                )
                if (secondaryLabel != null) {
                    MuseCapsuleButton(
                        text = stringResource(secondaryLabel),
                        onClick = onSecondary,
                        enabled = enabled,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        labelMaxLines = 3,
                        modifier = Modifier.align(Alignment.End),
                    )
                }
                if (secondaryHint != null) {
                    Text(
                        text = stringResource(secondaryHint, stringResource(R.string.settings_paper_providers)),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PaperProgress(step: Int, enabled: Boolean, onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = MaterialTheme.accentColors.accent
    val stepCount = OnboardingProgress.pages.size
    val spokenProgress = stringResource(R.string.onboarding_step_progress, step, stepCount)
    Row(
        Modifier.fillMaxWidth().padding(start = MuseSpacing.sm, end = MuseSpacing.xxl),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuseTactileButton(
            icon = MuseIcons.arrowLeft,
            contentDescription = stringResource(R.string.action_back),
            enabled = enabled,
            onClick = onBack,
        )
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(stepCount) { index ->
                val active = index + 1 == step
                Box(
                    Modifier.size(
                        width = if (active) MuseSpacing.xl else MuseSpacing.sm,
                        height = MuseBorderWidth.thick,
                    ).background(if (active) accent else colors.outlineVariant, CircleShape),
                )
            }
        }
        Spacer(Modifier.width(MuseSpacing.sm))
        Text(
            stringResource(R.string.onboarding_paper_progress, step, stepCount),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.clearAndSetSemantics { contentDescription = spokenProgress },
        )
    }
}

@Composable
internal fun OnboardingPrimaryAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = label,
        onClick = onClick,
        enabled = enabled,
        trailingIcon = MuseIcons.arrowRight,
        loading = !enabled,
    )
}

@Composable
internal fun OnboardingError(@StringRes message: Int, modifier: Modifier = Modifier) {
    Text(
        stringResource(message),
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
    )
}

@Composable
internal fun PaperTitle(@StringRes label: Int) {
    Text(
        stringResource(label),
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineLarge,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
internal fun PaperDescription(@StringRes label: Int, modifier: Modifier = Modifier) {
    Text(
        stringResource(label),
        modifier = modifier.padding(top = MuseSpacing.sm),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun PaperSection(@StringRes label: Int) {
    Text(
        stringResource(label),
        modifier = Modifier.padding(top = MuseSpacing.xl, bottom = MuseSpacing.xs).semantics { heading() },
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun PaperRow(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    value: String? = null,
    icon: ImageVector? = null,
    trailing: ImageVector = MuseIcons.chevronRight,
    isSelected: Boolean? = null,
) {
    MuseListItem(
        modifier = if (isSelected == null) {
            Modifier
        } else {
            Modifier.semantics {
                selected = isSelected
                role = Role.RadioButton
            }
        },
        onClick = onClick.takeIf { enabled },
        headlineContent = { Text(label) },
        supportingContent = value?.let { { Text(it) } },
        leadingContent = icon?.let { { MuseSettingsIcon(it) } },
        trailingContent = {
            Icon(trailing, null, Modifier.size(MuseIconSizes.iconTiny), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        settingsRow = true,
    )
}

@Composable
internal fun PaperDivider() {
    MuseDivider()
}

@Composable
internal fun PaperPreferences(
    language: String,
    onLanguage: (String) -> Unit,
    layout: HomeLayoutMode,
    onLayout: (HomeLayoutMode) -> Unit,
    onRestore: () -> Unit,
    enabled: Boolean,
    purpose: Ui106OnboardPurpose? = null,
    onPurpose: (Ui106OnboardPurpose) -> Unit = {},
) {
    var showLanguages by rememberSaveable { mutableStateOf(false) }
    val languages = listOf(AppLocales.SYSTEM to stringResource(R.string.settings_theme_follow_system)) +
        AppLocales.Language.entries.map { it.code to stringResource(it.labelRes) }
    val selectedLanguage = AppLocales.normalizeSelection(language)
    PaperMark()
    PaperTitle(R.string.onboarding_paper_preferences)
    Ui106OnboardPurposeOptions(purpose, enabled, onPurpose)

    PaperSection(R.string.onboarding_paper_choose_layout)
    PaperLayoutChoices(layout, enabled, onLayout)

    PaperSection(R.string.ui106_onboard_setup_options)
    PaperRow(
        label = stringResource(R.string.onboarding_paper_language),
        value = languages.first { it.first == selectedLanguage }.second,
        icon = MuseIcons.languages,
        enabled = enabled,
        onClick = { showLanguages = true },
    )
    PaperDivider()
    PaperRow(
        label = stringResource(R.string.onboarding_paper_restore),
        icon = MuseIcons.cloudDownload,
        enabled = enabled,
        onClick = onRestore,
    )
    if (showLanguages) {
        MuseSelectionSheet(
            title = stringResource(R.string.onboarding_paper_language),
            onDismissRequest = { showLanguages = false },
        ) {
            Column(Modifier.selectableGroup()) {
                languages.forEach { (code, label) ->
                    PaperRow(
                        label = label,
                        isSelected = code == selectedLanguage,
                        trailing = if (code == selectedLanguage) MuseIcons.check else MuseIcons.chevronRight,
                        enabled = enabled,
                        onClick = {
                            showLanguages = false
                            if (code != selectedLanguage) onLanguage(code)
                        },
                    )
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PaperLayoutChoices(layout: HomeLayoutMode, enabled: Boolean, onLayout: (HomeLayoutMode) -> Unit) {
    val largeText = LocalDensity.current.fontScale > 1.3f
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            maxItemsInEachRow = if (largeText || maxWidth < MuseIconSizes.touchTarget * 5) 1 else 2,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            HomeLayoutMode.selectableEntries.forEach { mode ->
                val selected = layout.normalized() == mode
                Column(
                    Modifier.weight(1f)
                        .clip(MuseShapes.small)
                        .selectable(selected, enabled = enabled, role = Role.RadioButton) { onLayout(mode) },
                ) {
                    PaperLayoutThumbnail(mode, selected)
                    Row(
                        Modifier.fillMaxWidth().padding(top = MuseSpacing.xs, bottom = MuseSpacing.xxs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(mode.labelResource),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (selected) {
                            Icon(MuseIcons.check, null, Modifier.size(MuseIconSizes.iconSmallTiny), tint = paperMarkColor())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaperLayoutThumbnail(layout: HomeLayoutMode, selected: Boolean) {
    if (layout == HomeLayoutMode.MUSE_CLASSIC) {
        MuseClassicHomeLayoutSketch(selected)
        return
    }
    val colors = MaterialTheme.colorScheme
    val rule = colors.outlineVariant
    val shape = MuseShapes.small
    Box(
        Modifier.fillMaxWidth().height(MuseIconSizes.iconEmpty + MuseSpacing.lg)
            .clip(shape)
            .background(colors.surfaceVariant)
            .border(MuseBorderWidth.thin, if (selected) paperMarkColor() else rule, shape)
            .clearAndSetSemantics {},
    ) {
        Column(
            Modifier.fillMaxWidth().padding(start = MuseSpacing.lg, top = MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            listOf(0.58f, 0.43f, 0.58f).forEach { width ->
                Box(Modifier.fillMaxWidth(width).height(MuseSpacing.xs).background(rule))
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).padding(vertical = MuseSpacing.sm)
                .fillMaxWidth(0.64f).height(MuseSpacing.md)
                .background(colors.background, CircleShape),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) { index ->
                Box(
                    Modifier.size(if (index == 0) MuseSpacing.xs else MuseSpacing.xxs)
                        .background(if (index == 0) colors.onSurface else rule, CircleShape),
                )
            }
        }
        if (layout == HomeLayoutMode.DRAWER) {
            Column(
                Modifier.fillMaxWidth(0.59f).fillMaxHeight()
                    .background(colors.background)
                    .border(MuseBorderWidth.thin, rule),
            ) {
                repeat(4) {
                    Spacer(Modifier.weight(1f))
                    PaperDivider()
                }
            }
        }
    }
}

@Composable
private fun PaperMark() {
    Icon(
        painterResource(R.drawable.onboarding_mulin_mark),
        null,
        Modifier.padding(bottom = MuseSpacing.lg).size(MuseIconSizes.iconLarge),
        tint = paperMarkColor(),
    )
}

@Composable
private fun paperMarkColor(): Color = colorResource(
    if (LocalIsDarkTheme.current) R.color.onboarding_mark_dark else R.color.onboarding_mark_light,
)
