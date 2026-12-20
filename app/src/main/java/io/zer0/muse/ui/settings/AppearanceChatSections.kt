package io.zer0.muse.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.ChatBackgroundTarget
import io.zer0.muse.data.ChatGradient
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.brush
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.NumberFormat
import kotlin.math.roundToInt
import io.zer0.muse.data.primaryLocale

@Composable
internal fun ChatTypographySection(
    prefs: ChatPreferences,
    scope: CoroutineScope,
    update: suspend ((ChatPreferences) -> ChatPreferences) -> Unit,
) {
    val defaults = remember { ChatPreferences() }
    var fontDraft by remember { mutableStateOf<Float?>(null) }
    var spacingDraft by remember { mutableStateOf<Float?>(null) }
    var fontRevision by remember { mutableIntStateOf(0) }
    var spacingRevision by remember { mutableIntStateOf(0) }
    val font = fontDraft ?: prefs.messageFontScale.coerceIn(ChatBodyTypography.fontScaleRange)
    val spacing = spacingDraft ?: prefs.messageLetterSpacingEm.coerceIn(ChatBodyTypography.spacingRange)
    val locale = LocalConfiguration.current.primaryLocale()
    val percent = remember(locale) { NumberFormat.getPercentInstance(locale) }
    val spacingValue = stringResource(R.string.settings_chat_spacing_value, String.format(locale, "%.2f", spacing))
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)

    CardGroup(title = { Text(stringResource(R.string.settings_chat_typography_section)) }) {
        content(key = "bubble_preview") {
            BubblePreviewPanel(prefs = prefs.copy(messageFontScale = font, messageLetterSpacingEm = spacing))
        }
        content(key = "font_scale_slider") {
            SettingsSliderRow(
                title = stringResource(R.string.settings_chat_message_font_size),
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.MessageFontSize),
                value = font,
                valueRange = ChatBodyTypography.fontScaleRange,
                steps = 8,
                valueText = percent.format(font),
                onValueChange = {
                    fontRevision++
                    fontDraft = (it * 100).roundToInt() / 100f
                },
                onValueChangeFinished = {
                    fontDraft?.let { chosen ->
                        val revision = fontRevision
                        persistAppearanceChoice(scope, saveFailure, onSettled = {
                            if (fontRevision == revision) fontDraft = null
                        }) { update { it.copy(messageFontScale = chosen) } }
                    }
                },
            )
        }
        content(key = "letter_spacing_slider") {
            SettingsSliderRow(
                title = stringResource(R.string.settings_chat_letter_spacing),
                value = spacing,
                valueRange = ChatBodyTypography.spacingRange,
                steps = 7,
                valueText = spacingValue,
                onValueChange = {
                    spacingRevision++
                    spacingDraft = (it * 100).roundToInt() / 100f
                },
                onValueChangeFinished = {
                    spacingDraft?.let { chosen ->
                        val revision = spacingRevision
                        persistAppearanceChoice(scope, saveFailure, onSettled = {
                            if (spacingRevision == revision) spacingDraft = null
                        }) { update { it.copy(messageLetterSpacingEm = chosen) } }
                    }
                },
            )
        }
        item(key = "typography_reset", headlineContent = {
            MuseCapsuleButton(
                text = stringResource(R.string.settings_chat_reset_typography),
                enabled = font != defaults.messageFontScale || spacing != defaults.messageLetterSpacingEm,
                fillWidth = false,
                variant = IosCapsuleButtonVariant.Text,
                onClick = {
                    val fontReset = ++fontRevision
                    val spacingReset = ++spacingRevision
                    fontDraft = defaults.messageFontScale
                    spacingDraft = defaults.messageLetterSpacingEm
                    persistAppearanceChoice(scope, saveFailure, onSettled = {
                        if (fontRevision == fontReset) fontDraft = null
                        if (spacingRevision == spacingReset) spacingDraft = null
                    }) {
                        update {
                            it.copy(
                                messageFontScale = defaults.messageFontScale,
                                messageLetterSpacingEm = defaults.messageLetterSpacingEm,
                            )
                        }
                    }
                },
            )
        })
    }
}

internal fun persistAppearanceChoice(scope: CoroutineScope, saveFailure: String, onSettled: () -> Unit = {}, write: suspend () -> Unit) {
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            // A confirmed choice belongs to DataStore even if the settings page is immediately closed.
            withContext(NonCancellable) { write() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            Logger.w("AppearanceSettings", "Could not save appearance settings", error)
            MuseToast.show(saveFailure)
        } finally {
            onSettled()
        }
    }
}

