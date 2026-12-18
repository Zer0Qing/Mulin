package io.zer0.muse.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SnapshotChatBrowserTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun messageSearchCanOpenHitBeyondFirstFiveThousandRows() {
        val file = createLegacyDb()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "WITH RECURSIVE counter(n) AS (SELECT 3 UNION ALL SELECT n + 1 FROM counter WHERE n < 5001) " +
                    "INSERT INTO messages SELECT 'x'||n, 's1', 'USER', 'body-'||n, n, n, NULL FROM counter",
            )
        }
        SnapshotChatBrowser.open(context.cacheDir, file).use { browser ->
            val hit = browser.search("body-5001").single()
            assertEquals(5000, browser.messages("s1").size)
            assertEquals("body-5001", browser.messages(hit.sessionId, hitId = hit.messageId).single().content)
            assertTrue(browser.messages("s2", hitId = hit.messageId).isEmpty())
        }
    }

    @Test
    fun opensTheLatestPageAndKeepsContextAroundAnOlderSearchHit() {
        val file = createLegacyDb()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "WITH RECURSIVE counter(n) AS (SELECT 3 UNION ALL SELECT n + 1 FROM counter WHERE n < 5105) " +
                    "INSERT INTO messages SELECT 'x'||n, 's1', 'USER', 'body-'||n, n, n, NULL FROM counter",
            )
            db.execSQL("UPDATE messages SET deletedAt = 10 WHERE id = 'x5000'")
        }
        val original = file.readBytes()
        SnapshotChatBrowser.open(context.cacheDir, file).use { browser ->
            val latest = checkNotNull(browser.messagePage("s1", SnapshotMessageRequest.Latest))
            assertEquals((5056..5105).map { "x$it" }, latest.messages.map { it.id })
            assertNull(latest.later)

            val hit = browser.search("body-5001").single()
            val around = checkNotNull(browser.messagePage(hit.sessionId, SnapshotMessageRequest.Around(hit.messageId)))
            assertEquals(50, around.messages.size)
            assertEquals("x5001", around.matchedId)
            assertEquals(listOf("x4999", "x5001", "x5002"), around.messages.subList(24, 27).map { it.id })
            val older = checkNotNull(browser.messagePage("s1", checkNotNull(around.earlier)))
            val newer = checkNotNull(browser.messagePage("s1", checkNotNull(around.later)))
            assertEquals("x4974", older.messages.last().id)
            assertEquals("x5026", newer.messages.first().id)
            assertTrue((older.messages + around.messages + newer.messages).map { it.id }.let { it.size == it.toSet().size })
            assertNull(browser.messagePage("s2", SnapshotMessageRequest.Around(hit.messageId)))
            assertNull(browser.messagePage("s1", SnapshotMessageRequest.Around("x5000")))
        }
        assertTrue(original.contentEquals(file.readBytes()))
    }

    @Test
    fun pagesAcrossTiedAndNullPositionsAndHidesDeletedSessions() {
        val file = createLegacyDb()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("DELETE FROM messages WHERE sessionId = 's1'")
            db.execSQL(
                "WITH RECURSIVE counter(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM counter WHERE n < 122) " +
                    "INSERT INTO messages SELECT printf('x%03d', n), 's1', 'USER', 'body', 0, " +
                    "CASE WHEN n < 61 THEN NULL ELSE 7 END, NULL FROM counter",
            )
            db.execSQL("UPDATE sessions SET deletedAt = 30 WHERE id = 's2'")
        }
        SnapshotChatBrowser.open(context.cacheDir, file).use { browser ->
            val last = checkNotNull(browser.messagePage("s1", SnapshotMessageRequest.Latest))
            val middle = checkNotNull(browser.messagePage("s1", checkNotNull(last.earlier)))
            val first = checkNotNull(browser.messagePage("s1", checkNotNull(middle.earlier)))
            val expected = (1..122).map { "x" + it.toString().padStart(3, '0') }
            assertEquals(expected, (first.messages + middle.messages + last.messages).map { it.id })
            assertNull(first.earlier)
            val afterNull = checkNotNull(browser.messagePage("s1", checkNotNull(first.later)))
            assertEquals(middle.messages, afterNull.messages)
            assertTrue(checkNotNull(browser.messagePage("s2", SnapshotMessageRequest.Latest)).messages.isEmpty())
            assertNull(browser.messagePage("s2", SnapshotMessageRequest.Around("m3")))
        }
    }

    @Test
    fun usesLegacyTimestampOrIdWhenSequenceIsMissing() {
        val file = createLegacyDb()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("DROP TABLE messages")
            db.execSQL("CREATE TABLE messages (id TEXT PRIMARY KEY, sessionId TEXT, role TEXT, content TEXT, createdAt INTEGER)")
            db.execSQL("INSERT INTO messages VALUES ('a', 's1', 'USER', 'first id', 2), ('z', 's1', 'USER', 'first time', 1)")
        }
        SnapshotChatBrowser.open(context.cacheDir, file).use { browser ->
            val page = checkNotNull(browser.messagePage("s1", SnapshotMessageRequest.Latest))
            assertEquals(listOf("z", "a"), page.messages.map { it.id })
        }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("DROP TABLE messages")
            db.execSQL("CREATE TABLE messages (id TEXT PRIMARY KEY, sessionId TEXT, role TEXT, content TEXT)")
            db.execSQL("INSERT INTO messages VALUES ('z', 's1', 'USER', 'last'), ('a', 's1', 'USER', 'first')")
        }
        SnapshotChatBrowser.open(context.cacheDir, file).use { browser ->
            val page = checkNotNull(browser.messagePage("s1", SnapshotMessageRequest.Latest))
            assertEquals(listOf("a", "z"), page.messages.map { it.id })
        }
    }

    @Test
    fun readsLegacySnapshotSessionsAndSearchesMessagesWithoutTouchingOriginal() {
        val dbFile = createLegacyDb()
        val originalBytes = dbFile.readBytes()

        SnapshotChatBrowser.open(context.cacheDir, dbFile).use { browser ->
            val sessions = browser.listSessions()
            assertEquals(2, sessions.size)
            assertEquals("旅行清单", sessions[0].title)
            assertEquals("小夏", sessions[0].assistantName)
            assertEquals(2, sessions[0].messageCount)
            assertTrue(sessions[1].isAgentSession)

            val hits = browser.search("证件")
            assertEquals(1, hits.size)
            assertEquals(sessions[0].id, hits[0].sessionId)
            assertTrue(hits[0].snippet.contains("证件"))

            val messages = browser.messages(sessions[0].id)
            assertEquals(listOf("USER", "ASSISTANT"), messages.map { it.role })
        }

        assertTrue("只读浏览不能改写备份文件", originalBytes.contentEquals(dbFile.readBytes()))
    }

    @Test
    fun searchesTitleAndOpensOlderMatchesWithoutShowingDeletedChats() {
        val file = createLegacyDb()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("UPDATE sessions SET title = '独有标题', updatedAt = 0 WHERE id = 's1'")
            db.execSQL("UPDATE sessions SET deletedAt = 30 WHERE id = 's2'")
            db.execSQL(
                "WITH RECURSIVE counter(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM counter WHERE n < 500) " +
                    "INSERT INTO sessions(id, title, updatedAt) SELECT 'recent-' || n, '近期会话', n FROM counter",
            )
        }
        val original = file.readBytes()
        SnapshotChatBrowser.open(context.cacheDir, file).use { browser ->
            assertTrue(browser.listSessions().none { it.id == "s1" })
            assertEquals("s1", browser.search("独有标题").single().sessionId)
            val id = browser.search("证件").single().sessionId
            assertEquals("小夏", browser.session(id)?.assistantName)
            assertEquals(2, browser.messages(id).size)
            assertTrue(browser.search("另一个会话").isEmpty())
            assertTrue(browser.messages("s2").isEmpty())
        }
        assertTrue(original.contentEquals(file.readBytes()))
    }

    @Test
    fun opensZipSnapshotByExtractingMuseDbToTemporaryCopy() {
        val dbFile = createLegacyDb()
        val zipFile = File(context.cacheDir, "snapshot.zip")
        ZipOutputStream(zipFile.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("muse.db"))
            zip.write(dbFile.readBytes())
            zip.closeEntry()
        }

        SnapshotChatBrowser.open(context.cacheDir, zipFile).use { browser ->
            assertEquals("旅行清单", browser.listSessions().first().title)
        }
        assertTrue("原始 ZIP 保留", zipFile.isFile)
    }

    private fun createLegacyDb(): File {
        val file = File(context.cacheDir, "legacy-" + System.nanoTime() + ".db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "CREATE TABLE assistants (id TEXT PRIMARY KEY, name TEXT)",
            )
            db.execSQL(
                "CREATE TABLE sessions (" +
                    "id TEXT PRIMARY KEY, title TEXT, createdAt INTEGER, updatedAt INTEGER, " +
                    "assistantId TEXT, isAgentSession INTEGER, messageCount INTEGER, deletedAt INTEGER)",
            )
            db.execSQL(
                "CREATE TABLE messages (" +
                    "id TEXT PRIMARY KEY, sessionId TEXT, role TEXT, content TEXT, createdAt INTEGER, seq INTEGER, deletedAt INTEGER)",
            )
            db.execSQL("INSERT INTO assistants VALUES ('a1', '小夏'), ('a2', '小夏')")
            db.execSQL("INSERT INTO sessions VALUES ('s1', '旅行清单', 1, 20, 'a1', 0, 2, NULL)")
            db.execSQL("INSERT INTO sessions VALUES ('s2', '旅行清单', 1, 10, 'a2', 1, 1, NULL)")
            db.execSQL("INSERT INTO messages VALUES ('m1', 's1', 'USER', '帮我列旅行清单', 2, 1, NULL)")
            db.execSQL("INSERT INTO messages VALUES ('m2', 's1', 'ASSISTANT', '记得带证件和充电器', 3, 2, NULL)")
            db.execSQL("INSERT INTO messages VALUES ('m3', 's2', 'USER', '另一个会话', 1, 1, NULL)")
        }
        return file
    }
}
