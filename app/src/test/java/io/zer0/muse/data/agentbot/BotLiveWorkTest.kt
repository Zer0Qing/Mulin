package io.zer0.muse.data.agentbot

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchMode
import io.zer0.muse.web.WebSearchProviderEntry
import io.zer0.muse.web.WebSearchResult
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

class BotLiveWorkTest {
    @Test
    fun confirmationIsSingleUseAndFencedByEveryTaskIdentifier() = runTest {
        val original = workState()
        val expected = BotLiveWorkFence(original)
        val identity = original.binding
        val alternate = listOf(
            identity.copy(taskId = "other-task"),
            identity.copy(botId = "other-bot"),
            identity.copy(originSessionId = "other-session"),
            identity.copy(requestMessageId = "other-request"),
            identity.copy(runId = "other-run"),
            identity.copy(revision = 3),
            identity.copy(spaceId = "other-space"),
            identity.copy(generation = identity.generation + 1),
        )
        var state: BotLiveState? = original
        var openCount = 0
        val gate = BotLiveWorkGate(expected, { true }, { true }, { state })
        alternate.forEach { binding ->
            state = original.copy(binding = binding)
            assertFalse(gate.useClick(BotLiveWorkClick(expected, "draft")) { openCount++ })
        }
        state = original
        val confirmation = BotLiveWorkClick(expected, "draft")
        assertTrue(
            gate.useClick(confirmation) {
                assertEquals("draft", it)
                openCount++
            },
        )
        assertFalse(gate.useClick(confirmation) { openCount++ })
        assertEquals(1, openCount)
    }

    @Test
    fun revocationPendingControlPauseUnknownAndChangedVersionRejectAlreadyPreviewedAction() = runTest {
        val original = workState()
        val expected = BotLiveWorkFence(original)
        var state: BotLiveState? = original
        var enabled = true
        var sessionPresent = true
        val gate = BotLiveWorkGate(expected, { enabled }, { sessionPresent }, { state })
        val blocked = listOf(
            original.copy(revoked = true),
            original.copy(controlSequence = original.controlSequence + 1),
            original.copy(phase = BotLivePhase.PAUSED),
            original.copy(phase = BotLivePhase.CANCELLED),
            original.copy(phase = BotLivePhase.USER_CONTROL),
            original.copy(unresolvedActions = 1),
            original.copy(stateVersion = original.stateVersion + 1),
            null,
        )
        for (stale in blocked) {
            state = stale
            assertFalse(gate.useClick(BotLiveWorkClick(expected, "preview")) { error("stale action executed") })
        }
        state = original
        enabled = false
        val click = BotLiveWorkClick(expected, "preview")
        assertFalse(gate.useClick(click) { error("revoked action executed") })
        enabled = true
        assertFalse(gate.useClick(click) { error("revoked click replayed") })
        sessionPresent = false
        assertFalse(gate.useClick(BotLiveWorkClick(expected, "preview")) { error("deleted origin used") })
    }

    @Test
    fun searchUsesOneApprovedProviderAndReturnsOnlyExactDomainEvidence() = runTest {
        val requests = AtomicInteger()
        val settings = WebSearchConfig(
            enabled = true,
            mode = WebSearchMode.LOCAL,
            providerName = "Brave",
            providerEntries = listOf(WebSearchProviderEntry("fixture", "Brave", apiKeys = listOf("fixture"))),
        )
        val provider = checkNotNull(settings.botLiveWorkProvider())
        val search = BotLiveWorkSearch(
            OkHttpClient.Builder().addInterceptor { chain ->
                requests.incrementAndGet()
                val request = chain.request()
                assertEquals("api.search.brave.com", request.url.host)
                assertEquals("site:example.org museum hours", request.url.queryParameter("q"))
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("fixture")
                    .body(
                        """{"web":{"results":[
                       {"title":"<b>Museum</b>","url":"https://example.org/hours","description":"Open Fridays"},
                       {"title":"Duplicate","url":"https://example.org/hours"},
                       {"title":"Other origin","url":"https://example.org.invalid/hours"},
                       {"title":"Insecure","url":"http://example.org/hours"}
                    ]}}""".toResponseBody(),
                    )
                    .build()
            }.build(),
        )
        val request = checkNotNull(BotLiveWorkQuery.from(provider, "https://example.org", "museum hours"))
        assertNull(search.search(request, settings.copy(enabled = false)) { true })
        assertNull(search.search(request, settings) { false })
        assertEquals(0, requests.get())
        val result = checkNotNull(search.search(request, settings) { true })
        assertEquals(listOf(BotLiveWorkSource("Museum", "https://example.org/hours", "Open Fridays")), result.sources)
        assertTrue(result.queriedAt > 0)
        assertEquals(1, requests.get())
    }

