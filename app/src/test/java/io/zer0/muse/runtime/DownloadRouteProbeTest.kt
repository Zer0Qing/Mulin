package io.zer0.muse.runtime

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadRouteProbeTest {
    private val routes = (1..6).map { "https://route$it.example.invalid/archive" }

    @Test
    fun ranksMeasuredRoutesAndKeepsUnmeasuredFallbacksInManifestOrder() = runTest {
        val measured = mutableListOf<String>()
        val result = DownloadRouteProbe.order(routes, 500_000) { url, expectedBytes, index ->
            assertEquals(500_000L, expectedBytes)
            measured += url
            when (index) {
                1 -> 900
                3 -> 300
                else -> null
            }
        }
        assertEquals(routes.take(4), measured)
        assertEquals(listOf(routes[2], routes[0], routes[1], routes[3], routes[4], routes[5]), result)
    }

    @Test
    fun prefersAnExistingResumeRouteWithoutProbingOtherSources() = runTest {
        val resume = routes[2]
        val result = DownloadRouteProbe.order(routes, 500_000, resume) { _, _, _ ->
            error("A surviving partial should try its existing source first")
        }
        assertEquals(listOf(resume) + routes.filterNot { it == resume }, result)
    }

    @Test
    fun boundsInFlightProbesAndKeepsTimedOutRoutesAsFallbacks() = runTest {
        var concurrent = 0
        var peak = 0
        val result = DownloadRouteProbe.order(routes, 500_000) { _, _, index ->
            concurrent += 1
            peak = maxOf(peak, concurrent)
            try {
                if (index == 2) {
                    delay(100)
                } else {
                    delay(10_000)
                }
                1
            } finally {
                concurrent -= 1
            }
        }
        assertEquals(3, peak)
        assertEquals(listOf(routes[1]) + routes.filterNot { it == routes[1] }, result)
    }
}
