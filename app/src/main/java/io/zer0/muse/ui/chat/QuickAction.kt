package io.zer0.muse.ui.chat

import androidx.compose.ui.graphics.vector.ImageVector
import io.zer0.ai.core.MessageRole
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.icons.MuseIcons

/**
 * @param id 稳定标识，持久化到 ChatPreferences.quickActionOrder
 * @param defaultInRow 默认启用（未配置时的初始排位）
 */
enum class QuickAction(
    val id: String,
    val labelRes: Int,
    val icon: ImageVector,
    val defaultInRow: Boolean = false,
    val defaultRank: Int = Int.MAX_VALUE,
) {
    COPY("copy", io.zer0.muse.R.string.common_copy, MuseIcons.copy, defaultInRow = true, defaultRank = 0),
    REASONING("reasoning", io.zer0.muse.R.string.message_quick_copy_reasoning, MuseIcons.atom, defaultRank = 10),
    TRANSLATE("translate", io.zer0.muse.R.string.common_translate, MuseIcons.languages, defaultInRow = true, defaultRank = 20),
    SHARE("share", io.zer0.muse.R.string.chat_share_message_text, MuseIcons.share, defaultInRow = true, defaultRank = 30),
    REGENERATE("regenerate", io.zer0.muse.R.string.chat_regenerate_cd, MuseIcons.refresh, defaultInRow = true, defaultRank = 40),
    DELETE("delete", io.zer0.muse.R.string.chat_delete_message, MuseIcons.trash, defaultRank = 50),
    QUOTE("quote", io.zer0.muse.R.string.message_action_quote, MuseIcons.reply),
    ANNOTATE("annotate", io.zer0.muse.R.string.message_action_annotate, MuseIcons.edit),

    // 委托 = 交给另一个助手执行,画成 robot 而非 users:与 ProcessIconMap 的 delegate/agent 口径一致。
    DELEGATE("delegate", io.zer0.muse.R.string.chat_delegate_action, MuseIcons.robot),
    FORK("fork", io.zer0.muse.R.string.chat_fork_action, MuseIcons.gitMerge),
    MULTI_SELECT("multi_select", io.zer0.muse.R.string.chat_select_messages, MuseIcons.square),
    INFO("info", io.zer0.muse.R.string.msg_info_title, MuseIcons.info),
    FAVORITE("favorite", io.zer0.muse.R.string.chat_favorite_add, MuseIcons.star),
    TTS("tts", io.zer0.muse.R.string.chat_tts_play, MuseIcons.play),
    EDIT("edit", io.zer0.muse.R.string.common_edit, MuseIcons.edit),
    FORWARD("forward", io.zer0.muse.R.string.chat_forward_action, MuseIcons.swapHorizontal),
    CHECKLIST("checklist", io.zer0.muse.R.string.artifact_checklist_save_reply, MuseIcons.check),
    ;

    companion object {
        /** 默认排布：未配置 quickActionOrder 时的回退（对应存量六开关默认值）。 */
        val DEFAULT_ORDER: List<QuickAction> =
            entries.filter { it.defaultInRow }.sortedBy { it.defaultRank }

        fun fromId(id: String): QuickAction? = entries.firstOrNull { it.id == id }
    }
}

internal val ChatPreferences.hasCustomQuickActions: Boolean
    get() = quickActionOrderCustomized || quickActionOrder.isNotEmpty()

private fun ChatPreferences.legacyAssistantQuickActions(showReasoningOnly: Boolean = false): List<QuickAction> = buildList {
    if (quickActionCopy) add(QuickAction.COPY)
    if (quickActionTranslate) add(QuickAction.TRANSLATE)
    if (quickActionShare) add(QuickAction.SHARE)
    if (quickActionReasoning || showReasoningOnly) add(QuickAction.REASONING)
    if (quickActionRegenerate) add(QuickAction.REGENERATE)
    if (quickActionDelete) add(QuickAction.DELETE)
}

