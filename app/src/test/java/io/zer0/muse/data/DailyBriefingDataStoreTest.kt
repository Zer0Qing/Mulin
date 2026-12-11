package io.zer0.muse.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.WriteHomeSummaryTool
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class DailyBriefingDataStoreTest {
    @Test
    fun assistantSummariesAppendAcrossTurnsAndKeepBriefingHistorySeparate() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsRepository(context, mockk(relaxed = true))
        settings.saveDailySummary("2026-12-09", "Existing briefing")
        val owner = ToolExecutionContext(scope = "bot-a", spaceId = "default", assistantId = "bot-a", messageId = "turn-a")
        suspend fun write(text: String, at: Long, host: ToolExecutionContext = owner): String = WriteHomeSummaryTool.execute(
            mapOf("summary" to text, "assistant_id" to "impostor"), host, { "Name for $it" }, settings::appendHomeSummary, { at },
        )
        val initialTime = 1_800_000_000_000L
        val initial = async { write("First", initialTime) }
        val replay = async { write("First", initialTime + 1) }
        initial.await()
        replay.await()
        write("Second", initialTime + 10)
        write("First", initialTime + 60 * 60_000, owner.copy(assistantId = "bot-b", messageId = "turn-b"))
        assertTrue(write("Denied", initialTime, owner.copy(isSubagentContext = true)).startsWith("Error:"))

        val restarted = SettingsRepository(context, mockk(relaxed = true))
        val summary = restarted.homeSummariesFlow.first()
        assertEquals(listOf("First", "Second", "First"), summary.map { it.text })
        assertEquals(listOf("bot-b", "bot-a", "bot-a"), summary.map { it.assistantId })
        assertEquals("Existing briefing", restarted.dailyBriefingsFlow.first().single().text)
    }

    @Test
    fun legacyEntryAndReadStateSurviveConcurrentCompletionAndRepositoryRecreation() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsRepository(context, mockk(relaxed = true))
        settings.saveDailySummaryEnabled(false)
        settings.saveDailySummary("2026-12-09", "Legacy text")
        assertTrue(settings.dailyBriefingsFlow.first().single().read)
        val slot = "2026-12-11#0000"
        val briefing = DailyBriefingRecord("2026-12-10", "New original text", slot, "bot-a", "Assistant A")
        val foreground = async { settings.finishDailyBriefing(slot, briefing) }
        val worker = async { settings.finishDailyBriefing(slot, briefing.copy(text = "Duplicate result")) }
        assertEquals(1, listOf(foreground.await(), worker.await()).count { it })
        assertTrue(settings.isDailySummarySlotCompleted(slot))
        assertFalse(settings.dailySummaryEnabledFlow.first())
        val unread = settings.dailyBriefingsFlow.first().first()
        assertFalse(unread.read)
        settings.markDailyBriefingsRead(setOf(unread.id))

        val restarted = SettingsRepository(context, mockk(relaxed = true))
        val history = restarted.dailyBriefingsFlow.first()
        assertEquals(listOf("2026-12-10", "2026-12-09"), history.map { it.date })
        assertTrue(history.all { it.read })
        assertEquals("Legacy text", history.last().text)
        assertFalse(restarted.finishDailyBriefing(slot, briefing))
    }
}
