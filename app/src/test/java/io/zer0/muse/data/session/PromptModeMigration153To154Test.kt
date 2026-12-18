package io.zer0.muse.data.session

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PromptModeMigration153To154Test {
    @Test
    fun existingConversationGetsDefaultModeAndKeepsItsDraft() {
        val legacy = SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext<Context>())
            .callback(object : SupportSQLiteOpenHelper.Callback(153) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE sessions (id TEXT PRIMARY KEY NOT NULL, input_draft TEXT NOT NULL DEFAULT '')")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(legacy).use { helper ->
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO sessions(id, input_draft) VALUES ('old-chat', 'Existing draft')")
            MuseDbMigrations.MIGRATION_153_154.migrate(db)
            db.query("SELECT id, input_draft, prompt_injection_mode FROM sessions").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("old-chat", row.getString(0))
                assertEquals("Existing draft", row.getString(1))
                assertEquals("default", row.getString(2))
                assertFalse(row.moveToNext())
            }
        }
    }
}
