package io.zer0.muse.automation.core

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Extended ScreenInfo with a hash code for diffing between snapshots.
 */
val ScreenInfo.nodesHashCode: Int
    get() = nodes.map { "${it.text}_${it.boundsLeft}_${it.boundsTop}_${it.boundsRight}_${it.boundsBottom}" }.hashCode()

/**
 * Wait primitives for UI automation.
 *
 * Provides timeout-bounded polling primitives used by tools and the execution layer:
 * - [waitForIdle]: wait until no UI changes are detected within a stability window
 * - [waitForWindowChange]: wait until the top activity/package changes
 * - [waitForText]: wait until text appears (or disappears) on screen
 *
 * All primitives are bounded by [defaultTimeoutMs] to prevent infinite blocking.
 */
object WaitPrimitives {

    private const val TAG = "WaitPrimitives"
    private fun changed(before: String?, after: String?): Boolean =
        !before.isNullOrBlank() && !after.isNullOrBlank() && before != after
    const val DEFAULT_TIMEOUT_MS = 30_000L
    const val DEFAULT_POLL_INTERVAL_MS = 500L
    const val DEFAULT_STABILITY_WINDOW_MS = 1_000L

    /**
     * Wait until the screen appears idle (no structural changes within [stabilityWindowMs]).
     *
     * Takes a snapshot, waits [stabilityWindowMs], takes another snapshot, and compares.
     * If still changing, repeats up to [timeoutMs].
     *
     * @param snapshotProvider function that produces a fresh [ScreenSnapshot]
     * @param timeoutMs maximum total wait time
     * @param pollIntervalMs interval between snapshot attempts
     * @param stabilityWindowMs quiet period required to declare idle
     * @return true if idle detected, false if timeout
     */
    suspend fun waitForIdle(
        snapshotProvider: suspend () -> ScreenSnapshot,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        stabilityWindowMs: Long = DEFAULT_STABILITY_WINDOW_MS,
    ): Boolean = try {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastScreen: ScreenInfo? = null
        var stableSince = 0L
        while (System.currentTimeMillis() < deadline) {
            val info = snapshotProvider().info
            val now = System.currentTimeMillis()
            if (now >= deadline) break
            if (info.nodes.isEmpty() || info.incompleteReason != null || info.requiresUserAction()) {
                lastScreen = null
            } else if (lastScreen != info) {
                lastScreen = info
                stableSince = now
            } else if (now - stableSince >= stabilityWindowMs) {
                return true
            }
            delay(pollIntervalMs.coerceAtLeast(1L))
        }
        Logger.w(TAG, "waitForIdle: timeout after ${timeoutMs}ms")
        false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "waitForIdle exception: ${e.message}")
        false
    }

    /**
     * Wait until the foreground app/activity changes from [initialPackage] or [initialActivity].
     *
     * @param initialPackage current foreground package (obtained before the action)
     * @param initialActivity current activity name (obtained before the action)
     * @param targetPackage optional expected new package (null = any change)
     * @param targetActivity optional expected new activity
     * @param snapshotProvider function that produces a fresh [ScreenSnapshot]
     * @param timeoutMs maximum wait time
     * @return true if window changed as expected, false if timeout
     */
    suspend fun waitForWindowChange(
        initialPackage: String?,
        initialActivity: String?,
        targetPackage: String? = null,
        targetActivity: String? = null,
        snapshotProvider: suspend () -> ScreenSnapshot,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    ): Boolean = try {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            delay(pollIntervalMs)
            val info = snapshotProvider().info
            if (System.currentTimeMillis() >= deadline) break
            if (info.incompleteReason != null || info.requiresUserAction()) continue
            val hasTarget = targetPackage != null || targetActivity != null
            val reached = if (hasTarget) {
                (targetPackage == null || targetPackage == info.packageName) &&
                    (targetActivity == null || targetActivity == info.activityName)
            } else {
                changed(initialPackage, info.packageName) || changed(initialActivity, info.activityName)
            }
            if (reached) return true
        }
        Logger.w(TAG, "waitForWindowChange: timeout after ${timeoutMs}ms")
        false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "waitForWindowChange exception: ${e.message}")
        false
    }

    /**
     * Wait until [text] appears (or disappears when [appear=false]) on screen.
     *
     * @param text text to search for (substring match, case-insensitive)
     * @param appear whether to wait for appearance (true) or disappearance (false)
     * @param snapshotProvider function that produces a fresh [ScreenSnapshot]
     * @param timeoutMs maximum wait time
     * @return true if text condition met, false if timeout
     */
    suspend fun waitForText(
        text: String,
        appear: Boolean = true,
        snapshotProvider: suspend () -> ScreenSnapshot,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    ): Boolean = try {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val info = snapshotProvider().info
            if (System.currentTimeMillis() >= deadline) break
            val found = info.nodes.any { node ->
                node.text?.contains(text, ignoreCase = true) == true ||
                    node.contentDescription?.contains(text, ignoreCase = true) == true
            }
            val readable = info.nodes.isNotEmpty() || !info.packageName.isNullOrBlank()
            if (!info.requiresUserAction() && readable && text.isNotBlank() &&
                (if (appear) found else !found && info.incompleteReason == null)
            ) return true
            delay(pollIntervalMs.coerceAtLeast(1L))
        }
        Logger.w(TAG, "waitForText: timeout")
        false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "waitForText exception: ${e.javaClass.simpleName}")
        false
    }
}
