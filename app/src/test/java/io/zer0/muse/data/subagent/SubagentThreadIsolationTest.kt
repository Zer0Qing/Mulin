package io.zer0.muse.data.subagent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SubagentThreadIsolationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: MuseDb
    private lateinit var store: SubagentThreadStore
    private lateinit var originalCipher: SecureKeyCipher

    @Before
    fun setUp() {
        // JVM 测试没有 Android Keystore，历史记录落盘需要可逆的测试实现；
        // 不注入时 append 会静默失败，读到空历史。
        originalCipher = SecureKeyStore.delegate
        SecureKeyStore.delegate = TestCipher()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        store = SubagentThreadStore(
            dao = db.subagentThreadDao(),
            sessionStore = SubagentSessionStore(tempFolder.newFolder("subagent-sessions")),
        )
    }

    @After
    fun tearDown() {
        db.close()
        SecureKeyStore.delegate = originalCipher
    }

    @Test
    fun `thread cannot be reused by another conversation or assistant`() {
        val threadId = "thread-isolated"
        runBlocking {
            store.getOrCreateForDelegation(
                threadId = threadId,
                parentSessionId = "session-a",
                assistantId = "assistant-a",
                parentTaskId = "task-a",
                parentRunId = "run-a",
                parentRequestId = "request-a",
                taskRevision = 3,
                lastRequestId = "request-a",
            )
        }
        val original = runBlocking { db.subagentThreadDao().getById(threadId) }
        assertNotNull(original)

        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                store.getOrCreate(
                    threadId = threadId,
                    parentSessionId = "session-b",
                    assistantId = "assistant-a",
                )
            }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                store.getOrCreate(
                    threadId = threadId,
                    parentSessionId = "session-a",
                    assistantId = "assistant-b",
                )
            }
        }

        assertEquals(original, runBlocking { db.subagentThreadDao().getById(threadId) })
    }

    @Test
    fun `closed thread rejects late delegation without changing its links`() {
        val threadId = "thread-closed"
        runBlocking {
            store.getOrCreateForDelegation(
                threadId = threadId,
                parentSessionId = "session-a",
                assistantId = "assistant-a",
                parentTaskId = "task-a",
                parentRunId = "run-a",
                parentRequestId = "request-a",
                taskRevision = 3,
                lastRequestId = "request-a",
            )
            store.close(threadId)
        }
        val closed = runBlocking { db.subagentThreadDao().getById(threadId) }
        assertNotNull(closed)

        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                store.getOrCreateForDelegation(
                    threadId = threadId,
                    parentSessionId = "session-a",
                    assistantId = "assistant-a",
                    parentTaskId = "task-b",
                    parentRunId = "run-b",
                    parentRequestId = "request-b",
                    taskRevision = 9,
                    lastRequestId = "request-b",
                )
            }
        }

        assertEquals(closed, runBlocking { db.subagentThreadDao().getById(threadId) })
    }

    @Test
    fun `closing a thread keeps its completed work readable`() = runBlocking {
        val threadId = "thread-readable"
        store.getOrCreate(
            threadId = threadId,
            parentSessionId = "session-a",
            assistantId = "assistant-a",
        )
        val result = UIMessage(role = MessageRole.ASSISTANT, content = "completed result")
        store.appendMessages(threadId, listOf(result), sync = true)

        assertTrue(store.close(threadId))

        assertEquals(listOf(result), store.loadMessages(threadId))
    }

    private class TestCipher : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String =
            "test-encrypted:" + Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))

        override suspend fun decrypt(stored: String): String = decryptOrNull(stored).orEmpty()

        override suspend fun decryptOrNull(stored: String): String? {
            if (!stored.startsWith("test-encrypted:")) return null
            return String(
                Base64.getDecoder().decode(stored.removePrefix("test-encrypted:")),
                Charsets.UTF_8,
            )
        }
    }
}