    @Test
    fun invalidSearchScopeAndSpoofedSourcesDoNotProduceEvidence() {
        val provider = BotLiveWorkSearchProvider.BRAVE
        assertNull(BotLiveWorkQuery.from(provider, "http://example.org", "hours"))
        assertNull(BotLiveWorkQuery.from(provider, "https://user@example.org", "hours"))
        assertNull(BotLiveWorkQuery.from(provider, "https://example.org/private", "hours"))
        assertNull(BotLiveWorkQuery.from(provider, "example.org", "hours site:another.example"))
        assertNull(BotLiveWorkQuery.from(provider, "example.org", "api_key=fixtureCredential"))
        val query = checkNotNull(BotLiveWorkQuery.from(provider, "example.org", "museum"))
        val hits = listOf(
            WebSearchResult("Mismatched engine", "https://example.org/hours", "", "Other"),
            WebSearchResult("Different subdomain", "https://sub.example.org/hours", "", "Brave"),
            WebSearchResult("Secret URL", "https://example.org/hours?token=fixture", "", "Brave"),
        )
        assertTrue(botLiveWorkSources(query, hits).isEmpty())
    }

    @Test
    fun failedSearchDoesNotSwitchDestinationsOrProduceEvidence() = runTest {
        val calls = AtomicInteger()
        val provider = BotLiveWorkSearchProvider.BING
        val query = checkNotNull(BotLiveWorkQuery.from(provider, "example.org", "museum"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            assertEquals(provider.host, chain.request().url.host)
            throw IOException("fixture disconnected")
        }.build()
        val config = WebSearchConfig(enabled = true, providerName = "Bing", fallbackEnabled = true)
        val result = botLiveWorkAttempt<BotLiveWorkResearch?>({ null }) {
            BotLiveWorkSearch(client).search(query, config) { true }
        }
        assertNull(result)
        assertEquals(1, calls.get())
    }

    @Test
    fun draftsRequireValidRecipientAndUnambiguousCalendarTimes() {
        assertFalse(BotLiveWorkDraft.Mail("test@example.org?cc=other", "Subject", "Body").isValid())
        assertTrue(BotLiveWorkDraft.Mail("test@example.org", "Subject", "Body").isValid())
        val zone = ZoneId.of("America/New_York")
        assertNull(BotLiveWorkDraft.Calendar.preview("Event", "", "2026-03-08 02:30", "2026-03-08 04:00", zone))
        assertNull(BotLiveWorkDraft.Calendar.preview("Event", "", "2026-11-01 01:30", "2026-11-01 03:00", zone))
        assertNull(BotLiveWorkDraft.Calendar.preview("Event", "", "2026-12-20 10:00", "2026-12-20 09:00", zone))
        assertNotNull(BotLiveWorkDraft.Calendar.preview("Event", "", "2026-12-20 09:00", "2026-12-20 10:00", zone))
    }

    @Test
    fun routinePreviewRequiresCurrentBotAndAValidManualPlan() {
        val binding = workState().binding
        val routine = BotRoutineEntity(
            routineId = "routine",
            botId = binding.botId,
            title = "Routine",
            goalPrompt = "Prepare a draft",
            stepsSummary = "Read the source\nReview the draft",
            runStepByStep = true,
        )
        assertTrue(routine.isBotLiveWorkPreview(binding))
        assertTrue(RoutineDryRun.inspect(routine, "", "", 1L).validPlan)
        assertFalse(routine.copy(botId = "other-bot").isBotLiveWorkPreview(binding))
        assertFalse(routine.copy(ownerSpaceId = "other-space").isBotLiveWorkPreview(binding))
        assertFalse(routine.copy(triggerType = RoutineTriggerType.CHANNEL).isBotLiveWorkPreview(binding))
        assertFalse(routine.copy(stepsSummary = "One step").isBotLiveWorkPreview(binding))
    }
}

private fun workState() = BotLiveState(
    binding = BotLiveBinding("task", "bot", "session", "request", "run", 2, "space", ProcessWriteGate.generation),
    requestRevision = 1L,
    processId = "process",
    phase = BotLivePhase.RUNNING,
    stateVersion = 3L,
    controlSequence = 2L,
    appliedSequence = 2L,
    lastInputSequence = 3L,
    confirmedSteps = 0,
    lastConfirmedStepId = null,
    unresolvedActions = 0,
    revoked = false,
    eventSequence = 1L,
    lastProgressSequence = 0L,
    reviewStateVersion = null,
    updatedAt = 1L,
)
