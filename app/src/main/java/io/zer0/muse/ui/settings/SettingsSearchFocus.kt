package io.zer0.muse.ui.settings

import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

// 卡片键只用于找到懒加载容器。实际落点由行自身声明，与语言、标题和条件插入的卡片无关。
enum class SettingsSearchFocus(internal val title: Int, internal val cardKey: String?) {
    InterfaceFontSize(R.string.settings_screen_entry_font_size, "font_size"),
    DisplayMode(R.string.settings_paper_display_mode, "theme"),
    HighContrast(R.string.settings_theme_high_contrast, "theme"),
    SystemPalette(R.string.settings_theme_dynamic_color, "theme"),
    ScheduledTheme(R.string.settings_screen_entry_scheduled_theme, "theme"),
    Layout(R.string.settings_home_layout_title, "startup"),
    UserTextColor(R.string.settings_chat_text_color_own, "chat_style"),
    AssistantTextColor(R.string.settings_chat_text_color_assistant, "chat_style"),
    MoodBackground(R.string.settings_chat_mood_background, "chat_style"),
    ClassicConversationHeader(R.string.settings_chat_classic_conversation_header, "chat_message_display"),
    Timestamp(R.string.settings_screen_entry_timestamps, "chat_message_display"),
    QuickActions(R.string.settings_chat_quick_customize, "chat_interaction"),
    Streaming(R.string.settings_chat_streaming, "chat_replies"),
    FastReply(R.string.settings_chat_fast_reply, "chat_replies"),
    AutoScroll(R.string.settings_screen_entry_auto_scroll, "chat_interaction"),
    EnterSend(R.string.settings_screen_entry_enter_send, "chat_interaction"),
    Haptic(R.string.settings_chat_haptic, "chat_interaction"),
    PredictiveBack(R.string.settings_chat_predictive_back, "chat_interaction"),
    ToolRounds(R.string.settings_chat_tool_rounds, "chat_tools"),
    ProcessResults(R.string.settings_chat_show_process_results, "chat_message_display"),
    ChatModel(R.string.settings_chat_show_model, "chat_message_display"),
    AgentModel(R.string.agent_show_model_name, "agent_display_group"),
    Chunking(R.string.settings_screen_entry_chunking, "rag_chunk_group"),
    RetrievalModel(R.string.settings_screen_entry_rag_model, "rag_embedding_group"),
    Engine(R.string.settings_web_search_engine, "web_search"),
    Feedback(R.string.settings_about_feedback, "about_feedback"),
    Support(R.string.author_support_title, "about_feedback"),
    AutoUpdate(R.string.settings_about_auto_update, "about_update"),
    MemoryCompression(R.string.settings_experiments_long_memory_compression, "experiments_features"),
    MemoryEnabled(R.string.settings_screen_entry_memory_toggle, "memory_system_group"),
    ProactiveEnabled(R.string.ux89_settings_proactive_reminders, "proactive_core_group"),
    DefaultThinking(R.string.chat_deep_thinking_cd, "model_behavior_group"),
    CompressPrompt(R.string.settings_memory_custom_compress_prompt, "model_behavior_group"),
    ImportBackup(R.string.settings_paper_restore, "data_backup"),
    Proxy(R.string.settings_screen_entry_proxy_switch, "proxy_enable_group"),
    KeepAwake(R.string.settings_memory_keep_awake, "keep_alive_background_policies"),
    AutoLaunch(R.string.settings_agent_boot_section, "keep_alive_background_policies"),
    SpeechRate(R.string.settings_screen_entry_tts_speed, "media_tts_core"),
    Voice(R.string.settings_media_tts_voice_selector, "media_tts_core"),
    ForceReasoning(R.string.settings_chat_force_reasoning, "chat_replies"),
    ReasoningLevel(R.string.thinking_global_level, "chat_replies"),
    Thinking(R.string.settings_chat_show_reasoning, "chat_message_display"),
    GroupThinking(R.string.settings_chat_group_show_reasoning, "chat_message_display"),
    AgentThinking(R.string.bot98_think_show_summary, "agent_display_group"),
    Process(R.string.chat_show_process, "chat_message_display"),
    Combine(R.string.ux91_fallback_combine_thinking_and_operations, "chat_message_display"),
    TimeFormat(R.string.settings_chat_24h, "chat_message_display"),
    SendNotice(R.string.settings_chat_show_composer_send_disclosure, "chat_interaction"),
    ReplyNotification(R.string.settings_memory_reply_notification, "chat_interaction"),
    ShareDefault(R.string.settings_shared_default_model, "main_models_group"),
    Similarity(R.string.settings_rag_similarity_threshold, "rag_retrieval_group"),
    ExportBackup(R.string.settings_backup_export, "data_backup"),
    Snapshots(R.string.settings_backup_log_title, "data_backup"),
    Wallpaper(R.string.settings_chat_background_title, "chat_style"),
    BriefingNotifications(R.string.daily_briefing_notifications, "proactive_content_group"),
    BriefingUnread(R.string.mu316_uisurface_briefing_unread_markers, "page_display"),
    Parallel(R.string.settings_experiments_parallel_tools_choice, "experiments_features"),
    Reflection(R.string.settings_experiments_self_reflection_choice, "experiments_features"),
    MoodRequest(R.string.settings_experiments_force_mood_choice, "experiments_features"),
    Logging(R.string.settings_experiments_debug_mode_choice, "experiments_diagnostics"),
    AddressBar(R.string.settings_browser_search_title, "browser_search"),
    Cache(R.string.data_management_clear_cache, "storage_maintenance"),
    InstalledPlugin(R.string.muse_plugins_tab_installed, "view_all_installed"),
    SystemNotifications(R.string.ui106_permissions_send, null),
    Market(R.string.muse_plugins_market_title, "plugin_tabs"),
    Details(R.string.settings_show_bot_execution_details, "agent_display_group"),
    ApiKey(R.string.settings_screen_entry_api_key, "provider_search_guide"),
    Preferences(R.string.settings_chat_performance_mode, "chat_performance"),
    TokenEstimate(R.string.settings_chat_token_estimate, "chat_performance"),
    ToolSteps(R.string.settings_chat_show_tool_calls, "chat_message_display"),
    Expansion(R.string.settings_chat_reasoning_expand, "chat_message_display"),
    CardOutput(R.string.settings_chat_prefer_card_output, "chat_tools"),
    WebMode(R.string.settings_web_search_mode_auto, "web_search"),
    AutoService(R.string.settings_search_auto_provider, "provider_current_group"),
    Pitch(R.string.settings_media_pitch, "media_tts_core"),
    MessageFontSize(R.string.settings_chat_message_font_size, "chat_style"),
    PetAppearance(R.string.desktop_pet_appearance, "pet_appearance"),
    PetSize(R.string.desktop_pet_size, "pet_display"),
    PetShortcuts(R.string.desktop_pet_shortcuts, "pet_shortcuts"),
    DefaultAssistant(R.string.assistant_default_title, "assistant_management"),
    Experience(R.string.feedback_type_experience, "about_feedback"),
}

