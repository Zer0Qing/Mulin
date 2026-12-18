package io.zer0.muse.data.review

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageReviewStoreTest {

    @Test
    fun savesListsBySpaceAndSessionAndReplacesSameSourceTarget() = runBlocking {
        val dir = Files.createTempDirectory("message-review-store").toFile()
        try {
            val file = File(dir, "message_reviews.json")
            val store = MessageReviewStore(file)
            val first = record(id = "r1", space = "space-1", session = "s1", createdAt = 10L)
            val otherSpace = record(id = "r2", space = "space-2", session = "s1", createdAt = 20L)
            val otherSession = record(id = "r3", space = "space-1", session = "s2", createdAt = 30L)

            assertTrue(store.save(first))
            assertTrue(store.save(otherSpace))
            assertTrue(store.save(otherSession))
            assertEquals(listOf("r1"), store.list("space-1", "s1").map { it.id })
            assertEquals(listOf("r2"), store.list("space-2", "s1").map { it.id })
            assertEquals(listOf("r3"), store.list("space-1", "s2").map { it.id })

            val replacement = record(id = "r4", space = "space-1", session = "s1", createdAt = 40L)
            assertTrue(store.save(replacement))
            assertEquals(listOf("r4"), store.list("space-1", "s1").map { it.id })

            // 重新打开同一文件仍能读到结果。
            val reopened = MessageReviewStore(file)
            val loaded = reopened.list("space-1", "s1").single()
            assertEquals("r4", loaded.id)
            assertEquals("message-display-1", loaded.sourceDisplayId)
            assertEquals("版本-1", loaded.sourceVersion)
            assertEquals("api.example.com", loaded.targetProviderHost)
            assertTrue(loaded.crossProvider)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun deleteRemovesOnlyMatchingRecord() = runBlocking {
        val dir = Files.createTempDirectory("message-review-delete").toFile()
        try {
            val store = MessageReviewStore(File(dir, "message_reviews.json"))
            assertTrue(store.save(record(id = "r1", space = "space-1", session = "s1")))
            assertTrue(store.save(record(id = "r2", space = "space-1", session = "s1", target = "reviewer-2")))
            assertTrue(store.delete("r1"))
            assertEquals(listOf("r2"), store.list("space-1", "s1").map { it.id })
            assertTrue(store.delete("missing"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun corruptFileFallsBackToEmptyInsteadOfCrashing() = runBlocking {
        val dir = Files.createTempDirectory("message-review-corrupt").toFile()
        try {
            val file = File(dir, "message_reviews.json")
            file.writeText("{not-json")
            val store = MessageReviewStore(file)

            assertTrue(store.list("space-1", "s1").isEmpty())
            assertTrue(store.save(record(id = "r1", space = "space-1", session = "s1")))
            assertEquals(listOf("r1"), store.list("space-1", "s1").map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun statusAndErrorSurvivePersistence() = runBlocking {
        val dir = Files.createTempDirectory("message-review-status").toFile()
        try {
            val file = File(dir, "message_reviews.json")
            val store = MessageReviewStore(file)
            assertTrue(
                store.save(
                    record(
                        id = "r-failed",
                        space = "space-1",
                        session = "s1",
                        status = MessageReviewStatus.FAILED,
                        error = MESSAGE_REVIEW_ERROR_SOURCE_CHANGED,
                    ),
                ),
            )
            val reopened = MessageReviewStore(file)
            val loaded = reopened.list("space-1", "s1").single()
            assertEquals(MessageReviewStatus.FAILED, loaded.status)
            assertEquals(MESSAGE_REVIEW_ERROR_SOURCE_CHANGED, loaded.error)
            assertFalse(loaded.status == MessageReviewStatus.DONE)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun record(
        id: String,
        space: String,
        session: String,
        createdAt: Long = 100L,
        target: String = "reviewer-1",
        status: MessageReviewStatus = MessageReviewStatus.DONE,
        error: String? = null,
    ): MessageReviewRecord = MessageReviewRecord(
        id = id,
        spaceId = space,
        sessionId = session,
        sourceMessageId = "raw-message-1",
        sourceDisplayId = "message-display-1",
        sourceSeq = 7L,
        sourceVersion = "版本-1",
        sourceAssistantId = "author",
        targetAssistantId = target,
        targetAssistantName = "复核助手",
        sourceProviderName = "Original Provider",
        targetProviderName = "Other Provider",
        targetProviderHost = "api.example.com",
        targetModelId = "model-1",
        targetModelName = "Model 1",
        crossProvider = true,
        handoff = MessageReviewHandoff(sourceSeq = 7L, digest = "digest-1"),
        status = status,
        result = if (status == MessageReviewStatus.DONE) {
            MessageReviewResult(MessageReviewVerdict.UNVERIFIED, "仍需验证")
        } else {
            null
        },
        error = error,
        createdAt = createdAt,
        completedAt = createdAt + 1,
        generation = 3L,
    )
}
