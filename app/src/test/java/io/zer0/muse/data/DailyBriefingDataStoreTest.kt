package io.zer0.muse.data

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.WriteHomeSummaryTool
import io.zer0.muse.ui.common.Ui106DailyFilter
import io.zer0.muse.ui.common.ui106DailyVisibleEntries
import io.zer0.muse.util.AppLocales
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class DailyBriefingDataStoreTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val context by lazy {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val files = directory.newFolder()
        object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
    }
    private val repositories = mutableListOf<SettingsRepository>()

    private fun repository(): SettingsRepository =
        SettingsRepository(context, mockk(relaxed = true)).also { repositories.add(it) }

    @Before
    fun openSettingsStore() {
        // Load the disk snapshot before repository cache collectors subscribe.
        runBlocking { context.museSettingsDataStore.data.first() }
    }

    @After
    fun stopRepositories() {
        repositories.forEach(SettingsRepository::shutdown)
    }

    @Test
    fun skippedSourceVersionsPersistWithTheSlotAndExpireFromSelection() = runTest {
        val settings = repository()
        val day = java.time.LocalDate.parse("2026-12-12")
        val source = BriefingSource("session", "message", "default", "original")
        val otherSpace = source.copy(spaceId = "another")

        assertFalse(settings.finishDailyBriefing("2026-12-12#0900", null, setOf(otherSpace)))
        assertFalse(settings.isDailySummarySlotCompleted("2026-12-12#0900"))
        assertTrue(settings.finishDailyBriefing("2026-12-12#0900", null, setOf(source)))
        assertTrue(settings.isDailySummarySlotCompleted("2026-12-12#0900"))
        assertTrue(settings.dailyBriefingsFlow.first().isEmpty())
        assertEquals(setOf(source.editorialSkipKey()), settings.dailyBriefingEditorialSkips(day.plusDays(6)))
        assertTrue(settings.dailyBriefingEditorialSkips(day.plusDays(7)).isEmpty())
        assertFalse(source.copy(contentDigest = "updated").editorialSkipKey() in settings.dailyBriefingEditorialSkips(day))
    }

    @Test
    fun assistantSummariesAppendAcrossTurnsAndKeepBriefingHistorySeparate() = runTest {
        val settings = repository()
        settings.saveDailySummary("2026-12-09", "Existing briefing")
        val owner = ToolExecutionContext(scope = "bot-a", spaceId = "default", assistantId = "bot-a", messageId = "turn-a")
        suspend fun write(text: String, at: Long, host: ToolExecutionContext = owner): String = WriteHomeSummaryTool.execute(
            mapOf("summary" to text, "assistant_id" to "impostor"),
            host,
            { "Name for $it" },
            settings::appendHomeSummary,
            { at },
        )
        val initialTime = 1_800_000_000_000L
        val initial = async { write("First", initialTime) }
        val replay = async { write("First", initialTime + 1) }
        initial.await()
        replay.await()
        write("Second", initialTime + 10)
        write("First", initialTime + 60 * 60_000, owner.copy(assistantId = "bot-b", messageId = "turn-b"))
        assertTrue(write("Denied", initialTime, owner.copy(isSubagentContext = true)).startsWith("Error:"))

        val restarted = repository()
        val summary = restarted.homeSummariesFlow.first()
        assertEquals(listOf("First", "Second", "First", "Existing briefing"), summary.map { it.text })
        assertEquals(listOf("bot-b", "bot-a", "bot-a", ""), summary.map { it.assistantId })
        val briefings = restarted.dailyBriefingsFlow.first()
        assertEquals(4, briefings.size)
        assertTrue(briefings.all { it.read && it.source == null && it.placement == BriefingPlacement.FEED })
        assertTrue(briefings.any { it.text == "Existing briefing" })
        assertEquals(listOf("First", "Second", "First"), briefings.filter { it.id.startsWith("home-summary:") }.map { it.text })
    }

    @Test
    fun legacyEntryAndReadStateSurviveConcurrentCompletionAndRepositoryRecreation() = runTest {
        val settings = repository()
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

        val restarted = repository()
        val history = restarted.dailyBriefingsFlow.first()
        assertEquals(listOf("2026-12-10", "2026-12-09"), history.map { it.date })
        assertTrue(history.all { it.read })
        assertEquals("Legacy text", history.last().text)
        assertFalse(restarted.finishDailyBriefing(slot, briefing))
    }

    @Test
    fun knownPlaceholdersAreRecognizedAcrossLocales() {
        val settings = repository()
        val variants = listOf(
            R.string.daily_summary_light_fallback,
            R.string.daily_summary_rest_fallback,
            R.string.daily_summary_none_fallback,
        )
        val locales = AppLocales.Language.entries.map { requireNotNull(AppLocales.parse(it.code)) }
        for (locale in locales) {
            val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
            val localized = context.createConfigurationContext(config)
            for (variant in variants) {
                val text = localized.getString(variant)
                assertFalse(settings.hasDailyBriefingContent(DailyBriefingRecord("2026-12-11", text)))
            }
        }
    }

    @Test
    fun legacySnapshotIsOmittedAcrossLanguagesAndPreservedOnDisk() = runTest {
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale.US) }
        val english = context.createConfigurationContext(config)
        val date = "2026-12-11"
        val placeholder = "$date\n\n${english.getString(R.string.daily_summary_light_fallback)}"
        val textKey = stringPreferencesKey("daily_summary_text")
        context.museSettingsDataStore.edit {
            it[stringPreferencesKey("daily_summary_date")] = date
            it[textKey] = placeholder
        }

        val settings = repository()
        assertTrue(settings.dailyBriefingsFlow.first().isEmpty())
        assertTrue(settings.dailyBriefingsForHomeFlow.first().isEmpty())
        assertNull(settings.dailySummaryFlow.first())
        assertEquals(placeholder, context.museSettingsDataStore.data.first()[textKey])
    }

    @Test
    fun bothViewsUseOnlyGenuineRecordsAndPreserveExistingPlaceholdersOnWrites() = runTest {
        val settings = repository()
        val day = "2026-12-11"
        val fallback = context.getString(R.string.daily_summary_legacy_light_fallback)
        val archive = stringSetPreferencesKey("daily_briefing_entries")
        val placeholders = listOf(
            DailyBriefingRecord(day, fallback, "$day#2100", assistantId = "bot-a"),
            DailyBriefingRecord(day, " ", "$day#1200", placement = BriefingPlacement.HIDDEN),
            DailyBriefingRecord(day, day, "$day#0900", placement = BriefingPlacement.ARCHIVED),
        )
        val history = DailyBriefingRecord("2026-12-10", "$fallback\nThe first draft is ready.", read = true)
        val source = BriefingSource("session", "message", "default", briefingDigest("image caption"))
        val live = DailyBriefingRecord(
            day,
            "",
            slotKey = "$day#0600",
            assistantId = "bot-a",
            source = source,
            kind = BriefingKind.CONTENT,
            image = BriefingImageRef(0, "image"),
        )
        val placeholderJson = placeholders.map { AppJson.encodeToString(DailyBriefingRecord.serializer(), it) }.toSet()
        context.museSettingsDataStore.edit {
            it[archive] = placeholderJson + listOf(history, live).map { entry ->
                AppJson.encodeToString(DailyBriefingRecord.serializer(), entry)
            }
        }

        val records = settings.dailyBriefingsFlow.first()
        assertEquals(listOf(live, history), records)
        for (showFeed in listOf(true, false)) {
            assertEquals(listOf(live, history), ui106DailyVisibleEntries(records, Ui106DailyFilter(), showFeed))
            assertTrue(ui106DailyVisibleEntries(records, Ui106DailyFilter(BriefingFilter.ARCHIVE), showFeed).isEmpty())
            assertTrue(ui106DailyVisibleEntries(records, Ui106DailyFilter(BriefingFilter.HIDDEN), showFeed).isEmpty())
        }
        settings.markDailyBriefingsRead(setOf(live.id))
        assertTrue(settings.dailyBriefingsFlow.first().first().read)
        assertTrue(context.museSettingsDataStore.data.first()[archive].orEmpty().containsAll(placeholderJson))
        for (entry in placeholders) assertTrue(settings.isDailySummarySlotCompleted(requireNotNull(entry.slotKey)))
    }

    @Test
    fun emptyCompletionDoesNotAddARecordOrReplaceAnEarlierSummary() = runTest {
        val settings = repository()
        settings.saveDailySummary("2026-12-10", "Earlier genuine recap")
        val day = "2026-12-11"
        val slot = "$day#0900"
        val empty = DailyBriefingRecord(day, " ", slot)
        val fallback = context.getString(R.string.daily_summary_none_fallback)

        assertTrue(settings.finishDailyBriefing(slot, empty))
        assertTrue(settings.isDailySummarySlotCompleted(slot))
        assertFalse(settings.finishDailyBriefing(slot, empty))
        settings.saveDailySummary(day, fallback)
        assertEquals("Earlier genuine recap", settings.dailyBriefingsFlow.first().single().text)
        assertEquals("Earlier genuine recap", settings.dailySummaryFlow.first()?.text)
    }

    @Test
    fun placementAffectsHomeAndRestoresWithoutLosingReadStateOrOldRecords() = runTest {
        val settings = repository()
        settings.saveDailySummary("2026-12-09", "Legacy text")
        val slot = "2026-12-11#0900"
        val entry = DailyBriefingRecord(
            "2026-12-11",
            "",
            slot,
            "bot-a",
            source = BriefingSource("session", "message", "default", briefingDigest("live text")),
            kind = BriefingKind.CONTENT,
        )
        assertTrue(settings.finishDailyBriefing(slot, entry))
        settings.markDailyBriefingsRead(setOf(slot))
        settings.setDailyBriefingPlacement(slot, BriefingPlacement.ARCHIVED)
        assertEquals(listOf("legacy:2026-12-09"), settings.dailyBriefingsForHomeFlow.first().map { it.id })
        settings.setDailyBriefingPlacement(slot, BriefingPlacement.HIDDEN)

        val reopened = repository()
        assertEquals(BriefingPlacement.HIDDEN, reopened.dailyBriefingsFlow.first().first().placement)
        reopened.setDailyBriefingPlacement(slot, BriefingPlacement.FEED)
        val restored = reopened.dailyBriefingsForHomeFlow.first().first()
        assertTrue(restored.read)
        assertEquals(entry.source, restored.source)
        assertEquals("", restored.text)
        assertEquals("Legacy text", reopened.dailyBriefingsForHomeFlow.first().last().text)
    }

    @Test
    fun reductionIsScopedAndDropsOnlyNewMatchingItemsInItsWindow() = runTest {
        val settings = repository()
        val slot = "2026-12-11#0900"
        val entry = DailyBriefingRecord(
            "2026-12-11",
            "",
            slot,
            "bot-a",
            source = BriefingSource("session", "message", "default", briefingDigest("text")),
            kind = BriefingKind.CONTENT,
        )
        val now = System.currentTimeMillis()
        assertTrue(settings.finishDailyBriefing(slot, entry))
        val undo = checkNotNull(settings.reduceDailyBriefings(entry.id, now))
        assertTrue(settings.dailyBriefingIsReduced("default", "bot-a", false, now))
        assertFalse(settings.dailyBriefingIsReduced("default", "bot-a", true, now))
        assertFalse(settings.dailyBriefingIsReduced("default", "bot-b", false, now))
        assertFalse(settings.dailyBriefingIsReduced("other", "bot-a", false, now))
        assertFalse(settings.dailyBriefingIsReduced("default", "bot-a", false, now + 7L * 24 * 60 * 60 * 1000))

        val later = "2026-12-11#1200"
        assertFalse(settings.finishDailyBriefing(later, entry.copy(slotKey = later)))
        assertTrue(settings.isDailySummarySlotCompleted(later))
        assertEquals(listOf(entry), settings.dailyBriefingsFlow.first())
        val undoLater = checkNotNull(settings.reduceDailyBriefings(entry.id, now + 1))
        undo()
        assertTrue(settings.dailyBriefingIsReduced("default", "bot-a", false, now + 7L * 24 * 60 * 60 * 1000))
        undoLater()
        assertTrue(settings.dailyBriefingIsReduced("default", "bot-a", false, now))
        undo()
        assertFalse(settings.dailyBriefingIsReduced("default", "bot-a", false, now))
    }

    @Test
    fun anotherSpaceCannotWritePlacementOrCompleteTheSourceSlot() = runTest {
        val settings = repository()
        val first = "2026-12-11#0900"
        val entry = DailyBriefingRecord(
            "2026-12-11",
            "",
            first,
            "bot-a",
            source = BriefingSource("session", "message", "default", briefingDigest("text")),
            kind = BriefingKind.CONTENT,
        )
        assertTrue(settings.finishDailyBriefing(first, entry))
        settings.saveCurrentSpaceId("other")
        settings.markDailyBriefingsRead(setOf(first))
        settings.setDailyBriefingPlacement(first, BriefingPlacement.HIDDEN)
        assertTrue(settings.dailyBriefingsForHomeFlow.first().isEmpty())
        assertEquals(listOf(entry), settings.dailyBriefingsFlow.first())
        val later = "2026-12-11#1200"
        assertFalse(settings.finishDailyBriefing(later, entry.copy(slotKey = later)))
        assertFalse(settings.isDailySummarySlotCompleted(later))
    }

    @Test
    fun scheduledRecapEnrichesExistingLocalCardWithoutRestoringHiddenOrUnreadState() = runTest {
        val settings = repository()
        val local = DailyBriefingRecord(
            "2026-12-11",
            "",
            assistantId = "bot-a",
            source = BriefingSource("session", "message", "default", briefingDigest("live text")),
            kind = BriefingKind.CONTENT,
            feedKey = "local-card",
        )
        settings.appendDailyBriefingFeed(listOf(local, local), "default")
        settings.markDailyBriefingsRead(setOf(local.id))
        settings.setDailyBriefingPlacement(local.id, BriefingPlacement.HIDDEN)
        val slot = "2026-12-11#0900"
        assertFalse(settings.finishDailyBriefing(slot, local.copy(slotKey = slot, feedKey = null, text = "Organized text")))
        assertTrue(settings.isDailySummarySlotCompleted(slot))

        val entry = settings.dailyBriefingsFlow.first().single()
        assertEquals(local.id, entry.id)
        assertTrue(entry.read)
        assertEquals(BriefingPlacement.HIDDEN, entry.placement)
        assertEquals("Organized text", entry.text)
        assertTrue(settings.dailyBriefingsForHomeFlow.first().isEmpty())
    }

    @Test
    fun modelAttemptReservationSurvivesCancellationAndRepositoryRecreation() = runTest {
        val settings = repository()
        val slot = "2026-12-11#0900"
        val concurrent = async { settings.reserveDailyBriefingModelAttempt(slot, "default") }
        val first = settings.reserveDailyBriefingModelAttempt(slot, "default")
        assertEquals(1, listOf(first, concurrent.await()).count { it })
        settings.releaseDailySummarySlot(slot)

        val reopened = repository()
        assertTrue(reopened.dailyBriefingModelAttempted(slot))
        assertFalse(reopened.reserveDailyBriefingModelAttempt(slot, "default"))
        assertFalse(reopened.reserveDailyBriefingModelAttempt("2026-12-11#1200", "different-space"))
    }
}