internal const val UI106_FOCUS_HIGHLIGHT_MS = 1600L
private const val FOCUS_KEY = "settings.search.focus"
internal val LocalSettingsSearchFocus = compositionLocalOf<SettingsSearchFocus?> { null }

internal fun NavHostController.openSettingsResult(action: SettingsEntryAction.Navigate, focus: SettingsSearchFocus?) {
    val origin = currentBackStackEntry
    navigateSingleTop(action.route)
    currentBackStackEntry?.takeUnless { it === origin }?.savedStateHandle?.set(FOCUS_KEY, focus?.name)
}

@Composable
internal fun SettingsSearchLanding(
    entry: NavBackStackEntry,
    legacyFocus: SettingsSearchFocus? = null,
    content: @Composable () -> Unit,
) {
    val focusFlow = remember(entry) { entry.savedStateHandle.getStateFlow<String?>(FOCUS_KEY, null) }
    val name by focusFlow.collectAsStateWithLifecycle()
    val focus = SettingsSearchFocus.entries.firstOrNull { it.name == name } ?: legacyFocus
    key(focus) {
        CompositionLocalProvider(LocalSettingsSearchFocus provides focus, content = content)
    }
}

internal data class SearchViewport(val size: String, val movedByUser: Boolean)

internal val LocalSearchViewport = compositionLocalOf { SearchViewport("initial", false) }

/** Manual scrolling ends automatic tracking for this destination, including across recreation. */
@Composable
internal fun SettingsSearchViewport(
    interactions: InteractionSource,
    width: Int,
    height: Int,
    focusIndex: Int? = null,
    content: @Composable () -> Unit,
) {
    val target = LocalSettingsSearchFocus.current
    if (target == null && focusIndex == null) {
        content()
        return
    }
    var moved by rememberSaveable(target) { mutableStateOf(false) }
    LaunchedEffect(interactions, target) {
        // Automatic bringIntoView also dispatches nested scroll. Only a drag belongs to the reader.
        interactions.interactions.first { it is DragInteraction.Start }
        moved = true
    }
    CompositionLocalProvider(LocalSearchViewport provides SearchViewport("$width/$height", moved), content = content)
}

/** Only the lazy list's framework keys and content types are untyped. */
private class SearchListScope(
    private val delegate: LazyListScope,
    private val target: String,
) : LazyListScope by delegate {
    private var size = 0
    var match: Int? = null
        private set

    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        if (key == target) match = size
        size++
        delegate.item(key, contentType, content)
    }

    override fun items(
        count: Int,
        key: ((Int) -> Any)?,
        contentType: (Int) -> Any?,
        itemContent: @Composable LazyItemScope.(Int) -> Unit,
    ) {
        size += count
        delegate.items(count, key, contentType, itemContent)
    }
}

