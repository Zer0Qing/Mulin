package io.zer0.muse.tools

import io.zer0.ai.core.DelegationCallReceipt
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class DelegationCallObserver(
    val onFinished: (DelegationCallReceipt) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DelegationCallObserver>
}
