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
class MediaTaskVisibilityMigrationTest {
    @Test
    fun existingTasksRemainVisibleAndKeepTheirProviderCheckpoint() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .callback(object : SupportSQLiteOpenHelper.Callback(150) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    MuseDbMigrations.MIGRATION_140_141.migrate(db)
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            val db = helper.writableDatabase
            val params = """{"prompt":"fixture","providerId":"provider","modelId":"model","remoteTask":{"taskId":"fixture-number"}}"""
            db.execSQL(
                "INSERT INTO media_gen_tasks VALUES ('existing','VIDEO','FAILED','fixture','provider','model',?,NULL,0,'offline','studio',100,100)",
                arrayOf(params),
            )
            MuseDbMigrations.MIGRATION_150_151.migrate(db)
            db.query("SELECT status, paramsJson, errorMessage, hiddenFromRecent FROM media_gen_tasks WHERE id = 'existing'").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("FAILED", row.getString(0))
                assertEquals(params, row.getString(1))
                assertEquals("offline", row.getString(2))
                assertEquals(0, row.getInt(3))
            }
        }
    }
}
