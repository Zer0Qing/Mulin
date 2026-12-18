package io.zer0.muse.ui.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.data.discoveryChannels
import io.zer0.muse.schedule.DiscoverySources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiscoverySourceSmokeTest {
    @Test fun publicFeedsReturnReadableStories() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("discoveryNetwork") == "yes")
        val counts = runBlocking {
            discoveryChannels.map { channel ->
                async {
                    try {
                        val stories = DiscoverySources.fetch(channel) { true }
                        assertTrue(stories.all { it.source == channel && it.title.isNotBlank() && DiscoverySources.validArticle(it.url) })
                        android.util.Log.i("DiscoverySmoke", "$channel ${stories.size}")
                        stories.size
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("DiscoverySmoke", "$channel ${error.javaClass.simpleName}")
                        0
                    }
                }
            }.awaitAll()
        }
        assertTrue("No readable sources: $counts", counts.sum() > 0)
    }
}
