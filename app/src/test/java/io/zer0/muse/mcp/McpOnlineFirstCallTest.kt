package io.zer0.muse.mcp

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttp
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class McpOnlineFirstCallTest {
    @Test
    fun curatedAnonymousServerReadsTwoPublicRepositoryIndexes() = runBlocking {
        assumeTrue(System.getenv("MUSE_MCP_ONLINE_SMOKE") == "1")
        OkHttp.initialize(ApplicationProvider.getApplicationContext())
        val config = McpMarketDirectory.featured.single { it.serverName == "com.deepwiki/mcp" }
            .toConfig().copy(autoReconnect = false, requestTimeoutMs = 20_000)
        val http = OkHttpClient.Builder().apply {
            System.getenv("HTTPS_PROXY")?.takeIf { it.isNotBlank() }?.let { raw ->
                val proxy = URI.create(raw)
                if (proxy.scheme == "http" && proxy.host != null && proxy.port > 0 && proxy.userInfo == null) {
                    proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.host, proxy.port)))
                }
            }
        }.build()
        McpClient(config, client = http).use { client ->
            client.start()
            val state = withTimeout(30_000) {
                client.state.first { it == McpConnectionState.CONNECTED || it == McpConnectionState.FAILED }
            }
            assertTrue("Public server did not connect: $state", state == McpConnectionState.CONNECTED)
            val name = "read_wiki_structure"
            assertTrue(client.listTools().any { it.name == name })
            for (repository in listOf("modelcontextprotocol/kotlin-sdk", "modelcontextprotocol/registry")) {
                val result = client.callTool(name, buildJsonObject { put("repoName", repository) })
                assertFalse("Public index call failed: $repository", result.isError)
                assertTrue("Empty public index: $repository", result.content.isNotEmpty() || result.structuredContent != null)
                println("MCP online protocol=${client.negotiatedProtocolVersion} tool=$name repo=$repository items=${result.content.size}")
            }
        }
    }
}
