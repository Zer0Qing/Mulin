package io.zer0.muse.data.session

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * R-DB-05: messages_fts 建表 SQL 与 FTS5 external content 触发器。
 *
 * - FTS5 可用:external content 指向 messages,索引原文并使用 SQLite `snippet()`
 *   生成高亮片段;通过触发器与 messages 表增删改同步,避免手动同步漂移。
 * - FTS5 不可用:回退现有 FTS4 + content_ngram 方案,继续由 SessionRepository
 *   手动 delete + insert ngram 维护。
 */
internal object MessageFtsDdl {

    private val FTS5_SQL = """
        CREATE VIRTUAL TABLE IF NOT EXISTS `messages_fts` USING fts5(
            content,
            content='messages',
            content_rowid='rowid',
            tokenize='unicode61'
        )
    """.trimIndent()

    private val FTS4_SQL = """
        CREATE VIRTUAL TABLE IF NOT EXISTS `messages_fts` USING FTS4(
            `message_id` TEXT,
            `content_ngram` TEXT
        )
    """.trimIndent()

    /** FTS5 external content 触发器(与 messages 表增删改同步)。 */
    val legacyFts5Triggers: List<String> = listOf(
        """
        CREATE TRIGGER IF NOT EXISTS messages_fts_ai
        AFTER INSERT ON messages BEGIN
            INSERT INTO messages_fts(rowid, content) VALUES (new.rowid, new.content);
        END
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS messages_fts_ad
        AFTER DELETE ON messages BEGIN
            INSERT INTO messages_fts(messages_fts, rowid, content)
            VALUES ('delete', old.rowid, old.content);
        END
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS messages_fts_au
        AFTER UPDATE OF content ON messages BEGIN
            INSERT INTO messages_fts(messages_fts, rowid, content)
            VALUES ('delete', old.rowid, old.content);
            INSERT INTO messages_fts(rowid, content) VALUES (new.rowid, new.content);
        END
        """.trimIndent(),
    )

    val fts5TriggerSqls = listOf(
        """
        CREATE TRIGGER IF NOT EXISTS messages_fts_ai
        AFTER INSERT ON messages WHEN new.superseded = 0 BEGIN
            INSERT INTO messages_fts(rowid, content) VALUES (new.rowid, new.content);
        END
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS messages_fts_ad
        AFTER DELETE ON messages WHEN old.superseded = 0 BEGIN
            INSERT INTO messages_fts(messages_fts, rowid, content) VALUES ('delete', old.rowid, old.content);
        END
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS messages_fts_au
        AFTER UPDATE OF content, superseded ON messages BEGIN
            INSERT INTO messages_fts(messages_fts, rowid, content)
            SELECT 'delete', old.rowid, old.content WHERE old.superseded = 0;
            INSERT INTO messages_fts(rowid, content)
            SELECT new.rowid, new.content WHERE new.superseded = 0;
        END
        """.trimIndent(),
    )

    const val CLEAR_ACTIVE_INDEX = "INSERT INTO messages_fts(messages_fts) VALUES('delete-all')"
    const val BUILD_ACTIVE_INDEX = "INSERT INTO messages_fts(rowid, content) SELECT rowid, content FROM messages WHERE superseded = 0"

    fun createSql(useFts5: Boolean): String = if (useFts5) FTS5_SQL else FTS4_SQL
}

internal fun verifyRestoreMessageFts(db: SupportSQLiteDatabase, useFts5: Boolean) {
    val exists = db.query(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'messages_fts'",
    ).use { it.moveToFirst() }
    if (!exists) {
        // 区分可用模块下的索引缺失和 SQLite 无法加载恢复所需模块。
        val module = if (useFts5) "fts5" else "fts4"
        db.execSQL("CREATE VIRTUAL TABLE temp.muse_restore_fts_probe USING $module(content)")
        db.execSQL("DROP TABLE temp.muse_restore_fts_probe")
        error("消息搜索索引缺失，修复索引后才能恢复备份")
    }
    val columns = if (useFts5) "content" else "message_id, content_ngram"
    db.query("SELECT $columns FROM messages_fts WHERE messages_fts MATCH 'mulinsnapshotftsprobe' LIMIT 1")
        .use { it.moveToFirst() }
}
