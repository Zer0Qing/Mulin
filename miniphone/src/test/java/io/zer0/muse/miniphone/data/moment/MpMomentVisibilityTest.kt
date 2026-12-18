package io.zer0.muse.miniphone.data.moment

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.miniphone.data.db.MiniPhoneDb
import io.zer0.muse.miniphone.data.db.MpMomentSource
import io.zer0.muse.miniphone.data.db.entity.MpMomentEntity
import io.zer0.muse.miniphone.data.media.MpImageStore
import io.zer0.muse.miniphone.newInMemoryMiniPhoneDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 动态可见范围:visibleToJson 不只是写进去,角色侧读时间线时真的按读者过滤。
 *
 * 本机用户的完整时间线保持作者视角;角色的查询只返回公开 + 明确包含该角色的动态。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MpMomentVisibilityTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: MiniPhoneDb
    private lateinit var repository: MpMomentsRepository

    @Before
    fun setUp() {
        db = newInMemoryMiniPhoneDb()
        repository = MpMomentsRepository(
            database = db,
            momentDao = db.momentDao(),
            likeDao = db.momentLikeDao(),
            commentDao = db.momentCommentDao(),
            imageStore = MpImageStore(directory = File(context.cacheDir, "moment-visibility"), openStream = { null }),
            now = { 1_000L },
            newId = { "new-id" },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun wildcardAndCombinedViewerIdsDoNotExpandTheAudience() = runBlocking {
        insertMoment("selected", "c1,c2", 1L)
        assertEquals(null, repository.publish("范围", emptyList(), "我", MpMomentAudience.Selected(setOf("c1,c2"))))
        for (viewer in listOf("c_", "%", "C1", "c1,c2")) {
            assertTrue(repository.pageFor(viewer, 20, 0).isEmpty())
        }
    }

    @Test
    fun audienceEncodingKeepsLegacyFormat() {
        assertEquals("", MpMomentAudience.Public.encode())
        assertEquals(MP_LOCAL_ACTOR_ID, MpMomentAudience.Private.encode())
        assertEquals("c1,c2", MpMomentAudience.Selected(setOf("c2", "c1")).encode())
        assertEquals(MpMomentAudience.Public, MpMomentAudience.decode(""))
        assertEquals(MpMomentAudience.Private, MpMomentAudience.decode(MP_LOCAL_ACTOR_ID))
        assertEquals(MpMomentAudience.Selected(setOf("c1", "c2")), MpMomentAudience.decode(" c1, c2 "))
    }

    @Test
    fun selectedAudienceOnlyShowsToTheChosenReader() = runBlocking {
        insertMoment("public", visibleToJson = "", at = 1L)
        insertMoment("private", visibleToJson = MP_LOCAL_ACTOR_ID, at = 2L)
        insertMoment("for-c1", visibleToJson = "c1", at = 3L)
        insertMoment("for-c2", visibleToJson = "c2", at = 4L)
        insertMoment("for-both", visibleToJson = "c1,c2", at = 5L)

        assertEquals(
            "c1 只看到公开、给自己和共同的",
            listOf("for-both", "for-c1", "public"),
            repository.pageFor("c1", limit = 20, offset = 0).map { it.id },
        )
        assertEquals(
            "c2 不会串到 c1 的私密动态",
            listOf("for-both", "for-c2", "public"),
            repository.pageFor("c2", limit = 20, offset = 0).map { it.id },
        )
        assertEquals(
            "本机用户保留作者视角,全部可见",
            5,
            repository.page(limit = 20, offset = 0).size,
        )
    }

    @Test
    fun prefixIdsDoNotMatchLongerIds() = runBlocking {
        insertMoment("for-c10", visibleToJson = "c10", at = 1L)
        insertMoment("for-c1", visibleToJson = "c1", at = 2L)

        assertEquals(
            "c1 不能因为前缀相同看到 c10 的动态",
            listOf("for-c1"),
            repository.pageFor("c1", limit = 20, offset = 0).map { it.id },
        )
    }

    @Test
    fun publishWithSelectedAudienceWritesTheIdList() = runBlocking {
        val row = checkNotNull(
            repository.publish(
                content = "只给阿离看",
                imageUris = emptyList(),
                authorName = "子奇",
                audience = MpMomentAudience.Selected(setOf("c1")),
            ),
        )
        assertEquals("c1", db.momentDao().getMoment(row.id)?.visibleToJson)
        assertTrue(MpMomentAudience.decode(row.visibleToJson).visibleTo("c1"))
        assertFalse(MpMomentAudience.decode(row.visibleToJson).visibleTo("c2"))
    }

    private suspend fun insertMoment(id: String, visibleToJson: String, at: Long) {
        db.momentDao().insert(
            MpMomentEntity(
                id = id,
                authorId = MP_LOCAL_ACTOR_ID,
                authorName = "子奇",
                content = "动态 $id",
                visibleToJson = visibleToJson,
                createdAt = at,
                source = MpMomentSource.USER,
            ),
        )
    }
}
