package io.zer0.muse.data.media

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.session.MuseDb
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import java.io.File

abstract class MediaGenerationManagerTestFixture {
    protected lateinit var context: Context
    private lateinit var db: MuseDb
    protected lateinit var dao: MediaGenDao
    protected lateinit var storage: MediaAssetStorage

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.mediaGenDao()
        storage = MediaAssetStorage(context, OkHttpClient())
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "media_studio").deleteRecursively()
    }

    protected fun failedRetryFixture(id: String, kind: String, provider: String, model: String) = MediaGenTaskEntity(
        id = id,
        kind = kind,
        status = MediaGenTaskEntity.STATUS_FAILED,
        prompt = "fixture",
        providerId = provider,
        modelId = model,
        createdAt = 1L,
        updatedAt = 2L,
    )
}
