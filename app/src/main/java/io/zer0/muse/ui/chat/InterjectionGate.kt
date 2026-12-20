package io.zer0.muse.ui.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The recipient includes the view model, switch token, restore generation and draft generation. */
internal class InterjectionGate {
    private val owner = MutableStateFlow<String?>(null)
    val pending = owner.asStateFlow()
    var purpose = 0L
        private set

    fun changePurpose() {
        if (owner.value != null) purpose++
    }

    fun blocks(recipient: String?): Boolean = recipient != null && owner.value == recipient

    fun begin(recipient: String): Boolean {
        val previous = owner.value
        return previous != recipient && owner.compareAndSet(previous, recipient)
    }

    fun release(recipient: String): Boolean = owner.compareAndSet(recipient, null)
}
