package io.zer0.muse.miniphone.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 朋友圈阅读位置:按读者与「全部/我的」分开存,写进去能原样读回来,清除后回到顶部。
 *
 * 跑真 DataStore(临时文件),不替身 —— 要验的正是键与值的落盘行为。
 */
class MpMomentReadingPositionStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var storeScope: CoroutineScope
    private lateinit var store: MpMomentReadingPositionStore

    @Before
    fun setUp() {
        storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val file = File(tempFolder.newFolder(), "miniphone_settings.preferences_pb")
        store = DataStoreMpMomentReadingPositionStore(
            PreferenceDataStoreFactory.create(scope = storeScope, produceFile = { file }),
        )
    }

    @After
    fun tearDown() {
        storeScope.cancel()
    }

    @Test
    fun positionsAreKeptPerReaderAndMode() = runTest {
        store.save("local", onlyMine = false, MpMomentReadingPosition(index = 12, offset = 34))
        store.save("local", onlyMine = true, MpMomentReadingPosition(index = 3, offset = 5))
        store.save("c1", onlyMine = false, MpMomentReadingPosition(index = 7, offset = 8))

        assertEquals(MpMomentReadingPosition(12, 34), store.load("local", onlyMine = false))
        assertEquals(MpMomentReadingPosition(3, 5), store.load("local", onlyMine = true))
        assertEquals(MpMomentReadingPosition(7, 8), store.load("c1", onlyMine = false))
        assertNull("没存过的读者从顶部开始", store.load("c2", onlyMine = false))
    }

    @Test
    fun clearOnlyRemovesTheChosenScope() = runTest {
        store.save("local", onlyMine = false, MpMomentReadingPosition(index = 1, offset = 2))
        store.save("local", onlyMine = true, MpMomentReadingPosition(index = 3, offset = 4))

        store.clear("local", onlyMine = false)

        assertNull(store.load("local", onlyMine = false))
        assertEquals(MpMomentReadingPosition(3, 4), store.load("local", onlyMine = true))
    }
}
