package io.zer0.muse.ui.translate

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateHistoryDeletion89Test {
    @Test
    fun `unstarred clearing uses all 51 records and keeps both favorites`() = runBlocking {
        val dao = HistoryRows()
        val preview = TranslateHistoryDeletion.Preview(TranslateHistoryDeletionScope.Unstarred, dao.readDeletionRows())

        assertEquals(51, preview.totalCount)
        assertEquals(49, preview.deletionCount)
        assertEquals(2, preview.favoriteCount)
        assertEquals(TranslateHistoryDeletionResult.Deleted, dao.deleteIfMatching(preview.rows, false))
        assertEquals(listOf("01", "51"), dao.rows.map { it.id })
    }

    @Test
    fun `explicit full deletion includes both favorites`() = runBlocking {
        val dao = HistoryRows()
        val preview = TranslateHistoryDeletion.Preview(TranslateHistoryDeletionScope.All, dao.readDeletionRows())

        assertEquals(51, preview.deletionCount)
        assertEquals(2, preview.favoriteCount)
        assertEquals(TranslateHistoryDeletionResult.Deleted, dao.deleteIfMatching(preview.rows, true))
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `new records with existing timestamps survive either stale confirmation`() = runBlocking {
        for (scope in TranslateHistoryDeletionScope.entries) {
            val dao = HistoryRows()
            val preview = TranslateHistoryDeletion.Preview(scope, dao.readDeletionRows())
            dao.rows.add(TranslateHistoryDeletionRow("52", 51L, false))

            val result = dao.deleteIfMatching(preview.rows, scope.includesFavorites)

            assertEquals(TranslateHistoryDeletionResult.Changed(dao.readDeletionRows()), result)
            assertEquals(52, dao.rows.size)
            assertEquals(0, dao.deletionCalls)
        }
    }

    @Test
    fun `equal counts with different favorite memberships require reconfirmation`() = runBlocking {
        val dao = HistoryRows()
        val preview = TranslateHistoryDeletion.Preview(TranslateHistoryDeletionScope.Unstarred, dao.readDeletionRows())
        dao.rows[0] = dao.rows[0].copy(favorite = false)
        dao.rows[1] = dao.rows[1].copy(favorite = true)

        assertEquals(TranslateHistoryDeletionResult.Changed(dao.readDeletionRows()), dao.deleteIfMatching(preview.rows, false))
        assertEquals(0, dao.deletionCalls)

        val updated = preview.copy(rows = dao.readDeletionRows(), refreshed = true)
        assertEquals(preview.deletionCount, updated.deletionCount)
        assertEquals(TranslateHistoryDeletionResult.Deleted, dao.deleteIfMatching(updated.rows, false))
        assertEquals(listOf("02", "51"), dao.rows.map { it.id })
    }

    @Test
    fun `opening and discarding a deletion preview makes no writes`() = runBlocking {
        val dao = HistoryRows()
        val initial = dao.readDeletionRows()
        TranslateHistoryDeletion.Preview(TranslateHistoryDeletionScope.All, initial)

        assertEquals(initial, dao.readDeletionRows())
        assertEquals(0, dao.deletionCalls)
    }

    private class HistoryRows : TranslateHistoryDao {
        val rows = (1..51).map { index ->
            TranslateHistoryDeletionRow(index.toString().padStart(2, '0'), index.toLong(), index in listOf(1, 51))
        }.toMutableList()

        var deletionCalls = 0
            private set

        override suspend fun readDeletionRows(): List<TranslateHistoryDeletionRow> = rows.sortedBy { it.id }

        override suspend fun deleteHistoryInScope(includeFavorites: Boolean) {
            deletionCalls++
            rows.removeAll { includeFavorites || !it.favorite }
        }

        override fun observeRecent(limit: Int): Flow<List<TranslateHistoryEntity>> = error("Unexpected recent query")
        override fun observeFavorites(): Flow<List<TranslateHistoryEntity>> = error("Unexpected favorites query")
        override fun observeHistoryMatches(keyword: String, favoritesOnly: Boolean): Flow<List<TranslateHistoryEntity>> =
            error("Unexpected history query")

        override suspend fun search(keyword: String, limit: Int): List<TranslateHistoryEntity> = error("Unexpected search")
        override suspend fun insert(entity: TranslateHistoryEntity): Unit = error("Unexpected insertion")
        override suspend fun insertAll(entities: List<TranslateHistoryEntity>): Unit = error("Unexpected bulk insertion")
        override suspend fun findHistoryItem(id: String): TranslateHistoryEntity? = error("Unexpected single read")
        override suspend fun delete(id: String): Unit = error("Unexpected single deletion")
        override suspend fun deleteAll(): Unit = error("Unexpected unconditional deletion")
        override suspend fun getAll(): List<TranslateHistoryEntity> = error("Unexpected full read")
        override suspend fun count(): Int = error("Unexpected count")
        override suspend fun setFavorite(id: String, favorite: Boolean): Int = error("Unexpected favorite write")
    }
}
