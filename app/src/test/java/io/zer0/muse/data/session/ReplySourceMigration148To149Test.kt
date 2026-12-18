package io.zer0.muse.data.session

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReplySourceMigration148To149Test {
    @Test
    fun legacyQuotesKeepTheirTextAndNoUnprovenSource() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .callback(object : SupportSQLiteOpenHelper.Callback(148) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE messages (id TEXT PRIMARY KEY NOT NULL, content TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE message_outbox (id TEXT PRIMARY KEY NOT NULL, text TEXT NOT NULL)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val storedText = "> Same words\n\nFollow up"
        FrameworkSQLiteOpenHelperFactory().create(configuration).use { helper ->
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO messages (id, content) VALUES ('old', ?)", arrayOf(storedText))
            db.execSQL("INSERT INTO message_outbox (id, text) VALUES ('pending', ?)", arrayOf(storedText))
            MuseDbMigrations.MIGRATION_148_149.migrate(db)

            for (query in listOf("SELECT content, replyToMessageId FROM messages", "SELECT text, replyToMessageId FROM message_outbox")) {
                db.query(query).use { row ->
                    assertTrue(row.moveToFirst())
                    assertEquals(storedText, row.getString(0))
                    assertTrue(row.isNull(1))
                }
            }
        }
    }
}
