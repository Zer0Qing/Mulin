package io.zer0.muse.tools

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Reject automation immediately during takeover. Never queue a click for later execution. */
internal class BrowserManualAccess {
    private val exclusive = Mutex()
    @Volatile
    var paused = false
        private set

    suspend fun <T> automate(blocked: () -> T, action: suspend () -> T): T {
        if (paused || !exclusive.tryLock()) return blocked()
        return try {
            if (paused) blocked() else action()
        } finally {
            exclusive.unlock()
        }
    }

    suspend fun manual(action: suspend () -> Boolean) = io.zer0.common.VerificationPrivacy.enter().use {
        paused = true
        exclusive.withLock {
            paused = true
            if (action()) paused = false
        }
    }

    fun closed() {
        if (!exclusive.isLocked) paused = false
    }
}
