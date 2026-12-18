package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssistantReplyRevealTest {
    @Test
    fun sameMessageStreamsUntilFinishingAndRecompositionsKeepTheClock() {
        val history = AssistantReplyRevealState(false, "old")
        val live = history.update(10, true, "reply", "reply", canPublish = false, cancelled = false)
        val later = live.update(30, true, "reply", "reply", canPublish = false, cancelled = false)
        assertNull(later.reveal)
        val finished = later.update(100, false, "reply", null, canPublish = true, cancelled = false)
        assertEquals(AssistantReplyReveal("reply", 100), finished.reveal)
        assertEquals(finished.reveal, finished.update(160, false, "reply", null, true, false).reveal)
    }

    @Test
    fun recognizesPublicationOnEitherSideOfTheLiveDraftHandoff() {
        val live = AssistantReplyRevealState(false, "old").update(10, true, "old", null, true, false)
        val published = live.update(20, true, "reply", null, true, false)
        assertEquals(AssistantReplyReveal("reply", 20), published.reveal)
        val ended = live.update(25, false, "old", null, true, false)
        assertEquals(AssistantReplyReveal("delayed", 30), ended.update(30, false, "delayed", null, true, false).reveal)
        assertNull(ended.update(2_026, false, "loaded", null, true, false).reveal)
    }

    @Test
    fun consecutiveGroupSpeakersCanPublishWithoutALiveIdleFrame() {
        val first = AssistantReplyRevealState(false, null).update(10, true, null, null, true, false, turnKey = "speaker-a")
        val next = first.update(20, true, "reply-a", null, true, false, turnKey = "speaker-b")
        assertEquals(AssistantReplyReveal("reply-a", 20), next.reveal)
        val published = next.update(25, false, "reply-b", null, true, false)
        assertEquals(AssistantReplyReveal("reply-b", 25), published.reveal)
    }

    @Test
    fun stopAndReopenLeaveOnlyStaticReplies() {
        val live = AssistantReplyRevealState(false, "old").update(10, true, "reply", "reply", false, false)
        val stopped = live.update(20, false, "reply", null, true, true)
        assertNull(stopped.reveal)
        assertNull(stopped.update(20, false, "reply", null, true, false).reveal)
        assertNull(AssistantReplyRevealState(false, "old").update(30, false, "history", null, true, false).reveal)
        assertNull(AssistantReplyRevealState(true, "reply").update(40, false, "reply", null, true, false).reveal)
    }

    @Test
    fun reducedMotionDiscardsTheClockWithoutLosingThePublication() {
        val live = AssistantReplyRevealState(false, null).update(10, true, null, null, true, false)
        val still = live.update(20, false, "reply", null, true, false, reducedMotion = true)
        assertEquals(AssistantReplyReveal("reply", null), still.reveal)
        assertEquals(still.reveal, still.update(25, false, "reply", null, true, false).reveal)
    }

    @Test
    fun returningToARecycledRowUsesElapsedTime() {
        assertEquals(1, visibleReplyParts(4, 420, 0))
        assertEquals(1, visibleReplyParts(4, 420, 419))
        assertEquals(2, visibleReplyParts(4, 420, 420))
        assertEquals(3, visibleReplyParts(4, 420, 1_200))
        assertEquals(4, visibleReplyParts(4, 420, 1_500))
    }
}
