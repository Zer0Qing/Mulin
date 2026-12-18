package io.zer0.muse.ui.translate

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslateHistorySafety89DeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun cancelClosesTheConfirmationWithoutSubmitting() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preview = TranslateHistoryDeletion.Preview(
            TranslateHistoryDeletionScope.All,
            listOf(TranslateHistoryDeletionRow("01", 1L, true)),
        )
        val deletion = mutableStateOf<TranslateHistoryDeletion>(preview)
        var dismissals = 0
        compose.setContent {
            MuseTheme {
                TranslateHistoryDeletionDialog(
                    deletion = deletion.value,
                    onConfirm = { error("Cancel submitted a deletion") },
                    onDismiss = {
                        dismissals++
                        deletion.value = TranslateHistoryDeletion.Idle
                    },
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
        compose.runOnIdle { assertEquals(1, dismissals) }
        compose.onNodeWithText(context.getString(R.string.common_cancel)).assertDoesNotExist()
    }

    @Test
    fun olderFavoriteIsVisibleAndSearchDoesNotScopeDeletion() = withHistory { dao ->
        assertEquals(50, dao.observeRecent(50).first().size)
        assertEquals(listOf("51", "01"), dao.observeFavorites().first().map { it.id })
        assertEquals(listOf("01"), dao.observeHistoryMatches("rare", favoritesOnly = false).first().map { it.id })
        assertEquals(listOf("01"), dao.observeHistoryMatches("%_", favoritesOnly = true).first().map { it.id })
        assertTrue(dao.observeHistoryMatches("missing", favoritesOnly = false).first().isEmpty())

        val preview = dao.readDeletionRows()
        assertEquals(51, preview.size)
        assertEquals(2, preview.count { it.favorite })
        assertEquals(TranslateHistoryDeletionResult.Deleted, dao.deleteIfMatching(preview, includeFavorites = false))
        assertEquals(listOf("51", "01"), dao.observeFavorites().first().map { it.id })
        assertEquals(2, dao.count())
    }

    @Test
    fun newRowsAndChangedFavoritesBlockStaleDeletion() = withHistory { dao ->
        val initial = dao.readDeletionRows()
        dao.insert(record(52, favorite = false).copy(createdAt = 1))
        assertTrue(dao.deleteIfMatching(initial, includeFavorites = true) is TranslateHistoryDeletionResult.Changed)
        assertEquals(52, dao.count())

        val updated = dao.readDeletionRows()
        dao.setFavorite("02", true)
        assertTrue(dao.deleteIfMatching(updated, includeFavorites = false) is TranslateHistoryDeletionResult.Changed)
        assertEquals(52, dao.count())

        val latest = dao.readDeletionRows()
        assertEquals(3, latest.count { it.favorite })
        assertEquals(TranslateHistoryDeletionResult.Deleted, dao.deleteIfMatching(latest, includeFavorites = true))
        assertEquals(0, dao.count())
    }

    @Test
    fun singleDeletionPreservesReplacedRecordAndOtherHistory() = withHistory { dao ->
        val confirmed = checkNotNull(dao.findHistoryItem("01"))
        val newer = confirmed.copy(translatedText = "Updated translation")
        dao.insert(newer)

        assertTrue(!dao.deleteConfirmedHistoryItem(confirmed))
        assertEquals(newer, dao.findHistoryItem("01"))
        assertEquals(51, dao.count())

        assertTrue(dao.deleteConfirmedHistoryItem(newer))
        assertEquals(null, dao.findHistoryItem("01"))
        assertEquals(50, dao.count())
        assertEquals(listOf("51"), dao.observeFavorites().first().map { it.id })
    }

    private fun withHistory(test: suspend (TranslateHistoryDao) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MuseDb::class.java).build()
        try {
            runBlocking {
                withTimeout(10_000) {
                    val dao = db.translateHistoryDao()
                    dao.insertAll((1..51).map { record(it, favorite = it == 1 || it == 51) })
                    test(dao)
                }
            }
        } finally {
            db.close()
        }
    }

    private fun record(index: Int, favorite: Boolean) = TranslateHistoryEntity(
        id = index.toString().padStart(2, '0'),
        sourceText = "Source $index",
        translatedText = if (index == 1) "Rare literal %_ match" else "Translation $index",
        sourceLanguage = "English",
        targetLanguage = "中文",
        createdAt = index.toLong(),
        favorite = favorite,
    )
}
