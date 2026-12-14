package io.zer0.muse.data

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.schedule.briefingObservationPairs
import io.zer0.muse.schedule.localArticle
import io.zer0.muse.schedule.withLiveStructure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ui107BriefingEngineTest {
    @Test
    fun correctionAndResolutionOnlyReplaceRelatedEarlierTurns() {
        val original = "The multiplexer selects channels using three address bits."
        assertTrue(briefingSuperseded(original, listOf("Correction: only two bits changed.")))
        assertTrue(briefingSuperseded(original, listOf("The circuit is ready.", "Correction: the multiplexer needs a retest.")))
        assertFalse(briefingSuperseded(original, listOf("Look at the experiment.", "Correction: read the meter later.")))
        assertTrue(briefingSuperseded(original, listOf("Resolved.")))
    }

    @Test
    fun observedPairsRequireExplicitExpectedAndActualValues() {
        assertEquals(
            listOf(listOf("001", "100"), listOf("100", "001")),
            briefingObservationPairs("预期：001，实测：100。想选：100，实际选中：001。下次试 011。"),
        )
        assertTrue(briefingObservationPairs("Try 011 next and check whether it selects 110.").isEmpty())
    }

    @Test
    fun editedMessageHasANewOriginAndIdenticalContentKeepsItsOrigin() {
        val origin = BriefingSource("session", "message", "space", "first")
        val entry = DailyBriefingRecord("2026-12-14", "", source = origin)
        assertTrue(entry.hasSameOrigin(entry.copy(read = true, slotKey = "2026-12-14#0900")))
        assertFalse(entry.hasSameOrigin(entry.copy(source = origin.copy(contentDigest = "edited"))))
        assertFalse(entry.hasSameOrigin(entry.copy(source = origin.copy(spaceId = "elsewhere"))))
    }

    @Test
    fun settingsRecordHoldsOnlyAReferenceWhileLiveArticleCanShowAuthorizedEvidence() {
        val context = mockk<Context>()
        every { context.getString(any()) } returns "Reading note"
        val material = BriefingConversations.Material(
            BriefingSource("session", "message", "space", "digest"),
            "assistant", "Assistant", "How does the multiplexer select a channel?",
            topicId = "inferred:one",
            searchTerms = listOf("multiplexer"),
            local = BriefingLocalEvidence.Knowledge("document", "chunk", "version"),
        )
        val article = requireNotNull(material.localArticle(context))
        val privateExcerpt = "The documented output switches on the falling edge."
        val entry = DailyBriefingRecord("2026-12-14", "", source = material.source, article = article)
        val encoded = AppJson.encodeToString(DailyBriefingRecord.serializer(), entry)
        assertFalse(encoded.contains(privateExcerpt))
        assertNull(article.comparison)
        assertNull(article.practice)
        assertEquals(
            privateExcerpt,
            article.withLiveStructure(context, material.text, BriefingLocalEvidenceContent("Doc", privateExcerpt))
                .practice?.answer,
        )
    }
}