internal data class ChatBackgrounds(val light: String?, val dark: String?, val gradient: ChatGradient?)

@Composable
internal fun rememberChatBackgrounds(settings: SettingsRepository): ChatBackgrounds? = remember(settings) {
    combine(settings.chatBackgroundFlow, settings.chatBackgroundDarkFlow, settings.chatGradientFlow, ::ChatBackgrounds)
}.collectAsStateWithLifecycle(initialValue = null).value

/** The editor and its previews share a single snapshot. An emitted null wallpaper is a valid choice. */
@Composable
internal fun ChatBackgroundSection(
    settings: SettingsRepository,
    scope: CoroutineScope,
    backgrounds: ChatBackgrounds? = rememberChatBackgrounds(settings),
    translucentMoodBackground: Boolean? = null,
) {
    val (chatBackground, darkBg, chatGradient) = backgrounds ?: return
    val editor = rememberChatBackgroundEditor(settings, key = "appearance")
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)

    CardGroup(title = { Text(stringResource(R.string.settings_chat_background_section)) }) {
        item(
            key = "bg_light",
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Wallpaper),
            headlineContent = { Text(stringResource(R.string.settings_chat_background_title)) },
            supportingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    Text(stringResource(R.string.settings141_chat_background_scope))
                    ChatBackgroundButtons(editor, ChatBackgroundTarget.Default, chatBackground)
                }
            },
        )
        item(
            key = "bg_dark",
            headlineContent = { Text(stringResource(R.string.settings_chat_background_dark_title)) },
            supportingContent = { ChatBackgroundButtons(editor, ChatBackgroundTarget.Dark, darkBg) },
        )
        content(key = "bg_gradient") {
            val hasWallpaper = !chatBackground.isNullOrBlank() || (LocalIsDarkTheme.current && !darkBg.isNullOrBlank())
            ChatGradientChoices(chatGradient, hasWallpaper) { chosen ->
                persistAppearanceChoice(scope, saveFailure) { settings.saveChatGradient(chosen) }
            }
        }
        val previewWallpaper = darkBg?.takeIf { LocalIsDarkTheme.current && it.isNotBlank() }
            ?: chatBackground?.takeIf(String::isNotBlank)
        moodBackgroundItem(settings, scope, previewWallpaper, chatGradient, translucentMoodBackground)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatGradientChoices(selected: ChatGradient?, hasWallpaper: Boolean, onSelect: (ChatGradient?) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(stringResource(R.string.settings_chat_gradient_title), style = MaterialTheme.typography.titleMedium)
        if (hasWallpaper) {
            Text(
                stringResource(R.string.settings_chat_gradient_wallpaper_active),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            (listOf(R.string.settings_chat_gradient_none to null) + ChatGradientPresets).forEach { (title, gradient) ->
                val isSelected = selected == gradient
                val shape = MuseShapes.small
                Column(
                    modifier = Modifier
                        .clip(shape)
                        .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(gradient) })
                        .padding(MuseSpacing.xs),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Box(
                        modifier = Modifier.size(MusePaddings.touchTarget)
                            .clip(shape)
                            .then(
                                if (gradient == null) {
                                    Modifier.background(MaterialTheme.colorScheme.surfaceVariant)
                                } else {
                                    Modifier.background(gradient.brush())
                                },
                            )
                            .border(
                                if (isSelected) MuseBorderWidth.thick else MuseBorderWidth.thin,
                                if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                shape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            Icon(
                                MuseIcons.check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(MuseIconSizes.iconMedium)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                            )
                        }
                    }
                    Text(stringResource(title), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

private val ChatGradientPresets = listOf(
    R.string.settings_chat_gradient_morning to ChatGradient(0xFFE3F2FDL, 0xFF90CAF9L),
    R.string.settings_chat_gradient_ocean to ChatGradient(0xFF1A2980L, 0xFF26D0CEL),
    R.string.settings_chat_gradient_night to ChatGradient(0xFF0F2027L, 0xFF2C5364L),
    R.string.settings_chat_gradient_gold to ChatGradient(0xFFFCEABBL, 0xFFF8B500L),
    R.string.settings_chat_gradient_jade to ChatGradient(0xFF43C6ACL, 0xFF191654L),
    R.string.settings_chat_gradient_sunset to ChatGradient(0xFF800000L, 0xFFE8B298L),
)
