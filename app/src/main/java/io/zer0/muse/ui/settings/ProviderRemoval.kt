package io.zer0.muse.ui.settings

import io.zer0.common.Logger
import io.zer0.muse.R
import kotlinx.coroutines.CancellationException

internal enum class ProviderPresence { SAME, ABSENT, UNKNOWN }

/** A failed cleanup may follow a successful preference commit. Never issue a second delete here. */
internal suspend fun removeProviderOnce(
    presence: suspend () -> ProviderPresence,
    revoke: (suspend () -> Unit)?,
    remove: suspend () -> Unit,
): Int? {
    var revoked = false
    var started = false
    return try {
        if (presence() != ProviderPresence.SAME) return R.string.motion_provider_unknown
        if (revoke != null) {
            revoke()
            revoked = true
        }
        started = true
        remove()
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Logger.w("ProviderRemoval", "Removal failed: " + failure.javaClass.simpleName)
        val actual = try {
            presence()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (readFailure: Exception) {
            Logger.w("ProviderRemoval", "Readback failed: " + readFailure.javaClass.simpleName)
            ProviderPresence.UNKNOWN
        }
        when {
            actual == ProviderPresence.ABSENT && started -> R.string.motion_provider_cleanup
            actual != ProviderPresence.SAME -> R.string.motion_provider_unknown
            revoked -> R.string.motion_provider_revoked
            else -> providerWriteError(failure, R.string.provider_delete_failed)
        }
    }
}
