package io.zer0.muse.worldbook

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldBookImportNoticeTest {
    private val repository = WorldBookRepository(mockk())

    @Test
    fun ordinarySillyTavernEntryReportsNoIgnoredFields() {
        val preview = repository.previewSillyTavernJson(
            """{"entries":{"0":{"uid":0,"key":["harbor"],"keysecondary":[],"comment":"Harbor",
                "content":"Harbor notes.","constant":false,"vectorized":false,"selective":true,
                "selectiveLogic":0,"addMemo":true,"order":100,"position":0,"disable":false,
                "excludeRecursion":false,"preventRecursion":false,"delayUntilRecursion":false,
                "probability":100,"useProbability":true,"depth":4,"group":"","groupOverride":false,
                "groupWeight":100,"scanDepth":null,"caseSensitive":null,"matchWholeWords":null,
                "automationId":"","role":0,"sticky":0,"cooldown":0,"delay":0,"triggers":[],
                "characterFilter":{"isExclude":false,"names":[],"tags":[]},
                "matchPersonaDescription":false,"matchScenario":false}}}""",
        )
        assertEquals(0, preview.skipped)
        assertEquals(emptyList<WorldBookImportIgnored>(), preview.ignoredFields)
        val entry = preview.entries.single()
        assertEquals("Harbor", entry.name)
        assertEquals(100, entry.priority)
        assertEquals("prepend", entry.injectPosition)
        assertEquals("system", entry.injectTarget)
        assertEquals(4, entry.insertionDepth)
        assertEquals(3, entry.scanDepth)
        assertTrue(entry.enabled)
    }

    @Test
    fun nonDefaultUnsupportedFieldsAndSkippedRowsAreCounted() {
        val preview = repository.previewSillyTavernJson(
            """{"entries":[
                {"comment":"timed","key":["harbor"],"content":"A","sticky":3,"cooldown":2,"delay":1,
                 "probability":40,"useProbability":true,"keysecondary":["port"],"selective":true,"group":"harbor",
                 "triggers":[1],"characterFilter":{"names":["Alice"]},"vectorized":true,"matchScenario":true,
                 "delayUntilRecursion":2,"position":5,"role":3,"automationId":"auto","scanDepth":0},
                {"comment":"plain","key":["harbor"],"content":"B"},
                {"comment":"empty","key":["x"],"content":"  "},
                7
            ]}""",
        )
        assertEquals(2, preview.skipped)
        assertEquals(2, preview.entries.size)
        val ignored = preview.ignoredFields.single()
        assertEquals("timed", ignored.entryName)
        assertEquals(
            listOf(
                "sticky", "cooldown", "delay", "probability", "keysecondary", "group", "automationId",
                "triggers", "delayUntilRecursion", "vectorized", "matchSources", "characterFilter",
                "position", "role", "scanDepth",
            ),
            ignored.fields,
        )
        val entry = preview.entries.first()
        assertTrue(entry.enabled)
        assertEquals("append", entry.injectPosition)
        assertEquals("system", entry.injectTarget)
        assertEquals(1, entry.scanDepth)
    }

    @Test
    fun recursionRestrictionsAreReportedBeforeImport() {
        val preview = repository.previewSillyTavernJson(
            """{"entries":[{"content":"A","excludeRecursion":true,"preventRecursion":true}]}""",
        )
        assertEquals(listOf("excludeRecursion", "preventRecursion"), preview.ignoredFields.single().fields)
    }

    @Test
    fun defaultOrInactiveConditionsDoNotWarn() {
        val preview = repository.previewSillyTavernJson(
            """{"entries":[
                {"comment":"prob","key":["a"],"content":"A","probability":20,"useProbability":false},
                {"comment":"selective","key":["b"],"content":"B","keysecondary":["c"],"selective":false},
                {"comment":"constant","key":["d"],"content":"C","constant":true,"keysecondary":["e"],
                 "vectorized":true,"matchScenario":true,"scanDepth":0}
            ]}""",
        )
        assertEquals(0, preview.skipped)
        assertEquals(emptyList<WorldBookImportIgnored>(), preview.ignoredFields)
    }

    @Test
    fun mixedRolesAtSameDepthAreReportedOnlyForEnabledEntries() {
        val preview = repository.previewSillyTavernJson(
            """{"entries":[
                {"comment":"user-depth","key":["a"],"content":"U","position":4,"role":1,"depth":2},
                {"comment":"assistant-depth","key":["b"],"content":"A","position":4,"role":2,"depth":2},
                {"comment":"other-depth","key":["c"],"content":"C","position":4,"role":1,"depth":1},
                {"comment":"system-depth","key":["d"],"content":"S","position":4,"role":0,"depth":2},
                {"comment":"disabled-depth","key":["e"],"content":"D","position":4,"role":2,"depth":2,"disable":true}
            ]}""",
        )
        assertEquals(0, preview.skipped)
        val ignored = preview.ignoredFields.associate { it.entryName to it.fields }
        assertEquals(
            mapOf(
                "user-depth" to listOf("mixedDepthRoles"),
                "assistant-depth" to listOf("mixedDepthRoles"),
                "system-depth" to listOf("mixedDepthRoles"),
            ),
            ignored,
        )
        assertFalse(ignored.containsKey("other-depth"))
        assertFalse(ignored.containsKey("disabled-depth"))
    }

    @Test
    fun exportedPortableBookReimportsWithoutNotices() = runTest {
        val regex = WorldBookEntryEntity("regex", "Codes", """["A[0-9]{2,3}/B"]""", "Test note", isRegex = true, wholeWord = true)
        val scoped = regex.copy(id = "scoped", name = "Scoped", assistantId = "fixture")
        val dao = mockk<WorldBookDao>()
        coEvery { dao.getAll() } returns listOf(regex, scoped)
        val exported = WorldBookRepository(dao).exportSillyTavernJson()
        val imported = repository.previewSillyTavernJson(exported)
        assertEquals(0, imported.skipped)
        assertEquals(emptyList<WorldBookImportIgnored>(), imported.ignoredFields)
    }
}
