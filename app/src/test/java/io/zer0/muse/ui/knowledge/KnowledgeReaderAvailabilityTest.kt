package io.zer0.muse.ui.knowledge

import io.zer0.muse.knowledge.ingest.ParseCoverage
import io.zer0.muse.knowledge.ingest.ParseCoverageDetails
import io.zer0.muse.knowledge.ingest.parseCoverageDetails
import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeReaderAvailabilityTest {
    @Test
    fun completeAndLegacyKeywordDocumentsOfferSearch() {
        for (coverage in listOf(null, ParseCoverage.COMPLETE)) {
            assertEquals(
                KnowledgeReaderAvailability(KnowledgeReaderParse.READY, KnowledgeReaderIndex.READY, KnowledgeReaderNext.SEARCH_BODY),
                state(coverage = coverage, chunks = 4),
            )
        }
    }

    @Test
    fun partialDocumentsExposeCoverageWhileAllowingSearchOfIndexedText() {
        val state = state(coverage = ParseCoverage.PARTIAL, chunks = 4)
        assertEquals(KnowledgeReaderParse.PARTIAL, state.parsing)
        assertEquals(KnowledgeReaderIndex.READY, state.indexing)
        assertEquals(KnowledgeReaderNext.SEARCH_BODY, state.next)
    }

    @Test
    fun extractedTextWithoutAnIndexOffersIndexCreation() {
        for (coverage in listOf(null, ParseCoverage.COMPLETE, ParseCoverage.PARTIAL)) {
            val state = state(coverage = coverage)
            assertEquals(KnowledgeReaderIndex.PENDING, state.indexing)
            assertEquals(KnowledgeReaderNext.BUILD_INDEX, state.next)
        }
    }

    @Test
    fun emptyUnparsedDocumentsOfferSourceReplacement() {
        assertEquals(
            KnowledgeReaderAvailability(KnowledgeReaderParse.PENDING, KnowledgeReaderIndex.PENDING, KnowledgeReaderNext.REPLACE_SOURCE),
            state(coverage = null, hasText = false),
        )
    }

    @Test
    fun failedAndTextlessParsesDoNotTrustOldChunks() {
        val cases = mapOf(ParseCoverage.NO_TEXT to KnowledgeReaderParse.NO_TEXT, ParseCoverage.FAILED to KnowledgeReaderParse.FAILED)
        for ((coverage, parsing) in cases) {
            assertEquals(
                KnowledgeReaderAvailability(parsing, KnowledgeReaderIndex.PENDING, KnowledgeReaderNext.REPLACE_SOURCE),
                state(coverage = coverage, chunks = 9),
            )
        }
    }

    @Test
    fun runningIndexOffersProgressEvenWhenOlderChunksExist() {
        assertEquals(
            KnowledgeReaderAvailability(KnowledgeReaderParse.READY, KnowledgeReaderIndex.RUNNING, KnowledgeReaderNext.INDEX_PROGRESS),
            state(chunks = 4, running = true),
        )
    }

    @Test
    fun brokenIndexMarkerOverridesChunkCount() {
        val state = state(chunks = 9, broken = true)
        assertEquals(KnowledgeReaderIndex.FAILED, state.indexing)
        assertEquals(KnowledgeReaderNext.BUILD_INDEX, state.next)
    }

    @Test
    fun failedAttemptUsesResultWhenThereIsNoUsableIndex() {
        for ((chunks, broken) in listOf(0 to false, 9 to true)) {
            val state = state(chunks = chunks, broken = broken, failed = true)
            assertEquals(KnowledgeReaderIndex.FAILED, state.indexing)
            assertEquals(KnowledgeReaderNext.INDEX_RESULT, state.next)
        }
    }

    @Test
    fun failedRebuildKeepsSearchWhenTheExistingIndexSurvives() {
        for (coverage in listOf(ParseCoverage.PARTIAL, ParseCoverage.COMPLETE)) {
            val state = state(coverage = coverage, chunks = 4, failed = true)
            assertEquals(KnowledgeReaderIndex.FAILED_WITH_INDEX, state.indexing)
            assertEquals(KnowledgeReaderNext.SEARCH_BODY, state.next)
        }
    }

    @Test
    fun indexMethodUsesHumanReadableCategoriesForStoredKeys() {
        assertEquals(KnowledgeReaderIndexMethod.KEYWORDS, knowledgeReaderIndexMethod(""))
        assertEquals(KnowledgeReaderIndexMethod.KEYWORDS, knowledgeReaderIndexMethod("embed:local_keyword"))
        assertEquals(KnowledgeReaderIndexMethod.ON_DEVICE, knowledgeReaderIndexMethod("embed:local_onnx:sample:digest"))
        assertEquals(KnowledgeReaderIndexMethod.CLOUD, knowledgeReaderIndexMethod("embed:cloud:provider:model"))
        assertEquals(KnowledgeReaderIndexMethod.UNKNOWN, knowledgeReaderIndexMethod("legacy_model"))
    }

    @Test
    fun knownPartialNoteRetainsFailedPagesAndLimits() {
        assertEquals(ParseCoverageDetails(listOf(2, 14), true), parseCoverageDetails("第 2、14 页读取失败，超出解析上限"))
        assertEquals(ParseCoverageDetails(listOf(7), false), parseCoverageDetails("第 7 页读取失败"))
        assertEquals(ParseCoverageDetails(emptyList(), true), parseCoverageDetails("原文超出解析上限被截断(提示)"))
    }

    @Test
    fun unrecognizedNotesDoNotInventPageFailures() {
        assertEquals(ParseCoverageDetails(emptyList(), false), parseCoverageDetails("第 27 页排版信息"))
        assertEquals(ParseCoverageDetails(emptyList(), false), parseCoverageDetails("第 0、99999999999 页读取失败"))
    }

    private fun state(
        coverage: ParseCoverage? = ParseCoverage.COMPLETE,
        hasText: Boolean = true,
        chunks: Int = 0,
        broken: Boolean = false,
        running: Boolean = false,
        failed: Boolean = false,
    ) = knowledgeReaderAvailability(coverage, hasText, chunks, broken, running, failed)
}
