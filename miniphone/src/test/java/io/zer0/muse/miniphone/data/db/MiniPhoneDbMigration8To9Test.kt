package io.zer0.muse.miniphone.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 8 → 9 迁移：新增动态触发事件账本，旧数据一条不动。
 *
 * 按导出的 8.json 造一个与真机同形的 v8 库，塞一条会话、一条消息、一条动态，
 * 再让 Room 带全链打开它：新表应建出、版本升到 9、老数据仍在，账本可写可读。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MiniPhoneDbMigration8To9Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var databaseName: String? = null

    @After
    fun tearDown() {
        databaseName?.let { name -> context.deleteDatabase(name) }
    }

    @Test
    fun upgradeCreatesDispatchTableAndKeepsOldRows() {
        val name = LEGACY_DB_NAME
        databaseName = name
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        context.deleteDatabase(name)
        createVersion8Database(file)

        val db = Room.databaseBuilder(context, MiniPhoneDb::class.java, name)
            .addMigrations(
                MINI_PHONE_MIGRATION_1_2,
                MINI_PHONE_MIGRATION_2_3,
                MINI_PHONE_MIGRATION_3_4,
                MINI_PHONE_MIGRATION_4_5,
                MINI_PHONE_MIGRATION_5_6,
                MINI_PHONE_MIGRATION_6_7,
                MINI_PHONE_MIGRATION_7_8,
                MINI_PHONE_MIGRATION_8_9,
            )
            .allowMainThreadQueries()
            .build()
        try {
            assertEquals("库版本升到 9", MINI_PHONE_DB_VERSION, db.openHelper.readableDatabase.version)
            val tables = db.openHelper.readableDatabase
                .query("SELECT name FROM sqlite_master WHERE type='table' AND name LIKE 'mp_%'")
                .use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList() }
            assertTrue("新表 mp_moment_dispatch 应被建出", "mp_moment_dispatch" in tables)

            runBlocking {
                assertEquals(GROUP_THREAD_ID, db.threadDao().getThread(GROUP_THREAD_ID)?.id)
                assertEquals("消息还在", 1, db.messageDao().countInThread(GROUP_THREAD_ID))
                assertNotNull("旧动态还在", db.momentDao().getMoment(MOMENT_ID))

                db.momentDispatchDao().insertIgnore(
                    io.zer0.muse.miniphone.data.db.entity.MpMomentDispatchEntity(
                        dedupeKey = "manual:test",
                        triggerType = "manual",
                        characterId = "c1",
                        windowKey = "moment:test",
                        createdAt = 1_000L,
                    ),
                )
                assertEquals("账本可写可读", "manual:test", db.momentDispatchDao().find("manual:test")?.dedupeKey)
            }
        } finally {
            db.close()
        }
    }

    /** 按 8.json 原样造 v8 库，塞一条会话、一条消息、一条动态。 */
    private fun createVersion8Database(file: File) {
        val schema = JSONObject(readAsset(SCHEMA_ASSET)).getJSONObject("database")
        assertEquals("基线必须是 v8", 8, schema.getInt("version"))
        val legacy = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            val entities = schema.getJSONArray("entities")
            for (index in 0 until entities.length()) {
                val entity = entities.getJSONObject(index)
                val table = entity.getString("tableName")
                legacy.execSQL(entity.getString("createSql").replace(TABLE_PLACEHOLDER, table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (indexAt in 0 until indices.length()) {
                    legacy.execSQL(indices.getJSONObject(indexAt).getString("createSql").replace(TABLE_PLACEHOLDER, table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (index in 0 until setup.length()) {
                legacy.execSQL(setup.getString(index))
            }
            legacy.execSQL(
                "INSERT INTO mp_thread (id, characterId, pinned, unreadCount, lastMessagePreview, lastMessageAt, muted, " +
                    "isGroup, title, titleCustomized) VALUES ('$GROUP_THREAD_ID', 'c1', 0, 1, '晚上见', 3000, 0, 0, '', 0)",
            )
            legacy.execSQL(
                "INSERT INTO mp_message (id, threadId, characterId, sender, type, content, createdAt, status) " +
                    "VALUES ('legacy-1', '$GROUP_THREAD_ID', 'c1', 'user', 'text', '晚上见', 3000, 0)",
            )
            legacy.execSQL(
                "INSERT INTO mp_moment (id, authorId, authorName, content, imagesJson, visibleToJson, createdAt, source) " +
                    "VALUES ('$MOMENT_ID', 'c1', '阿离', '旧动态', '[]', '', 3000, 'ai')",
            )
            legacy.version = 8
        } finally {
            legacy.close()
        }
    }

    private fun readAsset(path: String): String = context.assets.open(path).bufferedReader().use { it.readText() }

    private companion object {
        const val LEGACY_DB_NAME: String = "miniphone-migration-v8.db"
        const val GROUP_THREAD_ID: String = "t-group"
        const val MOMENT_ID: String = "m-legacy"
        const val SCHEMA_ASSET: String = "io.zer0.muse.miniphone.data.db.MiniPhoneDb/8.json"

        /** schema JSON 里的表名占位符，替换成真实表名后才能建表。 */
        const val TABLE_PLACEHOLDER: String = "\${TABLE_NAME}"
    }
}
