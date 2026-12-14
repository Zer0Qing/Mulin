package io.zer0.muse.quicktask

import io.zer0.muse.ui.markdown.MarkdownBlock
import io.zer0.muse.ui.markdown.parseMarkdown
import io.zer0.muse.ui.markdown.withoutNativeTaskCards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeTaskCardTest {
    @Test
    fun resolvesJsonLineUpdatesAndKeepsSurfacesSeparate() {
        val first =
            envelope(
                "createSurface",
                """{"surfaceId":"notes","catalogId":"${NativeTaskCard.CATALOG}","components":[
            {"id":"root","component":"Material","title":{"@path":"/subject"},"body":{"@path":"/notes/topic~1name"}}
        ],"dataModel":{"subject":"Packing","notes":{"topic/name":"Old"}}}""".replace("\n", ""),
            )
        val update = envelope("updateDataModel", """{"surfaceId":"notes","path":"/notes/topic~1name","value":"Carry boots"}""")
        val other =
            envelope(
                "createSurface",
                """{"surfaceId":"other","catalogId":"${NativeTaskCard.CATALOG}","components":[
            {"id":"root","component":"Material","title":"Other","body":"Other notes"}
        ]}""".replace("\n", ""),
            )
        val delete = envelope("deleteSurface", """{"surfaceId":"other"}""")

        val card = ready(listOf(first, other, update, delete).joinToString("\n"))
        assertEquals(listOf("notes"), card.surfaces.map(NativeTaskSurface::id))
        val proposal = proposal(card)
        assertEquals("Packing", proposal.title)
        assertEquals("Carry boots", proposal.body)
    }

    @Test
    fun componentUpdatesCanCompleteAReadOnlyBasicCatalogTree() {
        val create = envelope("createSurface", """{"surfaceId":"basic"}""")
        val updates =
            envelope(
                "updateComponents",
                """{"surfaceId":"basic","components":[
            {"id":"root","component":"Column","children":["label","missing"],"@catalogId":"https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json"},
            {"id":"label","component":"Text","text":"Useful label","@catalogId":"https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json"}
        ]}""",
            )
        val root = ready("[$create,$updates]").surfaces.single().root
        assertEquals(
            NativeTaskNode.Group(
                listOf(NativeTaskNode.Text("Useful label"), NativeTaskNode.Unavailable),
                NativeTaskNode.Group.Layout.COLUMN,
            ),
            root,
        )
    }

    @Test
    fun rejectsRemoteActionsHiddenButtonsAndUnboundedPayloads() {
        val template = """{"id":"root","component":"Button","child":"label","action":{"event":{
            "name":"save_material","context":{"title":"Trip","body":"Check documents"}
        }}}"""
        val button = proposal(ready(surface(template)))
        assertEquals(NativeTaskKind.MATERIAL, button.kind)
        assertEquals(NativeTaskNode.Unavailable, ready(surface(template.replace("save_material", "install_plugin"))).surfaces.single().root)
        assertEquals(
            NativeTaskNode.Unavailable,
            ready(surface(template.replace("\"child\":\"label\"", "\"disabled\":true"))).surfaces.single().root,
        )
        assertEquals(
            NativeTaskCardResult.Unsupported,
            NativeTaskCard.parse(envelope("callRendererFunction", """{"functionCallId":"request"}""")),
        )
        assertEquals(
            NativeTaskCardResult.Unsupported,
            NativeTaskCard.parse(surface(template).replace("muse://task-cards/v1", "remote-catalog")),
        )
        assertEquals(NativeTaskCardResult.Invalid, NativeTaskCard.parse("[".repeat(25) + "]".repeat(25)))
        assertEquals(NativeTaskCardResult.Invalid, NativeTaskCard.parse(" ".repeat(32_769)))
    }

    @Test
    fun requiresReviewBeforeSavingAValidCalendarDraft() {
        val root = """{"id":"root","component":"Approval","kind":"calendar","title":"Appointment",
            "start":"2026-12-20T12:00","end":"2026-12-20T13:00","location":"Main office"}"""
        val proposal = proposal(ready(surface(root)))
        assertTrue(proposal.requiresApproval)
        assertEquals(NativeTaskNode.Unavailable, ready(surface(root.replace("13:00", "11:00"))).surfaces.single().root)
        val review = NativeTaskCardReview(proposal, proposal.origin("reply_1", "task"), "session_1")
        val before = QuickTaskLibrary(calendarLead = 60)
        assertNull(review.savedDestination(before))
        val (after, receipt) = review.save(before, seenRevision = null, now = 1L)
        assertEquals(QuickTaskStatus.REVIEW, after.receipts.single().status)
        assertNull(after.receipts.single().reminderAt)
        assertEquals(60, after.receipts.single().reminderMinutes)
        assertEquals(proposal.draft, after.receipts.single().draft)
        assertEquals(after.materials.single().id, after.receipts.single().materialId)
        assertEquals(after to receipt, review.save(after, seenRevision = null, now = 2L))
    }

    @Test
    fun changedContentAndSeparateSessionsHaveIndependentReceipts() {
        fun review(item: String, session: String = "session_1"): NativeTaskCardReview {
            val card = ready(surface("""{"id":"root","component":"Checklist","title":"Packing","items":["$item"]}"""))
            val proposal = proposal(card)
            return NativeTaskCardReview(proposal, proposal.origin("reply_1", "task"), session)
        }

        val original = review("Bring boots")
        val changed = review("Bring a coat")
        val different = review("Bring boots", "session_2")
        val (initial, first) = original.save(QuickTaskLibrary(), seenRevision = null, now = 1L)
        assertEquals(original.origin.revision, changed.latestRevision(initial))
        assertThrows(NativeTaskCardChanged::class.java) { changed.save(initial, seenRevision = null, now = 2L) }
        val (revised, second) = changed.save(initial, seenRevision = original.origin.revision, now = 2L)
        val (both, separate) = different.save(revised, seenRevision = null, now = 3L)
        assertNotEquals(first, second)
        assertNotEquals(first, separate)
        assertEquals(3, both.materials.size)
        assertEquals(3, both.receipts.size)
        assertEquals(both, QuickTaskStore.decodeSnapshot(QuickTaskStore.encodeSnapshot(both)))
        assertEquals(first, original.savedDestination(both))
        assertEquals(second, changed.savedDestination(both))
    }

    @Test
    fun fencedCardDataIsExcludedFromLinkPreviewsAndMustBeComplete() {
        val body = """
            https://example.org/visible
            ```a2ui
            https://example.org/inside-card
            ```
            https://example.org/after-card
        """.trimIndent()
        assertEquals(
            listOf("https://example.org/visible", "https://example.org/after-card"),
            withoutNativeTaskCards(body).lineSequence().filter(String::isNotBlank).toList(),
        )
        assertTrue(parseMarkdown(body).filterIsInstance<MarkdownBlock.CodeBlock>().single().closed)
        val partial = "```a2ui\n{}"
        assertTrue(!parseMarkdown(partial).filterIsInstance<MarkdownBlock.CodeBlock>().single().closed)
    }

    private fun envelope(name: String, body: String) = """{"version":"1.0","$name":$body}"""

    private fun surface(component: String) = envelope(
        "createSurface",
        """{"surfaceId":"task","catalogId":"${NativeTaskCard.CATALOG}","components":[$component]}""",
    )

    private fun ready(raw: String) = checkNotNull(NativeTaskCard.parse(raw) as? NativeTaskCardResult.Ready)

    private fun proposal(card: NativeTaskCardResult.Ready) = checkNotNull(card.surfaces.single().root as? NativeTaskNode.Proposal).value
}
