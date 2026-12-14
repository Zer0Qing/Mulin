package io.zer0.muse.ui.chat

import androidx.annotation.MainThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@MainThread
internal class OrderedVisualAttachmentImports {
    private val lock = Mutex()
    private val batchesByRecipient = mutableMapOf<String, Int>()

    fun isImporting(recipient: String?): Boolean = recipient != null && recipient in batchesByRecipient

    fun launch(scope: CoroutineScope, recipient: String, importBatch: suspend () -> Unit): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            ensureActive()
            batchesByRecipient[recipient] = batchesByRecipient.getOrDefault(recipient, 0) + 1
            try {
                lock.withLock { importBatch() }
            } finally {
                val remaining = batchesByRecipient.getValue(recipient) - 1
                if (remaining == 0) batchesByRecipient.remove(recipient) else batchesByRecipient[recipient] = remaining
            }
        }
}