@Composable
internal fun rememberSearchListContent(
    state: LazyListState,
    content: LazyListScope.() -> Unit,
): LazyListScope.() -> Unit {
    val target = LocalSettingsSearchFocus.current?.cardKey ?: return content
    val viewport = LocalSearchViewport.current
    var deliveredAt by rememberSaveable(target) { mutableStateOf<String?>(null) }
    if (viewport.movedByUser || deliveredAt == viewport.size) return content
    val index = remember(target) { MutableStateFlow<Int?>(null) }
    LaunchedEffect(state, target, viewport) {
        // The item provider publishes the key during lazy list measurement. Re-entering
        // scrollToItem on that stack would trigger a recursive read of its derived state.
        val position = index.filterNotNull().first { found ->
            withFrameNanos { }
            index.value == found
        }
        // 空态或加载卡可以先出现，只有目标卡进入列表后才滚动。
        if (state.layoutInfo.visibleItemsInfo.none { it.key == target }) {
            state.scrollToItem(position)
        }
        deliveredAt = viewport.size
    }
    return {
        val scope = SearchListScope(this, target)
        content(scope)
        index.value = scope.match
    }
}

private val readingTarget = SemanticsPropertyKey<SearchReadingTarget>("SettingsReadingTarget")

// Android 无障碍焦点使用当前语义节点的虚拟 ID，不以可翻译的文字或行序号查找。
// 非 Compose 宿主或不支持虚拟节点的服务仍可使用行的即时播报。
private class SearchReadingTarget {
    private fun find(node: SemanticsNode): Int? {
        if (node.config.getOrNull(readingTarget) === this) return node.id
        return node.children.firstNotNullOfOrNull(::find)
    }

    fun requestReadingFocus(view: android.view.View) {
        val manager = view.context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        if (!view.isAttachedToWindow || manager?.isTouchExplorationEnabled != true) return
        val root = (view as? RootForTest)?.semanticsOwner?.unmergedRootSemanticsNode ?: return
        val id = find(root) ?: return
        view.accessibilityNodeProvider?.performAction(id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }
}

internal fun Modifier.settingsSearchReadOnArrival(): Modifier = composed {
    val view = LocalView.current
    val reading = remember { SearchReadingTarget() }
    LaunchedEffect(reading) {
        withFrameNanos { }
        reading.requestReadingFocus(view)
    }
    semantics {
        this[readingTarget] = reading
        liveRegion = LiveRegionMode.Polite
    }
}

private class SearchRowPosition {
    var coordinates: LayoutCoordinates? = null

    fun isClipped(): Boolean {
        val row = coordinates?.takeIf { it.isAttached } ?: return true
        return row.boundsInWindow().height + 1f < row.size.height
    }
}

internal fun Modifier.settingsSearchTarget(
    target: SettingsSearchFocus,
    requestKeyboardFocus: Boolean = true,
    ready: Boolean = true,
): Modifier = composed {
    if (LocalSettingsSearchFocus.current != target || !ready) return@composed this
    val requester = remember { BringIntoViewRequester() }
    val focus = remember { FocusRequester() }
    val reading = remember { SearchReadingTarget() }
    val view = LocalView.current
    val input = LocalInputModeManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val viewport = LocalSearchViewport.current
    var requestedAt by rememberSaveable(target) { mutableStateOf<String?>(null) }
    var highlighted by remember(target) { mutableStateOf(false) }
    val position = remember { SearchRowPosition() }
    LaunchedEffect(requester, target, viewport) {
        if (viewport.movedByUser || requestedAt == viewport.size) return@LaunchedEffect
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        withFrameNanos { }
        val firstArrival = requestedAt == null
        // Resizing can clip the actual control even when its lazy card is still visible.
        if (firstArrival || position.isClipped()) requester.bringIntoView()
        requestedAt = viewport.size
        if (firstArrival) {
            withFrameNanos { }
            if (requestKeyboardFocus && input.inputMode == InputMode.Keyboard) focus.requestFocus()
            reading.requestReadingFocus(view)
            highlighted = true
            try {
                delay(UI106_FOCUS_HIGHLIGHT_MS)
            } finally {
                highlighted = false
            }
        }
    }
    bringIntoViewRequester(requester)
        .onGloballyPositioned { position.coordinates = it }
        .semantics { this[readingTarget] = reading }
        .focusRequester(focus)
        .testTag("settings-search-target-${target.name}")
        .semantics { if (highlighted) liveRegion = LiveRegionMode.Polite }
        .ui106SearchHighlight(highlighted)
}

@Composable
internal fun Modifier.settingsResultReturnFocus(selected: Boolean, onReturned: () -> Unit): Modifier {
    val focus = remember { FocusRequester() }
    val reading = remember { SearchReadingTarget() }
    val view = LocalView.current
    val input = LocalInputModeManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val done by rememberUpdatedState(onReturned)
    LaunchedEffect(lifecycle, selected) {
        if (selected) {
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            withFrameNanos { }
            if (input.inputMode == InputMode.Keyboard) focus.requestFocus()
            reading.requestReadingFocus(view)
            done()
        }
    }
    return semantics { this[readingTarget] = reading }.focusRequester(focus)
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
