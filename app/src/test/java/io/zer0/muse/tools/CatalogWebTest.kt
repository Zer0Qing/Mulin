package io.zer0.muse.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.web.WebSearchResult
import io.zer0.muse.web.WebSearchService
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.SocketTimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CatalogWebTest {
    // 文档示例网段，仅在内存拦截器构造响应，不查 DNS 或建立连接。
    private val address = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1)).hostAddress
    private val url = "https://$address/test"
    private val requests = mutableListOf<Request>()
    private var searches = 0

    private fun fake(reply: (Request) -> Response): SkillSearchToolsImpl {
        val client = OkHttpClient.Builder().addInterceptor {
            requests.add(it.request())
            reply(it.request())
        }.build()
        val service = object : WebSearchService {
            override val name = "fixture"
            override suspend fun search(query: String, maxResults: Int): List<WebSearchResult> {
                searches++
                return emptyList()
            }
        }
        return SkillSearchToolsImpl(ApplicationProvider.getApplicationContext<Context>(), client, service, null, null)
    }

    private fun reply(request: Request, status: Int, text: String = "", cache: String = "public"): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
            .header("Cache-Control", cache).header("Vary", "Accept")
            .body(text.toResponseBody("text/plain".toMediaType())).build()

    @Test
    fun malformedHeadersDoNotDispatch() = runBlocking {
        val impl = fake { reply(it, 200) }
        for (value in listOf("[]", "{", """{"X-Test":3}""", """{"X-Test":{}}""", """"{}"""")) {
            val args = mapOf("url" to url, "headers" to value)
            assertTrue(impl.execHttpPost(args).startsWith("Error: headers"))
            assertTrue(impl.execHttpGet(args).startsWith("Error: headers"))
            assertTrue(impl.execWebFetch(args).startsWith("Error: headers"))
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun failuresAndLoginWallsNeverBecomeSearchQueries() = runBlocking {
        for (code in listOf(-1, 200, 401, 402, 403, 404, 429, 503)) {
            val impl = fake {
                if (code < 0) throw SocketTimeoutException()
                reply(it, code, "sign in to continue " + "fixture ".repeat(10))
            }
            val result = impl.execWebFetch(mapOf("url" to url))
            assertTrue(result, "读取失败" in result)
            assertFalse(result.contains("已读网页正文"))
            assertFalse(result.contains("搜索摘要"))
            if (code >= 0) assertTrue(result, "HTTP $code" in result)
            impl.execHttpGet(mapOf("url" to url))
        }
        assertEquals(16, requests.size)
        assertEquals(0, searches)
    }

    @Test
    fun anonymousPublicNegotiationKeepsOriginalAddressAndFirstFailure() = runBlocking {
        val impl = fake {
            if (it.header("Accept") == "text/plain") reply(it, 200, "original body ".repeat(8)) else reply(it, 406)
        }
        val result = impl.execWebFetch(mapOf("url" to url))
        assertTrue(result, "HTTP 406" in result && "已读网页正文" in result && url in result)
        assertEquals(listOf(url, url), requests.map { it.url.toString() })
        assertEquals(0, searches)
    }

    @Test
    fun noFallbackForPrivateResourceCustomHeaderOrRetryAfter() = runBlocking {
        val impl = fake { reply(it, 406) }
        impl.execWebFetch(mapOf("url" to "$url?fixture=private"))
        impl.execWebFetch(mapOf("url" to url, "headers" to """{"X-Test":"fixture"}"""))
        fake { reply(it, 406, cache = "private") }.execWebFetch(mapOf("url" to url))
        fake { reply(it, 406).newBuilder().header("Retry-After", "20").build() }.execWebFetch(mapOf("url" to url))
        assertEquals(4, requests.size)
        assertEquals(0, searches)
    }

    @Test
    fun noSecondFallbackOrRedirectFromAlternateRepresentation() = runBlocking {
        val impl = fake {
            if (it.header("Accept") == "text/plain") {
                reply(it, 302).newBuilder().header("Location", "https://fixture.invalid/other").build()
            } else {
                reply(it, 406)
            }
        }
        val result = impl.execWebFetch(mapOf("url" to url))
        assertTrue(result, "HTTP 406" in result && "HTTP 302" in result)
        assertEquals(2, requests.size)
        assertEquals(0, searches)
    }
}
