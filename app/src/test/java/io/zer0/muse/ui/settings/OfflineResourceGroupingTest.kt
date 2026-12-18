package io.zer0.muse.ui.settings

import io.zer0.muse.R
import io.zer0.muse.localmodel.LocalTextModelStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineResourceGroupingTest {
    @Test
    fun filtersOneCatalogBeforeClassifyingAndLeavesEmptyGroupsOut() {
        val runtime = option(LocalDownload.RUNTIME, LocalTextModelStatus.Ready(100))
        val text = option(LocalDownload.TEXT, LocalTextModelStatus.Downloading(40, verifying = false), active = true)
        val speech = option(LocalDownload.SPEECH, LocalTextModelStatus.Missing(0))
        val speaker = option(LocalDownload.SPEAKER, LocalTextModelStatus.Ready(50))
        val catalog = listOf(runtime, text, speech, speaker)

        assertEquals(
            mapOf(OfflineResourceGroup.INSTALLED to listOf(runtime)),
            groupOfflineResources(catalog, 0, OfflineModelFilter.SPEECH),
        )
        assertEquals(
            mapOf(
                OfflineResourceGroup.IN_PROGRESS to listOf(text),
                OfflineResourceGroup.AVAILABLE to listOf(speech),
                OfflineResourceGroup.INSTALLED to listOf(speaker),
            ),
            groupOfflineResources(catalog, 1, OfflineModelFilter.ALL),
        )
        assertEquals(
            mapOf(OfflineResourceGroup.AVAILABLE to listOf(speech), OfflineResourceGroup.INSTALLED to listOf(speaker)),
            groupOfflineResources(catalog, 1, OfflineModelFilter.SPEECH),
        )
        assertEquals(
            mapOf(OfflineResourceGroup.IN_PROGRESS to listOf(text)),
            groupOfflineResources(catalog, 1, OfflineModelFilter.TEXT),
        )
    }

    @Test
    fun activeRepairTakesPrecedenceOverInstalledFilesAndCompletionMovesTheSameRuntime() {
        val readyRuntime = option(LocalDownload.RUNTIME, LocalTextModelStatus.Ready(100))
        val repairing = readyRuntime.copy(status = DownloadStatus(R.string.runtime_stage_self_check), active = true)

        assertEquals(
            mapOf(OfflineResourceGroup.IN_PROGRESS to listOf(repairing)),
            groupOfflineResources(listOf(repairing), 0, OfflineModelFilter.ALL),
        )
        assertEquals(
            mapOf(OfflineResourceGroup.INSTALLED to listOf(readyRuntime)),
            groupOfflineResources(listOf(readyRuntime), 0, OfflineModelFilter.ALL),
        )
    }

    @Test
    fun pausedPartialFailedAndInsufficientSpaceKeepTheirRecoveryActions() {
        val paused = option(LocalDownload.TEXT, LocalTextModelStatus.Missing(30)).copy(hasPartial = true)
        val failed = option(LocalDownload.SPEECH, LocalTextModelStatus.Failed(30)).copy(hasPartial = true)
        val needsSpace = option(LocalDownload.SPEAKER, LocalTextModelStatus.NeedsSpace(10, 30)).copy(hasPartial = true)
        val groups = groupOfflineResources(listOf(paused, failed, needsSpace), 1, OfflineModelFilter.ALL)

        assertEquals(listOf(paused), groups.getValue(OfflineResourceGroup.IN_PROGRESS))
        assertEquals(listOf(failed, needsSpace), groups.getValue(OfflineResourceGroup.AVAILABLE))
        assertEquals(R.string.onboarding_local_resume, paused.status.action)
        assertEquals(R.string.common_retry, failed.status.action)
        assertEquals(R.string.common_retry, needsSpace.status.action)
        assertEquals(10L, needsSpace.status.spaceNeeded)
    }

    private fun option(kind: LocalDownload, status: LocalTextModelStatus, active: Boolean = false) = DownloadOption(
        kind = kind,
        bytes = 100,
        status = status.status(),
        start = {},
        currentlyInstalled = status is LocalTextModelStatus.Ready,
        active = active,
    )
}
