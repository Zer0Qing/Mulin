package io.zer0.muse.ui.stats

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StatsRefreshTest {
    @Test
    fun slowerPreviousRangeCannotPublishAfterTheNewRange() = runTest {
        val refresh = StatsRefresh(this)
        val oldQuery = CompletableDeferred<Int>()
        val newQuery = CompletableDeferred<Int>()
        val published = mutableListOf<Pair<StatsTimeRange, Int>>()
        val failures = mutableListOf<Exception>()

        refresh.launch(
            load = { StatsTimeRange.ALL_TIME to withContext(NonCancellable) { oldQuery.await() } },
            publish = { published += it },
            onFailure = { failures += it },
        )
        runCurrent()
        refresh.launch(
            load = { StatsTimeRange.TODAY to newQuery.await() },
            publish = { published += it },
            onFailure = { failures += it },
        )
        newQuery.complete(2)
        runCurrent()
        oldQuery.complete(1000)
        runCurrent()

        assertEquals(listOf(StatsTimeRange.TODAY to 2), published)
        assertEquals(emptyList<Exception>(), failures)
    }
}
