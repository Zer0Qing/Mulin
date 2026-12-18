package io.zer0.muse.automation.home

import io.zer0.common.AppJson
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal enum class HomeSceneProblem {
    ADDRESS,
    TOKEN,
    AUTHENTICATION,
    FORBIDDEN,
    CONNECTION,
    RESPONSE,
    CHANGED,
    REVIEW_PENDING,
    STORAGE,
}

internal class HomeSceneException(val problem: HomeSceneProblem) : IllegalStateException(problem.name)

internal data class HomeScene(val id: String, val title: String, val available: Boolean) {
    companion object {
        val idPattern = Regex("^scene\\.[a-z0-9_]{1,200}$")
    }
}

@Serializable
internal enum class HomeSceneDelivery { IN_PROGRESS, ACCEPTED, DENIED, UNKNOWN, RESOLVED }

internal class HomeAssistantEndpoint private constructor(val url: HttpUrl) {
    val cleartext: Boolean get() = !url.isHttps

    fun api(vararg path: String): HttpUrl = url.newBuilder().apply {
        addPathSegment("api")
        path.forEach(::addPathSegment)
    }.build()

    companion object {
        fun parse(raw: String): HomeAssistantEndpoint {
            val value = raw.trim().takeIf { it.length in 1..2_048 && it.none(Char::isWhitespace) }?.toHttpUrlOrNull()
                ?: throw HomeSceneException(HomeSceneProblem.ADDRESS)
            if (value.encodedUsername.isNotEmpty() || value.encodedPassword.isNotEmpty() ||
                value.query != null || value.fragment != null ||
                !value.isHttps && !isLocalHostSyntax(value.host)
            ) {
                throw HomeSceneException(HomeSceneProblem.ADDRESS)
            }
            val origin = value.newBuilder().encodedPath(value.encodedPath.trimEnd('/') + "/").build()
            return HomeAssistantEndpoint(origin)
        }

        private fun isLocalHostSyntax(host: String): Boolean {
            if (host == "localhost" || host.endsWith(".local")) return true
            if (!host.contains(':') && host.any { !it.isDigit() && it != '.' }) return false
            val address = try {
                InetAddress.getByName(host)
            } catch (_: UnknownHostException) {
                return false
            }
            return isLanAddress(address)
        }
    }
}

private fun isLanAddress(address: InetAddress): Boolean =
    address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress ||
        address.address.let { it.size == 16 && it[0].toInt() and 0xfe == 0xfc }

internal interface HomeSceneGateway {
    suspend fun scenes(endpoint: HomeAssistantEndpoint, bearer: String): List<HomeScene>
    suspend fun activate(endpoint: HomeAssistantEndpoint, bearer: String, sceneId: String): HomeSceneDelivery
}

internal class HomeAssistantClient : HomeSceneGateway {
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
    private val local = client.newBuilder().dns { hostname ->
        Dns.SYSTEM.lookup(hostname).filter(::isLanAddress).ifEmpty {
            throw UnknownHostException("The address resolved outside the local network")
        }
    }.build()

    override suspend fun scenes(endpoint: HomeAssistantEndpoint, bearer: String): List<HomeScene> {
        val request = request(endpoint.api("states"), bearer).get().build()
        return try {
            execute(endpoint, request) { response ->
                when {
                    response.code == 401 -> throw HomeSceneException(HomeSceneProblem.AUTHENTICATION)
                    response.code == 403 -> throw HomeSceneException(HomeSceneProblem.FORBIDDEN)
                    !response.isSuccessful -> throw HomeSceneException(HomeSceneProblem.RESPONSE)
                }
                val source = response.body.source()
                if (source.request(MAX_RESPONSE_BYTES + 1L)) throw HomeSceneException(HomeSceneProblem.RESPONSE)
                AppJson.decodeFromString(ListSerializer(Entity.serializer()), source.readUtf8())
                    .asSequence()
                    .filter { HomeScene.idPattern.matches(it.id) }
                    .map { entity ->
                        val title = entity.attributes.friendlyName.orEmpty()
                            .filterNot(Char::isISOControl).trim().take(160).ifBlank { entity.id }
                        HomeScene(entity.id, title, !entity.state.equals("unavailable", ignoreCase = true))
                    }
                    .distinctBy(HomeScene::id)
                    .sortedBy { it.title.lowercase() }
                    .toList()
            }
        } catch (_: IOException) {
            throw HomeSceneException(HomeSceneProblem.CONNECTION)
        } catch (_: SerializationException) {
            throw HomeSceneException(HomeSceneProblem.RESPONSE)
        }
    }

    override suspend fun activate(endpoint: HomeAssistantEndpoint, bearer: String, sceneId: String): HomeSceneDelivery {
        require(HomeScene.idPattern.matches(sceneId))
        val encoded = AppJson.encodeToString(Activation.serializer(), Activation(sceneId))
        val body = object : RequestBody() {
            override fun contentType() = JSON
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(encoded)
            }
        }
        return try {
            execute(endpoint, request(endpoint.api("services", "scene", "turn_on"), bearer).post(body).build()) {
                when {
                    it.isSuccessful -> HomeSceneDelivery.ACCEPTED
                    it.code == 401 || it.code == 403 -> HomeSceneDelivery.DENIED
                    else -> HomeSceneDelivery.UNKNOWN
                }
            }
        } catch (_: IOException) {
            HomeSceneDelivery.UNKNOWN
        }
    }

    private fun request(url: HttpUrl, bearer: String): Request.Builder = Request.Builder().url(url)
        .header("Authorization", "Bearer $bearer").header("Accept", "application/json")

    private suspend fun <T> execute(endpoint: HomeAssistantEndpoint, request: Request, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = (if (endpoint.cleartext) local else client).newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use(read) }
                    if (continuation.isActive) result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
                }
            })
        }

    @Serializable
    private data class Entity(
        @SerialName("entity_id") val id: String,
        val state: String = "",
        val attributes: Attributes = Attributes(),
    )

    @Serializable
    private data class Attributes(@SerialName("friendly_name") val friendlyName: String? = null)

    @Serializable
    private data class Activation(@SerialName("entity_id") val id: String)

    private companion object {
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
