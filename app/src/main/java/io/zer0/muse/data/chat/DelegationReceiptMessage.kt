package io.zer0.muse.data.chat

import io.zer0.ai.core.UIMessage

private const val DELEGATION_RECEIPT_PREFIX = "delegation-receipt:"

internal fun delegationReceiptGroupId(id: String) = "$DELEGATION_RECEIPT_PREFIX$id"

internal fun UIMessage.asDelegationReceipt(anchorId: String): UIMessage = copy(
    parentMessageId = anchorId,
    variantGroupId = delegationReceiptGroupId(id.toString()),
)

internal val UIMessage.delegationReceiptAnchor: String?
    get() = parentMessageId?.takeIf { variantGroupId == delegationReceiptGroupId(id.toString()) }
