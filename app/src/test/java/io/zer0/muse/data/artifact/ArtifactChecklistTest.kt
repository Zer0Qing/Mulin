package io.zer0.muse.data.artifact

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ArtifactChecklistTest {
    @Test
    fun createsChecklistFromListAndSkipsFencedCode() {
        val reply = """
            ## Plan
            First do the following.
            1. First task
            - [x] Second task
            ~~~bash
            - skip code
            ~~~
            * Third task
        """.trimIndent()

        assertEquals(
            listOf(
                ArtifactChecklistItem("First task"),
                ArtifactChecklistItem("Second task", checked = true),
                ArtifactChecklistItem("Third task"),
            ),
            ArtifactChecklist.initialItems(reply),
        )
    }

    @Test
    fun preservesDuplicateItemsAndComparesCheckboxChanges() {
        val item = ArtifactChecklistItem("Keep")
        val completed = item.copy(checked = true)
        val added = ArtifactChecklistItem("Pack another item")
        val removed = ArtifactChecklistItem("Drop this item")
        val before = ArtifactChecklistVersion(1L, listOf(item, item, removed))
        val after = ArtifactChecklistVersion(2L, listOf(completed, item, added))
        val checklist = ArtifactChecklist(listOf(before, after))

        assertEquals(checklist, ArtifactChecklist.decode(checklist.encode()))
        assertEquals(after.items, ArtifactChecklist.editedItems(after.markdown()))
        assertEquals(ArtifactChecklistChanges(listOf(added), listOf(removed), listOf(completed), emptyList()), after.changesFrom(before))
        assertEquals(ArtifactChecklistChanges(listOf(removed), listOf(added), emptyList(), listOf(item)), before.changesFrom(after))
        assertFalse(after.copy(items = after.items.reversed()).changesFrom(after).hasItemChanges)
        assertNull(ArtifactChecklist.decode("""{"versions":[]}"""))
    }

    @Test
    fun recognizesChineseListsWithoutMistakingHeadingsOrVersionNumbersForItems() {
        assertEquals(
            listOf(ArtifactChecklistItem("带门票"), ArtifactChecklistItem("检查地址", checked = true), ArtifactChecklistItem("充电")),
            ArtifactChecklist.initialItems("## 出门前\n参考版本 2.7.22\n1、带门票\n（2）[x] 检查地址\n• 充电"),
        )
        assertEquals(
            listOf(ArtifactChecklistItem("#活动话题"), ArtifactChecklistItem("2.7.22 发布")),
            ArtifactChecklist.initialItems("# 记录\n#活动话题\n2.7.22 发布"),
        )
    }
}
