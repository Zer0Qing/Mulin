package io.zer0.muse.ui.artifact

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Ui107ArtifactReplyVersionsDeviceTest {
    @Test
    fun isolatedVersionsStopResolvingWhenTheirReplyOrArtifactIsRemoved() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MuseDb::class.java).build()
        try {
            val repository = ArtifactRepository(database.artifactDao())
            val messages = database.messageDao()
            database.sessionDao().insert(SessionEntity("first", "First", 1, 1))
            database.sessionDao().insert(SessionEntity("other", "Other", 1, 1))

            suspend fun add(id: String, index: Int, session: String, group: String) {
                messages.upsert(MessageEntity(
                    id = "reply-$id",
                    sessionId = session,
                    role = "ASSISTANT",
                    content = "[artifact:$id]",
                    createdAt = index.toLong(),
                    variantGroupId = group,
                    variantIndex = index,
                ))
                repository.upsert(ArtifactEntity(id, session, "reply-$id", "Bench", "html", "<p>$id</p>", "html"))
            }

            add("draft", 0, "first", "variants")
            add("revised", 1, "first", "variants")
            add("different-session", 2, "other", "variants")
            add("different-reply", 2, "first", "unrelated")

            val choices = repository.observeReplyVersions("revised").first()
            assertEquals(listOf("revised", "draft"), choices.map { it.artifact.id })
            val draft = choices.last()
            assertTrue(repository.hasReplyVersion("revised", draft))

            messages.deleteById("reply-draft")
            assertFalse(repository.hasReplyVersion("revised", draft))
            assertEquals(listOf("revised"), repository.observeReplyVersions("revised").first().map { it.artifact.id })

            repository.delete("revised")
            assertTrue(repository.observeReplyVersions("revised").first().isEmpty())
        } finally {
            database.close()
        }
    }
}
