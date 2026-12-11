package io.zer0.muse.ui.chat

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.promptinjection.PromptInjectionDao
import io.zer0.muse.data.promptinjection.PromptInjectionEntity
import io.zer0.muse.data.promptinjection.PromptInjectionRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.screen.PromptInjectionScreen
import io.zer0.muse.ui.theme.MuseTheme
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PromptInjectionManagementDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun savingAndDeletingWaitForStorageAndKeepTheFormOnFailure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val failSave = AtomicBoolean(true)
        val failDelete = AtomicBoolean(true)
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val dao = database.promptInjectionDao()
            val repository = PromptInjectionRepository(object : PromptInjectionDao by dao {
                override suspend fun upsert(entity: PromptInjectionEntity) {
                    if (failSave.getAndSet(false)) throw IOException("First save failed in the test")
                    dao.upsert(entity)
                }

                override suspend fun deleteById(id: String) {
                    if (failDelete.getAndSet(false)) throw IOException("First delete failed in the test")
                    dao.deleteById(id)
                }
            })
            compose.setContent { MuseTheme { PromptInjectionScreen(onBack = {}, repository = repository) } }
            fun text(id: Int) = context.getString(id)
            fun click(id: Int) = compose.onNode(hasClickAction() and hasText(text(id))).performClick()
            fun await(id: Int) = compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(text(id))).fetchSemanticsNodes().isNotEmpty()
            }
            await(R.string.prompt_injection_empty_title)
            click(R.string.prompt_injection_new_cd)
            click(R.string.common_save)
            await(R.string.prompt_injection_content_required)
            val rule = "Use a short answer"
            compose.onAllNodes(hasSetTextAction())[1].performTextReplacement(rule)
            click(R.string.common_save)
            await(R.string.prompt_injection_save_failed)
            compose.onNode(hasSetTextAction() and hasText(rule)).assertIsDisplayed()
            assertEquals(0, runBlocking { dao.getAll().size })
            click(R.string.common_save)
            val name = text(R.string.prompt_injection_new_default_name)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(name) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(rule, runBlocking { dao.getAll().single().content })
            compose.onNodeWithContentDescription(context.getString(R.string.prompt_injection_switch_label, name)).performClick()
            compose.waitUntil(10_000) { runBlocking { !dao.getAll().single().enabled } }
            assertFalse(runBlocking { dao.getAll().single().enabled })
            compose.onNodeWithContentDescription(context.getString(R.string.prompt_injection_more_label, name)).performClick()
            click(R.string.common_delete)
            click(R.string.common_delete)
            await(R.string.prompt_injection_delete_failed)
            assertEquals(1, runBlocking { dao.getAll().size })
            click(R.string.common_delete)
            await(R.string.prompt_injection_empty_title)
            compose.onNodeWithText(text(R.string.prompt_injection_empty_title)).assertIsDisplayed()
            assertEquals(0, runBlocking { dao.getAll().size })
        } finally {
            database.close()
        }
    }
}
