package io.zer0.muse.data.agentbot

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class BotLiveActionsSourcesTest {
    private val timestamp = Instant.parse("2026-12-12T12:00:00Z").toEpochMilli()
    private val dao = mockk<BotLiveLedgerDao>()
    private val original = BotLiveActionSource("帮我查一下上个月的报表。", timestamp)
    private val arguments = requireNotNull(
        BotLiveActionsPolicy.arguments(
            """{"region":"华东","month":"2026-11","pageGeneration":4}""",
        ),
    )

    @Test
    fun standalonePauseStillBlocksTheDownloadAfterNaturalLanguageResume() = runTest {
        coEvery { dao.command("task", 1) } returns command(1, BotLiveCommandKind.PAUSE, "pause", 2)
        coEvery { dao.command("task", 2) } returns command(2, BotLiveCommandKind.RESUME, "resume", 3)
        val reads = mutableListOf<Pair<String, Long>>()
        val controls = requireNotNull(
            dao.readActionControls("task", 2) { messageId, revision ->
                reads += messageId to revision
                when (messageId) {
                    "pause" -> BotLiveActionSource("先别下载。", timestamp)
                    "resume" -> BotLiveActionSource("继续任务。", timestamp)
                    else -> error("Unexpected source $messageId")
                }
            },
        )

        assertEquals(listOf("pause" to 2L), reads)
        assertTrue(allowsDownload(emptyList()))
        assertFalse(allowsDownload(controls))
    }

    @Test
    fun replacingMixedAmendmentChangesRegionAndPreservesItsDownloadProhibition() = runTest {
        coEvery { dao.command("task", 1) } returns command(
            1, BotLiveCommandKind.AMEND, "mixed", 2, BotLiveCommandStatus.SUPERSEDED,
        )
        coEvery { dao.command("task", 2) } returns command(2, BotLiveCommandKind.AMEND, "region", 3)
        val controls = requireNotNull(
            dao.readActionControls("task", 2) { messageId, revision ->
                when (messageId to revision) {
                    "mixed" to 2L -> BotLiveActionSource("等等，只查华南，先别下载。", timestamp)
                    "region" to 3L -> BotLiveActionSource("只查华东。", timestamp)
                    else -> error("Unexpected source $messageId version $revision")
                }
            },
        )

        assertEquals(listOf(false, true), controls.map { it.activeScope })
        assertTrue(allowsDownload(controls.drop(1)))
        assertFalse(allowsDownload(controls))
    }

    @Test
    fun missingSourceForRecordedPauseCannotReleaseTheRestriction() = runTest {
        coEvery { dao.command("task", 1) } returns command(1, BotLiveCommandKind.PAUSE, "pause", 2)
        assertNull(dao.readActionControls("task", 1) { _, _ -> null })
    }

    private fun allowsDownload(controls: List<BotLiveActionSource>): Boolean = BotLiveActionsPolicy.permits(
        BotLiveActionKind.DOWNLOAD,
        listOf(original) + controls,
        arguments,
        ZoneOffset.UTC,
    )

    private fun command(
        sequence: Long,
        kind: BotLiveCommandKind,
        messageId: String,
        revision: Long,
        status: BotLiveCommandStatus = BotLiveCommandStatus.APPLIED,
    ) = BotLiveCommand("task", sequence, kind, "message:$messageId", messageId, revision, status, null, timestamp, timestamp)
}
