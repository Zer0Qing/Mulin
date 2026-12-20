package io.zer0.muse.ui.chat

import io.zer0.muse.data.agentbot.AgentTurnIdentity
import io.zer0.muse.data.agentbot.ForegroundReplyOwner
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.markdown.StreamingMarkdownBlocks
import io.zer0.muse.ui.markdown.collectStreamingMarkdown
import io.zer0.muse.ui.markdown.parseMarkdown
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMotionIsolationTest {
    @Test
    fun lateAttemptCannotOwnAReboundConversationEvenWithEqualIds() {
        val first = AgentTurnIdentity("a", "a1", "request", 3L)
        val old = ForegroundReplyOwner(first, 1L, 5L)
        val revised = first.copy(requestRevision = 4L)
        assertTrue(old.matches("a", "a1", 1L, 5L))
        assertTrue(old.owns(old, first))
        assertFalse(old.matches("b", "b1", 2L, 5L))
        assertFalse(old.matches("a", "a2", 2L, 5L))
        assertFalse(old.matches("a", "a1", 3L, 5L))
        assertFalse(old.matches("a", "a1", 1L, 6L))
        assertFalse(old.owns(null, null))
        assertFalse(old.owns(old, revised))
        assertFalse(old.owns(ForegroundReplyOwner(first, 1L, 5L), first))
        assertFalse(old.owns(old, first.copy()))
    }

    @Test
    fun growingMarkdownKeepsOnlyAnUnchangedPrefix() {
        for (tail in listOf("\n# Heading", "\n```kt\nval value = 1\n```")) {
            val history = StreamingReplyParts()
            val first = "甲。"
            val second = "甲。乙。"
            history.commit(first, history.project(first))
            assertEquals(listOf(first, "乙。"), history.project(second))
            history.commit(second, history.project(second))
            val rich = history.project(second + tail)
            assertEquals(first, rich.first())
            assertEquals(second + tail, rich.joinToString(""))
            history.commit(second + tail, rich)
            assertEquals(listOf("新文"), history.project("新文"))
        }
        assertEquals(listOf("甲。乙。\n# H"), StreamingReplyParts().project("甲。乙。\n# H"))
    }

    @Test
    fun closingInlineSpansRecomputesOnlyAffectedBubbles() {
        for (marker in listOf("**", "`", "~~", "$", "__", "*", "``")) {
            val opening = "前言。" + marker + "甲。乙"
            val final = opening + marker
            val parts = StreamingReplyParts()
            for (n in 1..final.length) {
                val chunk = final.take(n)
                val projected = parts.project(chunk)
                assertEquals(chunk, projected.joinToString(""))
                parts.commit(chunk, projected)
            }
            val result = parts.project(final)
            assertEquals(listOf("前言。", marker + "甲。乙" + marker), result)
            assertEquals(splitChatBubbleText(final), result)
            assertEquals(listOf("前言。", marker + "甲。乙" + marker + "\n# H"), parts.project(final + "\n# H"))
            val together = StreamingReplyParts()
            together.commit(opening, together.project(opening))
            assertEquals(listOf("前言。", marker + "甲。乙" + marker + "\n# H"), together.project(final + "\n# H"))
        }
    }

    @Test
    fun modeRoundTripInvalidatesTheWaitingSendWithoutUnlockingTheDraft() {
        val gate = InterjectionGate()
        assertTrue(gate.begin("scope"))
        val initial = gate.purpose
        gate.changePurpose()
        gate.changePurpose()
        assertTrue(gate.blocks("scope"))
        assertFalse(initial == gate.purpose)
        assertTrue(gate.release("scope"))
        assertFalse(gate.blocks("scope"))
    }

    @Test
    fun protocolTailWithoutItsLastDelimiterNeverBecomesBodyText() {
        val marker = InternalMarkupSanitizer.CARD_STATE_OPEN
        for (cursor in 1 until marker.length) {
            assertEquals("甲。", ("甲。" + marker.take(cursor)).withoutPendingReplyMarker())
            assertFalse(marker.take(cursor).hasDisplayableReplyBody())
        }
        assertFalse("<think>hidden</think>".hasDisplayableReplyBody())
        assertFalse((marker + "private").hasDisplayableReplyBody())
        assertTrue("<think>hidden</think>正文".hasDisplayableReplyBody())
        assertEquals("`[card_state]`", "`[card_state]`".withoutPendingReplyMarker())
    }

    @Test
    fun suspendedParserCannotPublishAnOldReplacementOrAClosedScreen() = runTest {
        val text = MutableStateFlow("甲。")
        val seen = mutableListOf<StreamingMarkdownBlocks>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val updated = CompletableDeferred<Unit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            collectStreamingMarkdown(text, { text.value }, { input ->
                if (input == "甲。") {
                    started.complete(Unit)
                    release.await()
                }
                parseMarkdown(input)
            }) {
                seen += it
                updated.complete(Unit)
            }
        }
        started.await()
        text.value = "乙。"
        release.complete(Unit)
        updated.await()
        assertEquals(listOf("乙。"), seen.map { it.text })
        job.cancelAndJoin()

        val closed = launch(start = CoroutineStart.UNDISPATCHED) {
            collectStreamingMarkdown(text, { text.value }, { input ->
                withContext(NonCancellable) { delay(500L) }
                parseMarkdown(input)
            }) { seen += it }
        }
        closed.cancelAndJoin()
        assertEquals(listOf("乙。"), seen.map { it.text })
    }

    @Test
    fun fullScreenSelectionOutlivesTheSourceRowAndKeepsTheOriginalText() {
        for (size in listOf(7999, 8001)) {
            val panel = ConversationTextSelection()
            val original = "字".repeat(size)
            panel.open("reply", "v1", original)
            val rows = mutableListOf(original)
            repeat(3) { rows += "下一轮" }
            rows.removeAt(0)
            assertTrue(panel.active)
            val held = requireNotNull(panel.snapshot)
            assertTrue(held.keepWhole)
            assertEquals(original, held.text)
            assertEquals("v1", held.versionId)
            panel.close()
            assertNull(panel.snapshot)
        }
    }

    @Test
    fun pendingInterjectionOwnsOneSubmitAndCannotReleaseANewRecipient() = runTest {
        for (saved in listOf(false, true)) {
            for (edit in -1..4) {
                val gate = InterjectionGate()
                val original = listOf("text", "image", "file", "reply", "excerpt")
                val draft = original.toMutableList()
                val finish = CompletableDeferred<Boolean>()
                var submissions = 0
                assertTrue(gate.begin("a/1"))
                val request = launch {
                    if (finish.await() && draft == original && gate.release("a/1")) submissions++
                    gate.release("a/1")
                }
                delay(500)
                repeat(3) { if (!gate.blocks("a/1")) submissions++ }
                assertFalse(gate.begin("a/1"))
                if (edit >= 0) draft[edit] = "edited"
                finish.complete(saved)
                request.join()
                assertEquals(if (saved && edit < 0) 1 else 0, submissions)
                assertFalse(gate.blocks("a/1"))
                if (edit >= 0) assertEquals("edited", draft[edit])
            }
        }
        val gate = InterjectionGate()
        assertTrue(gate.begin("a/1"))
        assertTrue(gate.begin("b/2"))
        assertTrue(gate.begin("a/3"))
        assertFalse(gate.release("a/1"))
        assertTrue(gate.blocks("a/3"))
    }
}