private val legacyUserQuickActions = listOf(QuickAction.COPY, QuickAction.REGENERATE, QuickAction.EDIT, QuickAction.DELETE)

internal fun ChatPreferences.quickActionsInSettings(): List<QuickAction> =
    if (hasCustomQuickActions) quickActionOrder.mapNotNull(QuickAction::fromId).distinct()
    else legacyAssistantQuickActions()

internal fun ChatPreferences.quickActionsForMessage(
    role: MessageRole,
    hasText: Boolean,
    hasReasoning: Boolean,
    canRegenerate: Boolean,
    canSelect: Boolean,
    canSaveChecklist: Boolean = false,
): List<QuickAction> {
    if (role != MessageRole.USER && role != MessageRole.ASSISTANT) return emptyList()
    val isUser = role == MessageRole.USER
    val actions = when {
        hasCustomQuickActions -> quickActionsInSettings()
        isUser -> if (hasText) legacyUserQuickActions else emptyList()
        else -> legacyAssistantQuickActions(showReasoningOnly = !hasText && hasReasoning)
    }
    return actions.filter { action ->
        when (action) {
            QuickAction.COPY, QuickAction.TRANSLATE, QuickAction.SHARE, QuickAction.FORWARD, QuickAction.DELEGATE -> hasText
            QuickAction.REASONING -> !isUser && hasReasoning
            QuickAction.REGENERATE -> canRegenerate && (!isUser || hasText)
            QuickAction.DELETE, QuickAction.FAVORITE -> hasText || hasReasoning
            QuickAction.TTS -> !isUser && hasText
            QuickAction.EDIT -> hasText || (!isUser && hasReasoning)
            QuickAction.MULTI_SELECT -> canSelect
            QuickAction.CHECKLIST -> !isUser && hasText && canSaveChecklist
            QuickAction.QUOTE, QuickAction.ANNOTATE, QuickAction.FORK, QuickAction.INFO -> true
        }
    }
}

internal fun ChatPreferences.addQuickAction(action: QuickAction): ChatPreferences = editQuickActions { order ->
    if (action.id in order) order else order + action.id
}

internal fun ChatPreferences.removeQuickAction(action: QuickAction): ChatPreferences = editQuickActions { order ->
    order.filterNot { it == action.id }
}

internal fun ChatPreferences.moveQuickAction(action: QuickAction, offset: Int): ChatPreferences = editQuickActions { order ->
    val visiblePositions = order.indices.filter { QuickAction.fromId(order[it]) != null }
    val index = visiblePositions.indexOf(order.indexOf(action.id))
    if (index < 0 || index + offset !in visiblePositions.indices) return@editQuickActions order
    val original = visiblePositions[index]
    val destination = visiblePositions[index + offset]
    order.toMutableList().apply {
        this[original] = order[destination]
        this[destination] = order[original]
    }
}

private fun ChatPreferences.editQuickActions(edit: (List<String>) -> List<String>): ChatPreferences {
    // Keep IDs from versions that provide additional actions so editing an older app does not erase them.
    val before = if (hasCustomQuickActions) quickActionOrder.distinct() else legacyAssistantQuickActions().map { it.id }
    val after = edit(before)
    return if (before == after) this else copy(quickActionOrder = after, quickActionOrderCustomized = true)
}

internal fun ChatPreferences.hasDefaultQuickActions(): Boolean =
    !hasCustomQuickActions && legacyAssistantQuickActions() == QuickAction.DEFAULT_ORDER

internal fun ChatPreferences.restoreDefaultQuickActions() = copy(
    quickActionOrderCustomized = false,
    quickActionOrder = emptyList(),
    quickActionCopy = true,
    quickActionReasoning = false,
    quickActionTranslate = true,
    quickActionShare = true,
    quickActionRegenerate = true,
    quickActionDelete = false,
)
