package io.zer0.muse.ui.screen

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun awaitSearchSubmission(submitSignal: Deferred<Unit>) {
    withTimeoutOrNull(300L) { submitSignal.await() }
}
