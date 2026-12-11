package io.zer0.muse.automation.home

import io.zer0.muse.data.SecureKeyCipher
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HomeAssistantScenesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val token = "temporary-scene-fixture"
    private val scene = HomeScene("scene.reading_room", "Reading room", true)
    private val cipher = object : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String =
            "enc_v1:" + Base64.getEncoder().encodeToString(plain.encodeToByteArray())
        override suspend fun decrypt(stored: String): String =
            Base64.getDecoder().decode(stored.removePrefix("enc_v1:")).decodeToString()
    }

    @Test
    fun listsOnlyScenesAndRequiresOptInWithAnEncryptedLocalConnection() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(states))
            val file = File(folder.root, "connection.enc")
            val connector = HomeAssistantScenes(file, cipher = cipher)
            val config = connector.save(null, server.url("/bridge/").toString(), token, allowActivation = false)
            assertTrue(file.readText().startsWith("enc_v1:"))
            assertFalse(file.readText().contains(token))
            assertFalse(file.readText().contains(config.address))
            val shown = connector.list()
            assertEquals(listOf(scene.copy(available = false, id = "scene.bedtime", title = "Bedtime"), scene), shown.scenes)
            val request = server.takeRequest(1, TimeUnit.SECONDS)
            assertEquals("GET", request?.method)
            assertEquals("/bridge/api/states", request?.path)
            assertTrue(request?.getHeader("Authorization") == "Bearer $token")
            assertEquals(HomeSceneProblem.CHANGED, problem { connector.offer(shown, scene) })
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun duplicateApprovalAndReloadReuseTheReceiptWithoutSendingTheSceneTwice() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(states))
            server.enqueue(MockResponse().setBody("[]"))
            val file = File(folder.root, "connection.enc")
            val connector = HomeAssistantScenes(file, cipher = cipher)
            connector.save(null, server.url("/").toString(), token, allowActivation = true)
            val approval = connector.offer(connector.list(), scene)
            val first = async { connector.activate(approval) }
            val second = async { connector.activate(approval) }
            val saved = first.await()
            assertEquals(HomeSceneDelivery.ACCEPTED, saved.delivery)
            assertEquals(saved, second.await())
            val reopened = HomeAssistantScenes(file, cipher = cipher)
            assertEquals(saved, reopened.activate(approval))
            assertEquals(2, server.requestCount)
            server.takeRequest(1, TimeUnit.SECONDS)
            val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("POST", request.method)
            assertEquals("/api/services/scene/turn_on", request.path)
            assertEquals("""{"entity_id":"scene.reading_room"}""", request.body.readUtf8())
        }
    }

    @Test
    fun uncertainActionIsNeverRetriedAndBlocksNewApprovalsUntilReviewed() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(states))
            server.enqueue(MockResponse().setResponseCode(408).setHeader("Retry-After", "0"))
            server.enqueue(MockResponse().setBody(states))
            val file = File(folder.root, "connection.enc")
            val connector = HomeAssistantScenes(file, cipher = cipher)
            val connection = connector.save(null, server.url("/").toString(), token, allowActivation = true)
            val approval = connector.offer(connector.list(), scene)
            val receipt = connector.activate(approval)
            assertEquals(HomeSceneDelivery.UNKNOWN, receipt.delivery)
            assertEquals(2, server.requestCount)
            val reopened = HomeAssistantScenes(file, cipher = cipher)
            assertEquals(receipt, reopened.connection()?.receipt)
            assertEquals(receipt, reopened.activate(approval))
            val fresh = reopened.list()
            assertEquals(HomeSceneProblem.REVIEW_PENDING, problem { reopened.offer(fresh, scene) })
            assertEquals(
                HomeSceneDelivery.RESOLVED,
                reopened.acknowledge(connection.revision, approval.id).receipt?.delivery,
            )
            assertEquals(HomeSceneProblem.CHANGED, problem { reopened.offer(fresh, scene) })
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun changedEndpointCannotReuseCredentialsOrSendPreviouslyApprovedAction() = runTest {
        MockWebServer().use { source ->
            MockWebServer().use { destination ->
                source.enqueue(MockResponse().setBody(states))
                val connector = HomeAssistantScenes(File(folder.root, "connection.enc"), cipher = cipher)
                val original = connector.save(null, source.url("/").toString(), token, true)
                val old = connector.offer(connector.list(), scene)
                val newAddress = destination.url("/").toString()
                assertEquals(HomeSceneProblem.TOKEN, problem { connector.save(original.revision, newAddress, "", false) })
                assertEquals(original, connector.connection())
                val updated = connector.save(original.revision, newAddress, "other-fixture-token", true)
                assertEquals(HomeSceneProblem.CHANGED, problem { connector.activate(old) })
                assertEquals(0, destination.requestCount)
                connector.disconnect(updated.revision)
                assertNull(connector.connection())
            }
        }
    }

    @Test
    fun doesNotForwardAuthorizationAcrossRedirectsAndRejectsPublicCleartext() = runTest {
        MockWebServer().use { source ->
            MockWebServer().use { destination ->
                source.enqueue(MockResponse().setResponseCode(302).setHeader("Location", destination.url("/elsewhere")))
                val client = HomeAssistantClient()
                val address = HomeAssistantEndpoint.parse(source.url("/").toString())
                assertEquals(HomeSceneProblem.RESPONSE, problem { client.scenes(address, token) })
                assertEquals(0, destination.requestCount)
                assertEquals(HomeSceneProblem.ADDRESS, problem { HomeAssistantEndpoint.parse("http://example.org") })
                assertEquals(HomeSceneProblem.ADDRESS, problem { HomeAssistantEndpoint.parse("https://user@example.org") })
            }
        }
    }

    @Test
    fun interruptionLeavesAReceiptThatRequiresReviewAfterReopening() = runTest {
        val file = File(folder.root, "connection.enc")
        var sends = 0
        val gateway = object : HomeSceneGateway {
            override suspend fun scenes(endpoint: HomeAssistantEndpoint, bearer: String) = listOf(scene)
            override suspend fun activate(endpoint: HomeAssistantEndpoint, bearer: String, sceneId: String): HomeSceneDelivery {
                sends++
                throw CancellationException("Fixture stopped during the call")
            }
        }
        val connector = HomeAssistantScenes(file, gateway, cipher)
        connector.save(null, "https://example.org", token, true)
        val approval = connector.offer(connector.list(), scene)
        assertTrue(runCatching { connector.activate(approval) }.exceptionOrNull() is CancellationException)
        val reopened = HomeAssistantScenes(file, gateway, cipher)
        assertEquals(HomeSceneDelivery.UNKNOWN, reopened.connection()?.receipt?.delivery)
        assertEquals(HomeSceneDelivery.UNKNOWN, reopened.activate(approval).delivery)
        assertEquals(HomeSceneProblem.REVIEW_PENDING, problem { reopened.offer(reopened.list(), scene) })
        assertEquals(1, sends)
    }

    private inline fun problem(block: () -> Any?): HomeSceneProblem? =
        (runCatching { block() }.exceptionOrNull() as? HomeSceneException)?.problem

    private val states = """
        [
          {"entity_id":"sensor.unrelated","state":"hidden","attributes":{"friendly_name":"Ignored"}},
          {"entity_id":"scene.reading_room","state":"unknown","attributes":{"friendly_name":"Reading room"}},
          {"entity_id":"scene.bedtime","state":"unavailable","attributes":{"friendly_name":"Bedtime"}}
        ]
    """.trimIndent()
}
