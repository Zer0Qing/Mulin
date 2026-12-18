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
class FolderHierarchyMigration143To144Test {

    @Test
    fun legacyFlatFoldersRemainRootsAndKeepTheirRows() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .callback(object : SupportSQLiteOpenHelper.Callback(143) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE folders (" +
                            "id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, sortIndex INTEGER NOT NULL DEFAULT 0, " +
                            "createdAt INTEGER NOT NULL DEFAULT 0, updatedAt INTEGER NOT NULL DEFAULT 0, " +
                            "expanded INTEGER NOT NULL DEFAULT 1, sessionCount INTEGER NOT NULL DEFAULT 0)",
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        FrameworkSQLiteOpenHelperFactory().create(configuration).use { helper ->
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO folders (id, name) VALUES ('legacy', '旧平面目录')")

            MuseDbMigrations.MIGRATION_143_144.migrate(db)

            db.query("SELECT id, name, parentId FROM folders WHERE id = 'legacy'").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("legacy", row.getString(0))
                assertEquals("旧平面目录", row.getString(1))
                assertTrue("旧平面目录必须是根节点", row.isNull(2))
            }
        }
    }
}
