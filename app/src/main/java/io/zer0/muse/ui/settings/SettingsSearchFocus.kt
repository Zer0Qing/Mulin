package io.zer0.muse.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import io.zer0.muse.R
import io.zer0.muse.ui.navigation.navigateSingleTop
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.coroutines.delay

// 先定位到懒列表中的卡片，卡片组合后再请求露出具体控件。
internal enum class SettingsSearchFocus(val title: Int, val card: Int) {
    InterfaceFontSize(R.string.settings_screen_entry_font_size, 0),
    DisplayMode(R.string.settings_paper_display_mode, 0),
    HighContrast(R.string.settings_theme_high_contrast, 0),
    SystemPalette(R.string.settings_theme_dynamic_color, 0),
    UserTextColor(R.string.settings_chat_text_color_own, 0),
    AssistantTextColor(R.string.settings_chat_text_color_assistant, 0),
    ClassicConversationHeader(R.string.settings_chat_classic_conversation_header, 0),
    Timestamp(R.string.settings_screen_entry_timestamps, 2),
    QuickActions(R.string.settings_chat_quick_customize, 4),
    Streaming(R.string.settings_chat_streaming, 8),
    FastReply(R.string.settings_chat_fast_reply, 8),
    AutoScroll(R.string.settings_screen_entry_auto_scroll, 8),
    EnterSend(R.string.settings_screen_entry_enter_send, 8),
    Haptic(R.string.settings_chat_haptic, 8),
    PredictiveBack(R.string.settings_chat_predictive_back, 8),
    ToolRounds(R.string.settings_chat_tool_rounds, 10),
    Chunking(R.string.settings_screen_entry_chunking, 6),
    Engine(R.string.settings_web_search_engine, 0),
    Feedback(R.string.settings_about_feedback, 2),
    Support(R.string.author_support_title, 2),
    AutoUpdate(R.string.settings_about_auto_update, 3),
    MemoryCompression(R.string.settings_experiments_long_memory_compression, 0),
    MemoryEnabled(R.string.settings_screen_entry_memory_toggle, 0),
    ProactiveEnabled(R.string.ux89_settings_proactive_reminders, 0),
}

internal const val UI106_FOCUS_HIGHLIGHT_MS = 1600L
private const val FOCUS_KEY = "settings.search.focus"
internal val LocalSettingsSearchFocus = compositionLocalOf<SettingsSearchFocus?> { null }

internal fun NavHostController.openSettingsResult(action: SettingsEntryAction.Navigate, title: Int) {
    navigateSingleTop(action.route)
    val focus = SettingsSearchFocus.entries.firstOrNull { it.title == title }
    currentBackStackEntry?.savedStateHandle?.set(FOCUS_KEY, focus?.name)
}

@Composable
internal fun SettingsSearchLanding(entry: NavBackStackEntry, content: @Composable () -> Unit) {
    val focusFlow = remember(entry) { entry.savedStateHandle.getStateFlow<String?>(FOCUS_KEY, null) }
    val name by focusFlow.collectAsStateWithLifecycle()
    val focus = SettingsSearchFocus.entries.firstOrNull { it.name == name }
    key(focus) {
        CompositionLocalProvider(LocalSettingsSearchFocus provides focus, content = content)
    }
}

internal fun Modifier.settingsSearchTarget(target: SettingsSearchFocus, requestKeyboardFocus: Boolean = false): Modifier = composed {
    if (LocalSettingsSearchFocus.current != target) return@composed this
    val requester = remember { BringIntoViewRequester() }
    val focus = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    var requested by rememberSaveable(target) { mutableStateOf(false) }
    var highlighted by remember(target) { mutableStateOf(false) }
    LaunchedEffect(requester, target) {
        if (!requested) {
            withFrameNanos { }
            requester.bringIntoView()
            if (requestKeyboardFocus && input.inputMode == InputMode.Keyboard) focus.requestFocus()
            requested = true
            highlighted = true
            delay(UI106_FOCUS_HIGHLIGHT_MS)
            highlighted = false
        }
    }
    val positioned = bringIntoViewRequester(requester)
        .testTag("settings-search-target-${target.name}")
        .ui106SearchHighlight(highlighted)
    if (requestKeyboardFocus) positioned.focusRequester(focus) else positioned
}

internal fun Modifier.ui106SearchHighlight(visible: Boolean): Modifier = composed {
    val target = if (visible) 1f else 0f
    val motion = if (MuseMotion.isReducedMotion()) {
        null
    } else {
        animateFloatAsState(
            targetValue = target,
            animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
            label = "settings search landing",
        )
    }
    val ink = MaterialTheme.colorScheme.primary
    drawWithContent {
        val strength = motion?.value ?: target
        if (strength > 0f) drawRect(ink.copy(alpha = MuseAlpha.rowPressed * strength))
        drawContent()
        if (strength > 0f) {
            val width = MuseBorderWidth.thick.toPx()
            drawRect(
                color = ink.copy(alpha = strength),
                topLeft = Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f, 0f),
                size = Size(width, size.height),
            )
        }
    }
}
