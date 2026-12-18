package io.zer0.muse.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * H55 最近使用栏 / 留副本 / 分享前预览；H56 回收站与撤权复核。
 */
class CardLibraryRecentAndTrashTest {

    private val now = 1_700_000_000_000L

    private fun recent(state: String? = """{"count":7}""") = RecentCard(
        sourceId = "msg-1",
        cardId = "msg-1",
        language = "html",
        content = "<div class=\"m-shell\"><input value=7></div>",
        title = "计数器",
        capturedState = state,
        savedAt = now,
    )

    @Test
    fun `continue using takes the live state while save copy keeps the captured one`() {
        val card = recent(state = """{"count":7}""")

        val live = planCardResume(card, CardResumeMode.CONTINUE_USING, """{"count":9}""", true, now)
        assertEquals(CardResumePlan.Continue(card.content, """{"count":9}"""), live)

        val copy = planCardResume(card, CardResumeMode.SAVE_THIS_COPY, null, true, now)
        assertEquals(CardResumePlan.SaveCopy(card.content, """{"count":7}""", now), copy)
    }

    @Test
    fun `unavailable state is explained up front instead of making a blank copy`() {
        val card = recent(state = null)

        val plan = planCardResume(card, CardResumeMode.SAVE_THIS_COPY, liveState = null, canSaveState = false, now = now)

        assertTrue("不能给空白副本：$plan", plan is CardResumePlan.StateUnavailable)
        assertEquals(io.zer0.muse.R.string.card_library_state_unavailable, (plan as CardResumePlan.StateUnavailable).explanationRes)
    }

    @Test
    fun `sensitive input in a card is flagged before sharing`() {
        val withPassword = """<form><input type="password" name="pass"><input name="pin"></form>"""
        val preview = CardSharePolicy.previewShare(withPassword)
        assertTrue(preview.requiresReview)
        assertTrue(preview.sensitiveFields.any { it == "password" || it.contains("pin") })

        val plain = """<div class="m-shell"><button>加一</button></div>"""
        assertFalse(CardSharePolicy.previewShare(plain).requiresReview)
        assertNull(CardLibraryStorage.readRecent(File("missing-dir", "none.json")).firstOrNull())
    }

    @Test
    fun `revoked site drops the old authorization state when restoring`() {
        val trashed = TrashedCard(
            cardId = "msg-1",
            sourceId = "msg-1",
            language = "html",
            content = """<a href="https://api.example.com/x">fetch</a>""",
            title = "同步卡",
            state = """{"token":"abc"}""",
            deletedAt = now,
            referencedSites = TrashedCardPolicy.referencedSites("""https://api.example.com/x"""),
        )
        val revoked = setOf("api.example.com")

        assertEquals(listOf("api.example.com"), TrashedCardPolicy.revokedReferences(trashed, revoked))
        assertNull("已撤权站点的旧授权不能随旧卡恢复", CardLibraryStorage.restoredEntry(trashed, revoked).state)
        assertEquals("未撤权时原样恢复旧状态", trashed.state, CardLibraryStorage.restoredEntry(trashed, emptySet()).state)
    }

    @Test
    fun `expired entries are hidden from pages and pages stay bounded`() {
        val entries = (1..45).map { index ->
            TrashedCard(
                cardId = "card-$index",
                sourceId = "src-$index",
                language = "html",
                content = "<div>$index</div>",
                deletedAt = now - index * 1_000L,
            )
        } + TrashedCard(
            cardId = "card-old",
            sourceId = "src-old",
            language = "html",
            content = "<div>old</div>",
            deletedAt = now - CardLibrary.TRASH_RETENTION_MS - 1L,
        )

        val page = CardLibraryStorage.trashPage(entries, limit = 20, offset = 0, now = now)
        assertEquals(20, page.size)
        assertTrue(page.none { it.cardId == "card-old" })
    }

    @Test
    fun `favorite card content only matches a single card fence`() {
        assertEquals(
            FavoriteCardContent("html", "<div>hi</div>"),
            favoriteCardContent("```html\n<div>hi</div>\n```"),
        )
        assertNull("普通代码块不当成卡片", favoriteCardContent("```kotlin\nfun main() {}\n```"))
        assertNull("多段内容不当成单张卡", favoriteCardContent("前言\n```html\n<div>hi</div>\n```"))
        assertNull(favoriteCardContent("```html\n\n```"))
    }

    @Test
    fun `recent list and trash survive a restart`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "card-library-test-${System.nanoTime()}").apply { mkdirs() }
        val recentFile = File(dir, "recent.json")
        val trashFile = File(dir, "trash.json")
        val cards = listOf(recent())

        CardLibraryStorage.writeRecent(recentFile, cards)
        assertEquals(cards, CardLibraryStorage.readRecent(recentFile))

        val trashed = TrashedCard("card-1", "src-1", "html", "<div>1</div>", "卡", deletedAt = now)
        CardLibraryStorage.writeTrash(trashFile, listOf(trashed))
        assertEquals(listOf(trashed), CardLibraryStorage.readTrash(trashFile))
    }
}
