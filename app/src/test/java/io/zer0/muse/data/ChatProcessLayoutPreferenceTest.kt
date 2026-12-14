package io.zer0.muse.data

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.AppJson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ChatProcessLayoutPreferenceTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun oldPreferencesDefaultToCombinedAndTheSelectionIsPersistedIndependently() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val files = directory.newFolder()
        val context = object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
        val key = stringPreferencesKey("chat_preferences_json")
        val store = context.museSettingsDataStore
        store.edit {
            it[key] = """{"showReasoning":false,"showToolCallDetails":false,"streamResponse":false}"""
        }

        val settings = ChatSettingsStore(context)
        val old = settings.getChatPreferences()
        assertTrue(ChatPreferences().combineThinkingAndOperations)
        assertTrue(old.combineThinkingAndOperations)
        assertEquals(false, old.showReasoning)
        assertEquals(false, old.showToolCallDetails)
        assertEquals(false, old.streamResponse)

        settings.updateChatPreferences { it.copy(combineThinkingAndOperations = false) }
        val stored = AppJson.parseToJsonElement(store.data.first()[key].orEmpty()).jsonObject
        assertEquals(false, stored["combineThinkingAndOperations"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(old.copy(combineThinkingAndOperations = false), ChatSettingsStore(context).getChatPreferences())

        settings.updateChatPreferences { it.copy(showReasoning = true, showToolCallDetails = true) }
        val updated = old.copy(showReasoning = true, showToolCallDetails = true, combineThinkingAndOperations = false)
        assertEquals(updated, settings.getChatPreferences())
        settings.updateChatPreferences { it.copy(combineThinkingAndOperations = true) }
        assertEquals(updated.copy(combineThinkingAndOperations = true), ChatSettingsStore(context).getChatPreferences())
    }
}
