package io.zer0.muse.miniphone.data.moment

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.data.db.MiniPhoneDb
import io.zer0.muse.miniphone.data.media.MpImageStore
import io.zer0.muse.miniphone.newInMemoryMiniPhoneDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 角色动态的触发身份与防重复发帖:
 *
 *  - 手动刷新与定时任务用不同的事件 id,不会把两类事件当成同一个;
 *  - 同一事件重放只落一条;
 *  - 不同事件落在同一个 90 分钟窗口时也只落一条。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MpMomentTriggerIdentityTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: MiniPhoneDb
    private lateinit var repository: MpMomentsRepository
    private var idSeq = 0

    @Before
    fun setUp() {
        db = newInMemoryMiniPhoneDb()
        repository = MpMomentsRepository(
            momentDao = db.momentDao(),
            likeDao = db.momentLikeDao(),
            commentDao = db.momentCommentDao(),
            imageStore = MpImageStore(directory = File(context.cacheDir, "moment-trigger"), openStream = { null }),
            database = db,
            now = { 1_000L },
            newId = { "moment-${idSeq++}" },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun sameEventReplayOnlyWritesOneMoment() = runBlocking {
        val first = repository.insertFromCharacter(
            character = CHARACTER,
            content = "第一条",
            trigger = MpMomentTrigger.MANUAL,
            dedupeKey = "manual:token-1",
            windowKey = "moment:1",
        )
        val second = repository.insertFromCharacter(
            character = CHARACTER,
            content = "重放",
            trigger = MpMomentTrigger.MANUAL,
            dedupeKey = "manual:token-1",
            windowKey = "moment:2",
        )

        assertNotNull(first)
        assertNull("同一事件重放不能再发一条", second)
        assertEquals(1, db.momentDao().count())
        assertEquals(1, db.momentDispatchDao().count())
    }

    @Test
    fun failedMomentInsertReleasesEventAndAllowsRetry() = runBlocking {
        val sql = db.openHelper.writableDatabase
        val dedupeKey = "manual:retry-after-write-error"
        sql.execSQL(
            "CREATE TRIGGER reject_moment BEFORE INSERT ON mp_moment " +
                "BEGIN SELECT RAISE(ABORT, 'fixture write failure'); END",
        )
        try {
            assertThrows(SQLiteConstraintException::class.java) {
                runBlocking { repository.insertFromCharacter(CHARACTER, "有正文", dedupeKey = dedupeKey) }
            }
            assertNull(db.momentDispatchDao().find(dedupeKey))
            assertEquals(0, db.momentDao().count())
        } finally {
            sql.execSQL("DROP TRIGGER reject_moment")
        }

        assertNotNull(repository.insertFromCharacter(CHARACTER, "有正文", dedupeKey = dedupeKey))
        assertEquals(1, db.momentDao().count())
        assertEquals(1, db.momentDispatchDao().count())
    }

    @Test
    fun differentEventsInTheSameWindowOnlyWriteOneMoment() = runBlocking {
        val manual = repository.insertFromCharacter(
            character = CHARACTER,
            content = "手动这条",
            trigger = MpMomentTrigger.MANUAL,
            dedupeKey = "manual:token-2",
            windowKey = "moment:shared",
        )
        val scheduled = repository.insertFromCharacter(
            character = CHARACTER,
            content = "定时这条",
            trigger = MpMomentTrigger.SCHEDULED,
            dedupeKey = "scheduled:slot-1:c1",
            windowKey = "moment:shared",
        )

        assertNotNull(manual)
        assertNull("同一窗口里第二个入口不能再发", scheduled)
        assertEquals(1, db.momentDao().count())
    }

    @Test
    fun manualAndScheduledKeepDistinctTriggerIdentities() = runBlocking {
        repository.insertFromCharacter(
            character = CHARACTER,
            content = "手动",
            trigger = MpMomentTrigger.MANUAL,
            dedupeKey = "manual:token-3",
            windowKey = "moment:10",
        )
        repository.insertFromCharacter(
            character = CHARACTER,
            content = "定时",
            trigger = MpMomentTrigger.SCHEDULED,
            dedupeKey = "scheduled:slot-3:c1",
            windowKey = "moment:11",
        )

        assertEquals("manual", db.momentDispatchDao().find("manual:token-3")?.triggerType)
        assertEquals("scheduled", db.momentDispatchDao().find("scheduled:slot-3:c1")?.triggerType)
        assertEquals(2, db.momentDao().count())
    }
}

private val CHARACTER = MpCharacter(id = "c1", name = "阿离")
