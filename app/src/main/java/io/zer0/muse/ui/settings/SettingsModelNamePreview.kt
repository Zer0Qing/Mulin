package io.zer0.muse.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.chat.replyReasoningMetadata
import io.zer0.muse.ui.common.forReading
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.BubbleSkin
import io.zer0.muse.ui.theme.BubbleSkinResolver
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.LocalMuseHighContrast
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.bubbleOutline
import io.zer0.muse.ui.theme.bubblePadding
import io.zer0.muse.ui.theme.bubbleShape
import io.zer0.muse.ui.theme.rememberBubbleColors
import io.zer0.muse.ui.theme.resolveChatTextPaint
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import io.zer0.muse.data.primaryLocale

private const val PREVIEW_MODEL = "Qwen3-8B"
private val previewTime = LocalTime.of(14, 30)

@Composable
internal fun SettingsModelNamePreview(prefs: ChatPreferences, assistantChat: Boolean, skin: BubbleSkin? = null) {
    val model = replyReasoningMetadata(
        raw = null,
        showModel = if (assistantChat) prefs.agentShowModelName else prefs.forReading().showModelName,
        modelLabel = PREVIEW_MODEL,
    )
    val time = if (prefs.showTimestamp) {
        val pattern = if (prefs.use24Hour) MuseDateFormats.TIME_SHORT else MuseDateFormats.TIME_12H
        previewTime.format(DateTimeFormatter.ofPattern(pattern, LocalConfiguration.current.primaryLocale()))
    } else {
        null
    }
    val canvas = MaterialTheme.colorScheme.background
    val skinStyle = skin?.let { BubbleSkinResolver.resolve(it, BubbleRole.ASSISTANT, LocalIsDarkTheme.current).style }
    val colors = rememberBubbleColors(prefs, BubbleRole.ASSISTANT, skinStyle)
    val bubbleless = prefs.assistantBubbleless
    val bodyColor = if (bubbleless) MaterialTheme.colorScheme.onSurface else colors.content
    val paint = resolveChatTextPaint(
        preferences = prefs,
        role = BubbleRole.ASSISTANT,
        defaultColor = bodyColor,
        surface = if (bubbleless) canvas else colors.surface.compositeOver(canvas),
        highContrast = LocalMuseHighContrast.current,
        backgroundIsDark = canvas.luminance() < 0.5f,
    )
    val bubble = if (bubbleless) {
        Modifier.fillMaxWidth()
    } else {
        val shape = skinStyle?.bubbleShape(BubbleRole.ASSISTANT)
            ?: MuseBubbleStyles.assistantBubbleShape(prefs.bubbleRadius.coerceIn(0, MuseCornerRadius.MEGA).toFloat())
        val width = if (prefs.bubbleFullWidth) Modifier.fillMaxWidth() else Modifier
        val outline = if (skinStyle == null) {
            Modifier.border(MuseBorderWidth.hairline, colors.customOutline ?: MuseBubbleStyles.assistantBorderColor(), shape)
        } else {
            skinStyle.bubbleOutline()?.let { Modifier.border(it, shape) } ?: Modifier
        }
        width.clip(shape).background(colors.surface).then(outline)
            .padding(skinStyle?.bubblePadding() ?: MusePaddings.bubbleInner)
    }
    val bodyStyle = ChatBodyTypography.style(MaterialTheme.typography.bodyMedium, prefs)
    val metaStyle = MaterialTheme.typography.labelSmall
    val metaColor = MaterialTheme.colorScheme.onSurfaceVariant
    val feedback = rememberSettingsFeedback(model to time)
    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner)
            .clip(MuseShapes.medium).background(canvas).settingsFeedback(feedback, metaColor).padding(MusePaddings.contentGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
    ) {
        Text(stringResource(R.string.ux89_settings_model_preview_title), style = metaStyle, color = metaColor)
        if (!assistantChat && time != null) {
            Text(time, style = metaStyle, color = metaColor)
        }
        Column(modifier = bubble, verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap)) {
            Text(
                text = stringResource(R.string.ux89_settings_model_preview_reply),
                style = bodyStyle.copy(background = paint.backdrop ?: bodyStyle.background),
                color = paint.foreground,
            )
            if (assistantChat && (model != null || time != null)) {
                Text(
                    text = listOfNotNull(model, time).joinToString(" · "),
                    style = metaStyle,
                    color = bodyColor.copy(alpha = MuseAlpha.subtleBorder),
                )
            }
        }
        if (!assistantChat && model != null) {
            Text(model, modifier = Modifier.fillMaxWidth(), style = metaStyle, color = metaColor, textAlign = TextAlign.End)
        }
    }
}
