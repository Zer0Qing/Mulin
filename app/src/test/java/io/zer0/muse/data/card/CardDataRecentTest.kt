package io.zer0.muse.data.card

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** H55：最近使用栏的记录与重启恢复。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CardDataRecentTest {

    @Test
    fun `recent cards keep most-recent-first order and survive restart`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefix = "recent-${System.nanoTime()}"
        val first = "$prefix-a"
        val second = "$prefix-b"
        val store = CardDataStore(context)
        store.awaitRestore()

        store.put(first, """{"n":1}""")
        store.put(second, """{"n":2}""")
        store.put(first, """{"n":3}""")

        assertEquals(listOf(first, second), store.recent().map { it.cardId }.filter { it.startsWith(prefix) })

        val restarted = CardDataStore(context)
        assertEquals(
            listOf(first, second),
            restarted.recentAfterRestore().map { it.cardId }.filter { it.startsWith(prefix) },
        )
    }
}
