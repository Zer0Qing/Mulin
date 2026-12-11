package io.zer0.muse.channel

internal enum class WeChatProduct {
    CLAWBOT,
    OFFICIAL_ACCOUNT,
    CUSTOMER_SERVICE,
    WORK_APP,
    WORK_AI_BOT,
    WORK_GROUP_NOTIFICATION,
}

internal enum class WeChatAction { RECEIVE, REPLY, PUSH, HANDOVER }

internal data class WeChatAccountScope(val product: WeChatProduct, val tenantId: String, val accountId: String)

internal data class WeChatConversationScope(val account: WeChatAccountScope, val conversationId: String)

internal data class WeChatAccountGrant(
    val account: WeChatAccountScope,
    val approvedActions: Set<WeChatAction>,
    val approvedConversations: Set<String>,
) {
    fun allows(conversation: WeChatConversationScope, action: WeChatAction): Boolean =
        conversation.account == account && account.tenantId.isNotBlank() && account.accountId.isNotBlank() &&
            conversation.conversationId in approvedConversations && action in approvedActions &&
            action in account.product.actions
}

private val WeChatProduct.actions: Set<WeChatAction>
    get() = when (this) {
        WeChatProduct.CLAWBOT -> setOf(WeChatAction.RECEIVE, WeChatAction.REPLY)
        WeChatProduct.OFFICIAL_ACCOUNT -> setOf(WeChatAction.RECEIVE, WeChatAction.REPLY, WeChatAction.PUSH)
        WeChatProduct.CUSTOMER_SERVICE -> setOf(WeChatAction.RECEIVE, WeChatAction.REPLY, WeChatAction.HANDOVER)
        WeChatProduct.WORK_APP, WeChatProduct.WORK_AI_BOT -> setOf(WeChatAction.RECEIVE, WeChatAction.REPLY, WeChatAction.PUSH)
        WeChatProduct.WORK_GROUP_NOTIFICATION -> setOf(WeChatAction.PUSH)
    }

internal enum class WeChatReplyMode { SYNCHRONOUS_CALLBACK, CUSTOMER_MESSAGE, CUSTOMER_EVENT, WORK_BOT_CALLBACK, WORK_BOT_STREAM }

internal data class WeChatReplyWindow(val deadline: Long, val maxMessages: Int) {
    fun allows(now: Long, consumed: Int): Boolean = now < deadline && consumed in 0 until maxMessages
}

internal fun weChatReplyWindow(mode: WeChatReplyMode, triggeredAt: Long): WeChatReplyWindow {
    val second = 1_000L
    val hour = 3_600 * second
    return when (mode) {
        WeChatReplyMode.SYNCHRONOUS_CALLBACK -> WeChatReplyWindow(triggeredAt + 5 * second, 1)
        WeChatReplyMode.CUSTOMER_MESSAGE -> WeChatReplyWindow(triggeredAt + 48 * hour, 5)
        WeChatReplyMode.CUSTOMER_EVENT -> WeChatReplyWindow(triggeredAt + 20 * second, 1)
        WeChatReplyMode.WORK_BOT_CALLBACK -> WeChatReplyWindow(triggeredAt + hour, 1)
        WeChatReplyMode.WORK_BOT_STREAM -> WeChatReplyWindow(triggeredAt + 10 * 60 * second, Int.MAX_VALUE)
    }
}
