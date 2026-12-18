package io.zer0.muse.runtime

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.ToolPkgMemoryArgs
import io.zer0.muse.data.plugin.ToolPkgMemoryLibrary
import io.zer0.muse.data.plugin.ToolPkgMemoryMethod
import io.zer0.muse.data.plugin.ToolPkgMemoryScope
import io.zer0.muse.data.plugin.ToolPkgMemorySqliteStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ToolPkgMemoryStoreInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = ToolPkgMemoryScope("fixture", "example", "publisher", "assistant", "space")

    private fun withStore(block: (ToolPkgMemorySqliteStore, File) -> Unit) {
        val file = File.createTempFile("toolpkg-memory-", ".db", context.cacheDir)
        try {
            ToolPkgMemorySqliteStore(context, file).use { block(it, file) }
        } finally {
            android.database.sqlite.SQLiteDatabase.deleteDatabase(file)
        }
    }

    private fun args(json: String) = ToolPkgMemoryArgs(AppJson.decodeFromString(JsonObject.serializer(), json))

    private fun apply(store: ToolPkgMemorySqliteStore, target: ToolPkgMemoryScope, method: ToolPkgMemoryMethod, json: String) {
        val prior = store.read(target)
        store.commit(target, prior, ToolPkgMemoryLibrary.change(method, prior.records, args(json), 1L)) {}
    }

    @Test fun durableRelationsSurviveReopenAndIdsNeverSelectAnotherLibrary() = withStore { store, file ->
        val other = scope.copy(spaceId = "another-space")
        val anotherPublisher = scope.copy(publisher = "another-publisher")
        for (target in listOf(scope, other)) {
            apply(store, target, ToolPkgMemoryMethod.CREATE, """{"title":"A","content":"first"}""")
            apply(store, target, ToolPkgMemoryMethod.CREATE, """{"title":"B","content":"second"}""")
            apply(store, target, ToolPkgMemoryMethod.LINK, """{"sourceTitle":"A","targetTitle":"B"}""")
        }
        val id = store.read(scope).records.links.single().id
        ToolPkgMemorySqliteStore(context, file).use { reopened ->
            val unrelated = reopened.read(other).records
            assertNotEquals(id, unrelated.links.single().id)
            assertThrows(IllegalArgumentException::class.java) {
                ToolPkgMemoryLibrary.change(ToolPkgMemoryMethod.DELETE_LINK, unrelated, args("""{"linkId":$id}"""), 1L)
            }
            assertTrue(reopened.read(anotherPublisher).records.nodes.isEmpty())
            apply(reopened, scope, ToolPkgMemoryMethod.DELETE, """{"title":"A"}""")
            assertTrue(reopened.read(scope).records.links.isEmpty())
            assertEquals(1, reopened.read(other).records.links.size)
        }
    }

    @Test fun cancelledOrFailedCommitsLeaveNoEntryOrDanglingReference() = withStore { store, _ ->
        val create = args("""{"title":"A","content":"fixture"}""")
        val prior = store.read(scope)
        val change = ToolPkgMemoryLibrary.change(ToolPkgMemoryMethod.CREATE, prior.records, create, 1L)
        assertThrows(CancellationException::class.java) {
            store.commit(scope, prior, change) { throw CancellationException("approval revoked") }
        }
        assertEquals(prior, store.read(scope))
        store.writableDatabase.execSQL("CREATE TRIGGER fail_write BEFORE INSERT ON libraries BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        assertThrows(SQLiteException::class.java) { store.commit(scope, prior, change) {} }
        assertEquals(prior, store.read(scope))
        store.writableDatabase.execSQL("DROP TRIGGER fail_write")
        store.commit(scope, prior, change) {}
        assertEquals(1, store.read(scope).records.nodes.size)
    }

    @Test fun staleApprovalsDoNotOverwriteEditsOrRecreateClearedRecords() = withStore { store, _ ->
        val before = store.read(scope)
        val create = ToolPkgMemoryLibrary.change(
            ToolPkgMemoryMethod.CREATE,
            before.records,
            args("""{"title":"A","content":"first"}"""),
            1L,
        )
        store.commit(scope, before, create) {}
        assertThrows(IllegalStateException::class.java) { store.commit(scope, before, create) {} }
        val current = store.read(scope)
        val update = ToolPkgMemoryLibrary.change(
            ToolPkgMemoryMethod.UPDATE,
            current.records,
            args("""{"oldTitle":"A","content":"new"}"""),
            1L,
        )
        store.clear(scope.pluginId)
        assertThrows(IllegalStateException::class.java) { store.commit(scope, current, update) {} }
        assertThrows(IllegalStateException::class.java) { store.commit(scope, before, create) {} }
        assertTrue(store.read(scope).records.nodes.isEmpty())
    }
}
