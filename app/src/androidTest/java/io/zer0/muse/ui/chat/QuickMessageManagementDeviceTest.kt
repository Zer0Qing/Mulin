package io.zer0.muse.ui.chat

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.quickmsg.QuickMessageDao
import io.zer0.muse.data.quickmsg.QuickMessageEntity
import io.zer0.muse.data.quickmsg.QuickMessagePins
import io.zer0.muse.data.quickmsg.QuickMessageRepository
import io.zer0.muse.data.quickmsg.pinKey
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class QuickMessageManagementDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: MuseDb
    private lateinit var dao: QuickMessageDao

    @Before
    fun openDatabase() {
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        dao = database.quickMessageDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun failedSaveKeepsTheDraftThroughRestorationAndRetryWritesOneRow() {
        val writeAttempts = AtomicInteger()
        val failFirstWrite = CompletableDeferred<Unit>()
        val failingDao = object : QuickMessageDao by dao {
            override suspend fun upsert(entity: QuickMessageEntity) {
                if (writeAttempts.incrementAndGet() == 1) {
                    failFirstWrite.await()
                    throw IOException("Save failed in the test")
                }
                dao.upsert(entity)
            }
        }
        val repository = QuickMessageRepository(failingDao)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MuseTheme { QuickMessageLibrary({}, emptyList(), repository) } }

        awaitText(label(R.string.quick_msg_empty_title))
        click(label(R.string.quick_msg_new_cd))
        click(label(R.string.common_save))
        awaitText(label(R.string.quick_msg_content_required))
        assertEquals(0, writeAttempts.get())

        val originalName = label(R.string.quick_msg_new_default_name)
        compose.onNode(hasSetTextAction() and hasText(originalName)).performTextReplacement("Meeting notes")
        compose.onAllNodes(hasSetTextAction())[1]
            .performTextReplacement("Summarize {{input}}")
        click(label(R.string.common_save))
        compose.waitUntil(5_000) { writeAttempts.get() == 1 }
        compose.onNodeWithText(label(R.string.common_save)).assertIsNotEnabled()
        assertTrue(runBlocking { dao.getAll().isEmpty() })
        failFirstWrite.complete(Unit)
        awaitText(label(R.string.quick_msg_save_failed))

        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasSetTextAction() and hasText("Summarize {{input}}")).assertIsDisplayed()
        click(label(R.string.common_save))
        awaitText("Meeting notes")
        val saved = runBlocking { dao.getAll().single() }
        assertEquals(2, writeAttempts.get())
        assertEquals("Summarize {{input}}", saved.content)

        compose.onNode(hasClickAction() and hasText("Meeting notes")).performClick()
        compose.onNode(hasSetTextAction() and hasText("Meeting notes")).performTextReplacement("Call notes")
        click(label(R.string.common_save))
        awaitText("Call notes")
        assertEquals(saved.id, runBlocking { dao.getAll().single().id })

        compose.onNode(hasClickAction() and hasText("Call notes")).performClick()
        compose.onNode(hasSetTextAction() and hasText("Call notes")).performTextReplacement("Recovered notes")
        runBlocking { dao.deleteById(saved.id) }
        click(label(R.string.common_save))
        awaitText(label(R.string.quick_msg_original_removed))
        assertTrue(runBlocking { dao.getAll().isEmpty() })
        click(label(R.string.quick_msg_save_as_new))
        awaitText("Recovered notes")
        val copy = runBlocking { dao.getAll().single() }
        assertNotEquals(saved.id, copy.id)
        assertEquals(saved.content, copy.content)
    }

    @Test
    fun pinIsSavedSeparatelyFromLegacyOrdering() {
        val entry = QuickMessageEntity(
            id = UUID.randomUUID().toString(),
            name = "Pin this fixture",
            content = "Draft",
            sortIndex = 37,
        )
        val pins = QuickMessagePins(context)
        try {
            runBlocking { dao.upsert(entry) }
            val repository = QuickMessageRepository(dao)
            compose.setContent { MuseTheme { QuickMessageLibrary({}, emptyList(), repository) } }
            awaitText(entry.name)
            compose.onNode(hasClickAction() and hasText(entry.name)).performClick()
            compose.onNode(hasClickAction() and hasText(label(R.string.ui107_chat_quick_pin))).performClick()
            click(label(R.string.common_save))
            awaitText(label(R.string.ui107_chat_quick_pinned))

            assertEquals(37, runBlocking { dao.getById(entry.id)?.sortIndex })
            assertTrue(runBlocking { entry.pinKey in pins.pins.first() })
        } finally {
            runBlocking { pins.setPinned(entry, false, ProcessWriteGate.generation) }
        }
    }

    @Test
    fun failedLoadToggleAndDeleteCanBeRetriedWithoutLosingTheEntry() {
        val entry = QuickMessageEntity(id = "existing", name = "Daily update", content = "Original text")
        runBlocking { dao.upsert(entry) }
        val failLoad = AtomicBoolean(true)
        val failToggle = AtomicBoolean(true)
        val failDelete = AtomicBoolean(true)
        val failingDao = object : QuickMessageDao by dao {
            override fun observeAll() = flow {
                if (failLoad.getAndSet(false)) throw IOException("Load failed in the test")
                emitAll(dao.observeAll())
            }

            override suspend fun setEnabled(id: String, enabled: Boolean, updatedAt: Long): Int {
                if (failToggle.getAndSet(false)) throw IOException("Toggle failed in the test")
                dao.upsert(entry.copy(content = "Edited elsewhere"))
                return dao.setEnabled(id, enabled, updatedAt)
            }

            override suspend fun deleteById(id: String) {
                if (failDelete.getAndSet(false)) throw IOException("Delete failed in the test")
                dao.deleteById(id)
            }
        }
        val repository = QuickMessageRepository(failingDao)
        compose.setContent { MuseTheme { QuickMessageLibrary({}, emptyList(), repository) } }

        awaitText(label(R.string.quick_msg_load_failed))
        compose.onNodeWithText(label(R.string.quick_msg_empty_title)).assertDoesNotExist()
        click(label(R.string.common_retry))
        awaitText(entry.name)

        val toggle = compose.onNodeWithContentDescription(context.getString(R.string.quick_msg_switch_label, entry.name))
        toggle.performClick()
        awaitText(label(R.string.quick_msg_toggle_failed))
        toggle.assertIsOn()
        toggle.performClick()
        awaitText("Edited elsewhere")
        compose.waitUntil(10_000) { runBlocking { !dao.getAll().single().enabled } }
        assertFalse(runBlocking { dao.getAll().single().enabled })

        compose.onNodeWithContentDescription(context.getString(R.string.quick_msg_more_label, entry.name)).performClick()
        click(label(R.string.common_delete))
        click(label(R.string.common_delete))
        awaitText(label(R.string.quick_msg_delete_failed))
        assertEquals(entry.id, runBlocking { dao.getAll().single().id })
        click(label(R.string.common_delete))
        awaitText(label(R.string.quick_msg_empty_title))
        assertTrue(runBlocking { dao.getAll().isEmpty() })
    }

    private fun label(id: Int): String = context.getString(id)

    private fun awaitText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(text: String) {
        compose.onNode(hasText(text) and hasClickAction()).performClick()
    }
}
