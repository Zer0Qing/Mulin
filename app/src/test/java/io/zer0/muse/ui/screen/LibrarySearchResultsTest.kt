package io.zer0.muse.ui.screen

import io.zer0.muse.data.artifact.ArtifactChecklist
import io.zer0.muse.data.artifact.ArtifactChecklistItem
import io.zer0.muse.data.artifact.ArtifactChecklistVersion
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.CHECKLIST_ARTIFACT_TYPE
import io.zer0.muse.data.schedule.TaskIdName
import io.zer0.muse.quicktask.QuickTaskAction
import io.zer0.muse.quicktask.QuickTaskDraft
import io.zer0.muse.quicktask.QuickTaskInboxMaterial
import io.zer0.muse.quicktask.QuickTaskLibrary
import io.zer0.muse.quicktask.QuickTaskReceipt
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchResultsTest {
    private val receipt = QuickTaskReceipt(
        id = "receipt-1",
        action = QuickTaskAction.CHECKLIST,
        source = "Private detail from the extracted material",
        draft = QuickTaskDraft(title = "Market supplies", items = listOf("Bring water")),
        reminderMinutes = 0,
        savedRuleApplied = false,
    )
    private val checklist = ArtifactEntity(
        id = "checklist-1",
        sessionId = "session-1",
        messageId = "message-1",
        title = "Market supplies",
        type = CHECKLIST_ARTIFACT_TYPE,
        content = ArtifactChecklist(
            listOf(
                ArtifactChecklistVersion(1L, listOf(ArtifactChecklistItem("Expired item"))),
                ArtifactChecklistVersion(2L, listOf(ArtifactChecklistItem("Bring water"))),
            ),
        ).encode(),
    )
    private val tool = ToolRegistry.ToolDef(
        name = "market",
        description = "Find water prices",
        parameters = emptyMap(),
        riskLevel = ToolRiskLevel.SAFE,
    )

    @Test
    fun matchesAcrossVisibleFieldsAndKeepsExactDestinationIds() {
        val library = QuickTaskLibrary(
            receipts = listOf(receipt),
            materials = listOf(QuickTaskInboxMaterial("material-1", "Market poster\nFree water", 1L, false)),
        )

        val hits = searchLibrary("market  WATER", library, listOf(checklist), listOf(tool))

        assertEquals(
            listOf(
                LibraryHitKind.MATERIAL to "material-1",
                LibraryHitKind.RECEIPT to "receipt-1",
                LibraryHitKind.CHECKLIST to "checklist-1",
                LibraryHitKind.TOOL to "market",
            ),
            hits.map { it.kind to it.id },
        )
        assertEquals("Bring water", hits.first { it.kind == LibraryHitKind.CHECKLIST }.preview)
    }

    @Test
    fun omitsOldChecklistVersionsHiddenAliasesAndSampleReceipts() {
        val library = QuickTaskLibrary(receipts = listOf(receipt.copy(sample = true)))
        val hidden = tool.copy(hiddenFromSchema = true)
        assertTrue(searchLibrary("water", library, emptyList(), listOf(hidden)).isEmpty())
        assertTrue(searchLibrary("Expired", library, listOf(checklist), listOf(tool)).isEmpty())
        assertTrue(searchLibrary(" ", library, listOf(checklist), listOf(tool)).isEmpty())
    }

    @Test
    fun findsScheduledTasksByVisibleNameAndKeepsExactId() {
        val tasks = listOf(TaskIdName("weekly/a", "Water plants weekly"), TaskIdName("daily", "Water plants daily"))
        val hits = searchLibrary(" WEEKLY water ", null, emptyList(), emptyList(), scheduled = tasks)
        assertEquals(listOf(LibraryHit(LibraryHitKind.SCHEDULED_TASK, "weekly/a", "Water plants weekly", "")), hits)
    }

    @Test
    fun keepsSameIdPluginsFromBothInstalledRegistriesDistinct() {
        val entries = listOf(
            LibraryHit(LibraryHitKind.EXTERNAL_PLUGIN, "demo.weather", "Forecast", "Local weather"),
            LibraryHit(LibraryHitKind.PROVIDER_PLUGIN, "demo.weather", "Chat", "Model provider"),
        )
        assertEquals(entries, searchInstalledPlugins("demo.weather", entries))
        assertEquals(entries.take(1), searchInstalledPlugins("weather forecast", entries))
        assertTrue(searchInstalledPlugins("   ", entries).isEmpty())
    }
}
