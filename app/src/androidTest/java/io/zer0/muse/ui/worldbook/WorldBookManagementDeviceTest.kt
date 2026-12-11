package io.zer0.muse.ui.worldbook

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_CARD_TAG
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.worldbook.WorldBookDao
import io.zer0.muse.worldbook.WorldBookEntryEntity
import io.zer0.muse.worldbook.WorldBookRepository
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorldBookManagementDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: MuseDb

    @Before
    fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun editingAndDeletingWaitForWritesAndRecoverFromFailure() {
        val dao = database.worldBookDao()
        val failSave = AtomicBoolean(true)
        val failDelete = AtomicBoolean(true)
        val failingDao = object : WorldBookDao by dao {
            override suspend fun saveIfCurrent(original: WorldBookEntryEntity?, updated: WorldBookEntryEntity): Boolean {
                if (failSave.getAndSet(false)) throw IOException("Test write failure")
                return dao.saveIfCurrent(original, updated)
            }

            override suspend fun deleteIfCurrent(original: WorldBookEntryEntity): Boolean {
                if (failDelete.getAndSet(false)) throw IOException("Test delete failure")
                return dao.deleteIfCurrent(original)
            }
        }
        val viewModel = WorldBookViewModel(WorldBookRepository(failingDao), context)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MuseTheme { WorldBookScreen({}, viewModel) } }
        await(R.string.worldbook_empty_title)
        click(R.string.worldbook_new_cd)
        click(R.string.common_save)
        await(R.string.worldbook_content_required)
        field(0).performTextReplacement("Harbor notes")
        field(1).performTextReplacement("harbor")
        field(2).performTextReplacement("The harbor is quiet.")
        click(R.string.common_save)
        await(R.string.worldbook_entry_save_failed)
        assertTrue(runBlocking { dao.getAll().isEmpty() })
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasSetTextAction() and hasText("The harbor is quiet.")).assertIsDisplayed()
        click(R.string.common_save)
        compose.waitUntil(10_000) { runBlocking { dao.getAll().size == 1 } }
        val switch = context.getString(R.string.worldbook_entry_enabled_label, "Harbor notes")
        val menu = context.getString(R.string.worldbook_entry_actions, "Harbor notes")
        compose.onNodeWithContentDescription(switch).performClick()
        compose.waitUntil(10_000) { runBlocking { !dao.getAll().single().enabled } }
        compose.onNodeWithContentDescription(menu).performClick()
        click(R.string.common_delete)
        click(R.string.common_delete)
        await(R.string.worldbook_entry_delete_failed)
        assertEquals(1, runBlocking { dao.getAll().size })
        click(R.string.common_delete)
        await(R.string.worldbook_empty_title)
        assertTrue(runBlocking { dao.getAll().isEmpty() })
    }

    @Test
    fun filePickersPreviewImportAndWriteExportToTheChosenDocument() {
        val dao = database.worldBookDao()
        val viewModel = WorldBookViewModel(WorldBookRepository(dao), context)
        val source = File.createTempFile("worldbook-import-", ".json", context.cacheDir)
        val destination = File.createTempFile("worldbook-export-", ".json", context.cacheDir)
        try {
            source.writeText("""{"entries":{"0":{"comment":"Pier fixture","key":["pier"],"content":"Follow the pier."},"1":null}}""")
            val launched = mutableListOf<String?>()
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        val intent = contract.createIntent(context, input)
                        launched += intent.action
                        val document = when (intent.action) {
                            Intent.ACTION_OPEN_DOCUMENT -> source
                            Intent.ACTION_CREATE_DOCUMENT -> destination
                            else -> error("Unexpected world book file action")
                        }
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(document)))
                    }
                }
            }
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    MuseTheme { WorldBookScreen({}, viewModel) }
                }
            }
            await(R.string.worldbook_empty_title)
            click(R.string.worldbook_import)
            awaitText(context.getString(R.string.worldbook_import_skipped, 1))
            assertTrue(runBlocking { dao.getAll().isEmpty() })
            compose.onNode(
                hasClickAction() and hasText(context.getString(R.string.worldbook_import)) and
                    hasAnyAncestor(hasTestTag(MUSE_DIALOG_CARD_TAG)),
            ).performClick()
            awaitText("Pier fixture")
            click(R.string.worldbook_export)
            compose.waitUntil(10_000) { destination.readText().contains("Follow the pier.") }
            val roundTrip = WorldBookRepository(dao).previewSillyTavernJson(destination.readText())
            assertEquals("Pier fixture", roundTrip.entries.single().name)
            assertEquals(listOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_CREATE_DOCUMENT), launched)
        } finally {
            source.delete()
            destination.delete()
        }
    }

    private fun field(index: Int) = compose.onAllNodes(hasSetTextAction())[index]

    private fun await(resource: Int) = awaitText(context.getString(resource))

    private fun awaitText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun click(resource: Int) = compose.onNode(hasClickAction() and hasText(context.getString(resource))).performClick()
}
