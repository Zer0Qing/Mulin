package io.zer0.muse.automation.vdisplay

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException

object VirtualDisplayHandoffJanitor {
    private const val TAG = "VdHandoffJanitor"

    suspend fun retryReleases(
        now: Long,
        destroy: suspend (VirtualDisplayHandoffRegistry.Handoff) -> Boolean,
        registry: VirtualDisplayHandoffRegistry = VirtualDisplayHandoffRegistry,
    ) {
        registry.pendingReleases(now).forEach { entry ->
            try {
                if (destroy(entry)) registry.confirmReleased(entry)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "虚拟屏释放待重试: displayId=${entry.displayId}", e)
            }
        }
    }
}
