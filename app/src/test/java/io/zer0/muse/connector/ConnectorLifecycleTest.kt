package io.zer0.muse.connector

import android.app.Application
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.ui.settings.ConnectorField
import io.zer0.muse.ui.settings.invalidConnectorField
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ConnectorLifecycleTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "fixture.json")
    private val credentials = mutableSetOf<String>()
    private val cipher = object : SecureKeyCipher {
        override suspend fun encrypt(plain: String) = plain.reversed()
        override suspend fun decrypt(stored: String) = stored.reversed()
        override suspend fun decryptOrNull(stored: String) = stored.takeUnless { it == "bad" }?.reversed()
    }
    private fun store() = ConnectorStore(file, cipher, revoke = { credentials.remove(it) })
    private val config = ConnectorConfig(
        id = "a",
        authorizeUrl = "https://login.example.test/a",
        tokenUrl = "https://login.example.test/t",
        clientId = "fixture",
        clientSecret = "secret",
        scope = "read",
        createdAt = 1L,
    )

    @Test
    fun validatesRequiredFieldsAndAllowsOmittedOptionalOrigin() {
        assertEquals(ConnectorField.AUTHORIZE, invalidConnectorField("", "", "", ""))
        assertEquals(ConnectorField.TOKEN, invalidConnectorField(config.authorizeUrl, "http://host.test", "id", ""))
        assertEquals(ConnectorField.CLIENT, invalidConnectorField(config.authorizeUrl, config.tokenUrl, " ", ""))
        assertNull(invalidConnectorField(config.authorizeUrl, config.tokenUrl, "id", ""))
        assertFalse(validConnectorEndpoint("https://u@host.test/token"))
        assertFalse(validConnectorEndpoint("https://host.test/token#part"))
    }

    @Test
    fun legacyRenameKeepsAuthorizationButEveryBoundaryChangeRetiresIt() = runBlocking {
        file.writeText("""{"connectors":[{"id":"a","createdAt":1,"clientId":"fixture","tokenUrl":"https://login.example.test/t"}]}""")
        val legacy = checkNotNull(store().loadOrNull())
        credentials.add("connector_a")
        var saved = store().save(listOf(legacy.single().copy(name = "New")), legacy)
        assertEquals("connector_a", saved.single().credentialId)
        assertTrue(credentials.contains("connector_a"))
        val changes = listOf(
            config, config.copy(scope = "write"), config.copy(clientId = "other", scope = "write"),
            config.copy(clientId = "other", scope = "write", clientSecret = "changed"),
            config, config.copy(authorizeUrl = "https://example.test/auth"),
            config, config.copy(tokenUrl = "https://example.test/token"),
            config, config.copy(apiOrigin = "https://api.example.test"),
        )
        for (next in changes) {
            val previous = saved.single()
            credentials.add(previous.credentialId)
            saved = store().save(listOf(next), saved)
            assertNotEquals(previous.credentialId, saved.single().credentialId)
            assertTrue(credentials.isEmpty())
            assertTrue(runCatching { store().persistIfCurrent(previous) { credentials.add(previous.credentialId) } }.isFailure)
            assertTrue(credentials.isEmpty())
            assertEquals(saved, store().loadOrNull())
        }
        val current = saved.single()
        store().persistIfCurrent(current) { credentials.add(current.credentialId) }
        assertTrue(credentials.contains(current.credentialId))
        store().save(emptyList(), saved)
        assertTrue(credentials.isEmpty())
        assertTrue(runCatching { store().persistIfCurrent(current) { credentials.add(current.credentialId) } }.isFailure)
        assertEquals(emptyList<ConnectorConfig>(), store().loadOrNull())
    }

    @Test
    fun scopedDocumentRevocationInvalidatesOldCallsAndKeepsAccountAuthorization() = runBlocking {
        val original = store().save(listOf(config.copy(apiOrigin = "https://open.feishu.cn"))).single()
        val owner = ConnectorOwner("space", "chat", "assistant")
        val grant = ConnectorDocumentGrant("grant", "docfixture", owner)
        assertEquals(emptyList<ConnectorDocumentGrant>(), original.documentGrants)
        val granted = store().updateDocumentGrants(original) { listOf(grant) }.single()
        assertFalse(store().isCallCurrent(original))
        assertTrue(store().isCurrent(original))
        val unchanged = store().updateDocumentGrants(granted) { it }.single()
        assertEquals(granted, unchanged)
        val revoked = store().updateDocumentGrants(granted) { emptyList() }.single()
        assertFalse(store().isCallCurrent(granted))
        assertEquals(granted.credentialId, revoked.credentialId)
        val regranted = store().updateDocumentGrants(revoked) { listOf(grant) }.single()
        assertFalse(store().isCallCurrent(granted))
        assertTrue(store().isCallCurrent(regranted))
        assertEquals(emptyList<ConnectorDocumentGrant>(), store().disconnect(regranted).single().documentGrants)
    }

    @Test
    fun malformedOrUndecryptableFileCannotBeReplacedByAdd() = runBlocking {
        for (raw in listOf("{", "{}", """{"connectors":[{"id":"bad","clientSecret":"bad"}]}""")) {
            file.writeText(raw)
            assertNull(store().loadOrNull())
            assertTrue(runCatching { store().save(listOf(config)) }.isFailure)
            assertEquals(raw, file.readText())
        }
    }

    @Test
    fun writeFailurePreservesCredentialsAndCleanupFailureRetriesOnReopen() = runBlocking {
        val old = store().save(listOf(config))
        val key = old.single().credentialId
        credentials.add(key)
        val failed = ConnectorStore(file, cipher, revoke = { credentials.remove(it) }, write = { _, _ -> throw IOException() })
        val before = file.readText()
        assertTrue(runCatching { failed.save(emptyList(), old) }.isFailure)
        assertEquals(before, file.readText())
        assertTrue(credentials.contains(key))
        ConnectorStore(file, cipher, revoke = { throw IOException() }).save(emptyList(), old)
        assertTrue(credentials.contains(key))
        assertEquals(emptyList<ConnectorConfig>(), store().loadOrNull())
        assertTrue(credentials.isEmpty())
    }

    @Test
    fun simultaneousDeletesCannotResurrectADeletedRow() = runBlocking {
        val old = store().save(listOf(config, config.copy(id = "b")))
        val results = old.map { row ->
            async { runCatching { store().save(old - row, old) } }
        }.awaitAll()
        val winner = results.single { it.isSuccess }.getOrThrow()
        assertEquals(winner, store().loadOrNull())
        assertEquals(1, winner.size)
        store().save(emptyList(), winner)
        assertTrue(checkNotNull(store().loadOrNull()).isEmpty())
    }
}
