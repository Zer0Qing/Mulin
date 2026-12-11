package io.zer0.muse.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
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
