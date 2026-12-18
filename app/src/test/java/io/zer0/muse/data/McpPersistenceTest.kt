package io.zer0.muse.data

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.mcp.McpFeishuAuthConfig
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpServerConfig
import io.zer0.muse.mcp.McpTokenInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class McpPersistenceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val original = SecureKeyStore.delegate
    private val key = stringPreferencesKey("mcp_servers_json")
    private val server = McpServerConfig("fixture", "Fixture", url = "https://example.test/mcp")
    private val token = McpTokenInfo(accessToken = "fixture")

    @Before
    fun prepare() {
        SecureKeyStore.delegate = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String) = plain.reversed()
            override suspend fun decrypt(stored: String) = stored.reversed()
            override suspend fun decryptOrNull(stored: String) = stored.takeUnless { it == "bad" }?.reversed()
        }
        runBlocking { context.museSettingsDataStore.edit { it.remove(key) } }
    }

    @After
    fun restore() {
        SecureKeyStore.delegate = original
    }

    @Test
    fun unreadableConfigBlocksReplacement() = runBlocking {
        val settings = SettingsRepository(context, mockk(relaxed = true))
        for (raw in listOf("[", """[{"id":"fixture","name":"Fixture","headers":{"X-Private":"bad"}}]""")) {
            context.museSettingsDataStore.edit { it[key] = raw }
            assertNull(settings.mcpServerSnapshot.first())
            assertTrue(runCatching { settings.saveMcpServers(listOf(server), emptyList()) }.isFailure)
            assertEquals(raw, context.museSettingsDataStore.data.first()[key])
        }
    }

    @Test
    fun staleEditsAndLateTokenWritesCannotReplaceTheNewTarget() = runBlocking {
        val settings = SettingsRepository(context, mockk(relaxed = true))
        settings.saveMcpServers(listOf(server), emptyList())
        assertTrue(settings.saveMcpToken(server, token))
        val renamed = server.copy(name = "Renamed")
        settings.saveMcpServers(listOf(renamed), listOf(server))
        assertEquals(token, settings.getMcpToken(renamed))
        assertTrue(runCatching { settings.saveMcpServers(emptyList(), listOf(server)) }.isFailure)
        val changed = renamed.copy(url = "https://other.example.test/mcp")
        settings.saveMcpServers(listOf(changed), listOf(renamed))
        assertNull(settings.getMcpToken(changed))
        assertFalse(settings.saveMcpToken(renamed, token))
        assertTrue(settings.saveMcpToken(changed, token))
        settings.clearMcpToken(renamed)
        assertEquals(token, settings.getMcpToken(changed))
        val feishu = changed.copy(feishuAuth = McpFeishuAuthConfig(true, "app", "secret"))
        settings.saveMcpServers(listOf(feishu), listOf(changed))
        assertNull(settings.getMcpToken(feishu))
        settings.saveMcpServers(emptyList(), listOf(feishu))
        assertFalse(settings.saveMcpToken(feishu, token))
    }

    @Test
    fun staleSelectionAndFailedTrialPreserveEveryAssistantBinding() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).allowMainThreadQueries().build()
        val repo = AssistantRepository(db.assistantDao(), context, database = db)
        val registry = McpRegistry(mockk(relaxed = true), SettingsRepository(context, mockk(relaxed = true)), context, repo)
        try {
            val disabled = server.copy(enabled = false)
            assertTrue(registry.addServer(disabled))
            assertFalse(registry.reconnect(server.id))
            assertTrue(registry.serverStatuses.value.isEmpty())
            assertFalse(registry.updateServer(server, expected = server))
            repo.upsert(AssistantEntity(id = "a", name = "A", mcpServerIdsJson = """["fixture","other"]"""))
            repo.upsert(AssistantEntity(id = "b", name = "B"))
            assertTrue(runCatching { registry.setAssistantBindings(server.id, emptySet(), emptySet()) }.isFailure)
            assertFalse(registry.canOpenAssistantTrial(server.id, "b"))
            assertEquals(listOf("fixture", "other"), repo.parseMcpServerIds(checkNotNull(repo.getById("a"))))
            assertEquals(emptyList<String>(), repo.parseMcpServerIds(checkNotNull(repo.getById("b"))))
            registry.setAssistantBindings(server.id, setOf("b"), setOf("a"))
            assertEquals(listOf("other"), repo.parseMcpServerIds(checkNotNull(repo.getById("a"))))
            assertEquals(listOf("fixture"), repo.parseMcpServerIds(checkNotNull(repo.getById("b"))))
            registry.removeServer(server.id)
            assertFalse(registry.reconnect(server.id))
            assertTrue(repo.parseMcpServerIds(checkNotNull(repo.getById("b"))).isEmpty())
        } finally {
            registry.shutdown()
            db.close()
        }
    }
}
