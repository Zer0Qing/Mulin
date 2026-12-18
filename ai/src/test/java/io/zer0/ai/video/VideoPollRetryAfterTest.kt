package io.zer0.ai.video

import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * 视频任务查询的退避边界测试(合成响应与合成时钟,不联网)。
 *
 * 覆盖:
 *  - 真实 HTTP 错误响应里的 Retry-After 读取与异常值处理
 *  - 轮询在退避窗口内不抢跑、超过截止时间不发起查询、不重新提交
 *  - 退避等待期间的取消
 */
class VideoPollRetryAfterTest {

    private val generic = GenericOpenAiVideoProvider(OkHttpClient())

    @Before
    fun disableAndroidLogging() {
        Logger.enabled = false
    }

    @After
    fun restoreLogging() {
        Logger.enabled = true
    }

    @Test
    fun `retry after header is read only for retryable http errors`() {
        assertEquals(120_000L, videoPollRetryAfterMs(429, "120"))
        assertEquals(3_000L, videoPollRetryAfterMs(503, " 3 "))
        assertEquals(7_000L, videoPollRetryAfterMs(502, "7"))
        assertEquals(0L, videoPollRetryAfterMs(429, "0"))
        assertNull(videoPollRetryAfterMs(400, "120"))
        assertNull(videoPollRetryAfterMs(404, "120"))
        assertNull(videoPollRetryAfterMs(429, null))
        assertNull(videoPollRetryAfterMs(429, ""))
        assertNull(videoPollRetryAfterMs(429, "abc"))
        assertNull(videoPollRetryAfterMs(429, "-5"))
        assertNull(videoPollRetryAfterMs(429, "1.5"))
        val saturated = videoPollRetryAfterMs(429, "99999999999999999999")
        assertEquals(Int.MAX_VALUE.toLong() * 1_000L, requireNotNull(saturated))
        val futureHeader = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)
            .plusSeconds(90)
            .format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        val futureDate = videoPollRetryAfterMs(429, futureHeader)
        assertTrue(futureDate != null && futureDate in 60_000L..120_000L)
    }

    @Test
    fun `backoff takes the larger of local exponential and server wait`() {
        assertEquals(5_000L, VideoGenerationService.errorBackoffMs(1, null))
        assertEquals(10_000L, VideoGenerationService.errorBackoffMs(2, null))
        assertEquals(20_000L, VideoGenerationService.errorBackoffMs(3, null))
        assertEquals(40_000L, VideoGenerationService.errorBackoffMs(4, null))
        assertEquals(60_000L, VideoGenerationService.errorBackoffMs(9, null))
        assertEquals(60_000L, VideoGenerationService.errorBackoffMs(1, 60_000L))
        assertEquals(12_000L, VideoGenerationService.errorBackoffMs(1, 12_000L))
        assertEquals(5_000L, VideoGenerationService.errorBackoffMs(1, 1_000L))
        assertEquals(5_000L, VideoGenerationService.errorBackoffMs(1, 0L))
        assertEquals(5_000L, VideoGenerationService.errorBackoffMs(1, -9_000L))
        assertEquals(24L * 60 * 60 * 1000, VideoGenerationService.errorBackoffMs(1, Long.MAX_VALUE))
    }

    @Test
    fun `providers surface retry after from real http error responses`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            val request = VideoGenRequest(prompt = "p", model = "m", apiKey = "k", baseUrl = baseUrl)
            val providers = listOf(
                GenericOpenAiVideoProvider(OkHttpClient()) to """{"status":"pending"}""",
                AgnesVideoProvider(OkHttpClient()) to """{"status":"pending"}""",
                KlingVideoProvider(OkHttpClient()) to """{"code":"0","data":{"task_status":"processing"}}""",
            )
            val expected = listOf(3_000L, null, 9_000L, null)
            providers.forEach { (provider, pendingBody) ->
                server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "3").setBody("slow down"))
                server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "soon").setBody("bad header"))
                server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "9").setBody("busy"))
                server.enqueue(MockResponse().setResponseCode(200).setBody(pendingBody))
                provider.restorePollContext("t1", request)
                expected.forEach { wait ->
                    val result = provider.poll("t1")
                    assertEquals(provider.providerId, PollStatus.PENDING, result.status)
                    assertEquals(provider.providerId, wait, result.retryAfterMs)
                }
            }
        }
    }

    @Test
    fun `polling waits for server retry after and never resubmits`() = runBlocking {
        val clock = AtomicLong(0L)
        val pollTimes = mutableListOf<Long>()
        var submissions = 0
        val provider = FakeVideoProvider(
            providerId = "retry",
            submitImpl = {
                submissions++
                VideoSubmitResult(taskId = "t1")
            },
            pollImpl = {
                pollTimes += clock.get()
                if (pollTimes.size == 1) {
                    VideoPollResult(PollStatus.PENDING, errorMessage = "HTTP 429", retryAfterMs = 12_000L)
                } else {
                    VideoPollResult(PollStatus.SUCCESS, videoUrl = "https://example.com/ok.mp4")
                }
            },
        )
        val service = clockService(provider, clock)
        val result = service.generateVideo(config("retry"), request(), timeoutMs = 10L * 60 * 1000)

        assertEquals("https://example.com/ok.mp4", result.getOrThrow())
        assertEquals(1, submissions)
        assertEquals(listOf(0L, 15_000L), pollTimes)
    }

    @Test
    fun `server wait beyond deadline ends as timeout without polling again`() = runBlocking {
        val clock = AtomicLong(0L)
        val pollTimes = mutableListOf<Long>()
        var submissions = 0
        val provider = FakeVideoProvider(
            providerId = "retry",
            submitImpl = {
                submissions++
                VideoSubmitResult(taskId = "t1")
            },
            pollImpl = {
                pollTimes += clock.get()
                VideoPollResult(PollStatus.PENDING, errorMessage = "HTTP 429", retryAfterMs = 120_000L)
            },
        )
        val service = clockService(provider, clock)
        val result = service.generateVideo(config("retry"), request(), timeoutMs = 30_000L)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("任务超时") == true)
        assertEquals(1, submissions)
        assertEquals(listOf(0L), pollTimes)
        assertTrue(clock.get() >= 30_000L)
    }

    @Test
    fun `abnormal retry values fall back to local backoff or saturate`() = runBlocking {
        val clock = AtomicLong(0L)
        val pollTimes = mutableListOf<Long>()
        val provider = FakeVideoProvider(
            providerId = "retry",
            submitImpl = { VideoSubmitResult(taskId = "t1") },
            pollImpl = {
                pollTimes += clock.get()
                when (pollTimes.size) {
                    1 -> VideoPollResult(PollStatus.PENDING, errorMessage = "bad wait", retryAfterMs = -5_000L)
                    2 -> VideoPollResult(PollStatus.PENDING, errorMessage = "huge wait", retryAfterMs = Long.MAX_VALUE)
                    else -> VideoPollResult(PollStatus.SUCCESS, videoUrl = "https://example.com/late.mp4")
                }
            },
        )
        val service = clockService(provider, clock)
        val result = service.generateVideo(config("retry"), request(), timeoutMs = 120_000L)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("任务超时") == true)
        // 第一次错误后按本地退避 5s 再查;第二次的超大等待饱和后跨过截止时间,不再查询
        assertEquals(listOf(0L, 5_000L), pollTimes)
        assertTrue(clock.get() >= 120_000L)
    }

    @Test
    fun `pending without error ignores retry after and keeps normal cadence`() = runBlocking {
        val clock = AtomicLong(0L)
        val pollTimes = mutableListOf<Long>()
        val provider = FakeVideoProvider(
            providerId = "retry",
            submitImpl = { VideoSubmitResult(taskId = "t1") },
            pollImpl = {
                pollTimes += clock.get()
                if (pollTimes.size == 1) {
                    VideoPollResult(PollStatus.PENDING, retryAfterMs = 60_000L)
                } else {
                    VideoPollResult(PollStatus.SUCCESS, videoUrl = "https://example.com/ok.mp4")
                }
            },
        )
        val service = clockService(provider, clock)
        val result = service.generateVideo(config("retry"), request(), timeoutMs = 10L * 60 * 1000)

        assertEquals("https://example.com/ok.mp4", result.getOrThrow())
        assertEquals(listOf(0L, 5_000L), pollTimes)
    }

    @Test
    fun `cancel during backoff wait stops polling`() = runBlocking {
        val clock = AtomicLong(0L)
        val enteredSleep = CompletableDeferred<Unit>()
        val sleepGate = CompletableDeferred<Unit>()
        var polls = 0
        var submissions = 0
        val provider = FakeVideoProvider(
            providerId = "retry",
            submitImpl = {
                submissions++
                VideoSubmitResult(taskId = "t1")
            },
            pollImpl = {
                polls++
                VideoPollResult(PollStatus.PENDING, errorMessage = "HTTP 429", retryAfterMs = 30_000L)
            },
        )
        val registry = VideoProviderRegistry(generic).also { it.register(provider) }
        val service = VideoGenerationService(
            registry = registry,
            nowMs = { clock.get() },
            sleep = { ms ->
                clock.addAndGet(ms)
                enteredSleep.complete(Unit)
                sleepGate.await()
            },
        )
        val deferred = async { service.generateVideo(config("retry"), request(), timeoutMs = 10L * 60 * 1000) }
        enteredSleep.await()
        service.cancel("t1")
        sleepGate.complete(Unit)
        val thrown = runCatching { deferred.await() }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
        assertEquals(1, polls)
        assertEquals(1, submissions)
    }

    @Test
    fun `coroutine cancel during backoff wait propagates without polling again`() = runBlocking {
        val clock = AtomicLong(0L)
        val enteredSleep = CompletableDeferred<Unit>()
        val sleepGate = CompletableDeferred<Unit>()
        var polls = 0
        val provider = FakeVideoProvider(
            providerId = "retry",
            submitImpl = { VideoSubmitResult(taskId = "t1") },
            pollImpl = {
                polls++
                VideoPollResult(PollStatus.PENDING, errorMessage = "HTTP 429", retryAfterMs = 30_000L)
            },
        )
        val registry = VideoProviderRegistry(generic).also { it.register(provider) }
        val service = VideoGenerationService(
            registry = registry,
            nowMs = { clock.get() },
            sleep = { ms ->
                clock.addAndGet(ms)
                enteredSleep.complete(Unit)
                sleepGate.await()
            },
        )
        val deferred = async { service.generateVideo(config("retry"), request(), timeoutMs = 10L * 60 * 1000) }
        enteredSleep.await()
        deferred.cancel()
        val thrown = runCatching { deferred.await() }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
        assertEquals(1, polls)
    }

    private fun clockService(provider: VideoProvider, clock: AtomicLong): VideoGenerationService {
        val registry = VideoProviderRegistry(generic)
        registry.register(provider)
        return VideoGenerationService(
            registry = registry,
            nowMs = { clock.get() },
            sleep = { ms -> clock.addAndGet(ms) },
        )
    }

    private fun config(specId: String): ProviderConfig = ProviderConfig(
        id = "p",
        displayName = "p",
        type = ProviderType.OPENAI,
        baseUrl = "https://example.com",
        apiKey = "k",
        specId = specId,
    )

    private fun request(): VideoGenRequest = VideoGenRequest(prompt = "test", model = "m")

    private class FakeVideoProvider(
        override val providerId: String,
        private val submitImpl: suspend (VideoGenRequest) -> VideoSubmitResult,
        private val pollImpl: suspend (String) -> VideoPollResult,
    ) : VideoProvider {
        override val supportsImageToVideo: Boolean = false
        override val supportsMultiFrameToVideo: Boolean = false
        override suspend fun submit(request: VideoGenRequest): VideoSubmitResult = submitImpl(request)
        override suspend fun poll(taskId: String): VideoPollResult = pollImpl(taskId)
    }
}
