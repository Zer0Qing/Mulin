package io.zer0.muse.data.config

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ConfigBundleImportCopyTest {
    @Test
    fun repeatedImportDoesNotOverwriteEditedCopyOrGlobalWorldbook() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val current = ConfigBundleTestData.assistant(systemPrompt = "我的提示词")
            val global = ConfigBundleTestData.worldBook(content = "本机词条")
            db.assistantDao().upsert(current)
            db.worldBookDao().upsert(global)
            val bundle = ConfigBundleTestData.bundle()
            assertTrue(ConfigBundleImporter.importCopy(db, bundle, emptyList()))
            val copy = db.assistantDao().getAll().single { it.id != current.id }
            db.assistantDao().upsert(copy.copy(systemPrompt = "编辑过的副本"))
            assertFalse(ConfigBundleImporter.importCopy(db, bundle.copy(exportedAt = bundle.exportedAt + 1L), emptyList()))
            assertEquals(2, db.assistantDao().getAll().size)
            assertEquals("编辑过的副本", db.assistantDao().getById(copy.id)?.systemPrompt)
            assertEquals(current, db.assistantDao().getById(current.id))
            assertEquals(global, db.worldBookDao().getById(global.id))
            val importedBook = db.worldBookDao().getAll().single { it.id != global.id }
            assertEquals(copy.id, importedBook.assistantId)
        } finally {
            db.close()
        }
    }
}
