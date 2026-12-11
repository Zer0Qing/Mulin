package io.zer0.muse.ui.media

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.MediaGenDao
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.data.media.StudioImageRequest
import io.zer0.muse.ui.theme.MuseTheme
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class MediaStudioRetryDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun twoRetryClicksProduceOneRequestAndKeepTheOriginalTaskNumber() {
        val koin = GlobalContext.get()
        val settings = koin.get<SettingsRepository>()
        val dao = koin.get<MediaGenDao>()
        val manager = koin.get<MediaGenerationManager>()
        val storage = koin.get<MediaAssetStorage>()
        val id = UUID.randomUUID().toString()
        val providerId = "retry-$id"
        val model = Model("gpt-image-1", providerId = providerId, outputModalities = setOf("image"))
        val request = StudioImageRequest("Retry fixture", providerId, model.id)
        val time = System.currentTimeMillis()
        val task = MediaGenTaskEntity(
            id = id, kind = MediaGenTaskEntity.KIND_IMAGE, status = MediaGenTaskEntity.STATUS_FAILED,
            prompt = request.prompt, providerId = providerId, modelId = model.id, errorMessage = "Fixture failed",
            paramsJson = AppJson.encodeToString(StudioImageRequest.serializer(), request), createdAt = time, updatedAt = time,
        )
        try {
            RetryImageServer().use { server ->
                runBlocking {
                    settings.upsertProvider(ProviderConfig(
                        id = providerId, displayName = "Retry fixture", type = ProviderType.OPENAI,
                        apiKey = "fixture", baseUrl = server.baseUrl, models = listOf(model),
                    ))
                    dao.upsertTask(task)
                }
                compose.setContent {
                    val tasksForTest = remember { manager.observeTasks().map { all -> all.filter { it.providerId == providerId } } }
                    val tasks by tasksForTest.collectAsStateWithLifecycle(initialValue = emptyList())
                    MuseTheme {
                        MediaStudioGalleryTab(
                            tasks = tasks, assets = emptyList(), storage = storage, manager = manager,
                            scope = rememberCoroutineScope(), onGoCreateImage = {}, onGoCreateVideo = {},
                            onReuseImageParams = {}, onUseImageForVideo = {},
                        )
                    }
                }
                val retry = compose.activity.getString(R.string.media_studio_task_retry)
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(retry)).fetchSemanticsNodes().size == 1 }
                val click = requireNotNull(compose.onNodeWithText(retry).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                compose.runOnIdle {
                    click()
                    click()
                }
                compose.waitUntil(12_000) { server.requests.get() >= 1 }
                assertEquals(listOf(id), runBlocking { dao.observeAllTasks().first().filter { it.providerId == providerId }.map { it.id } })
                assertEquals(MediaGenTaskEntity.STATUS_RUNNING, runBlocking { dao.getTaskById(id)?.status })
                server.allowResponse()
                compose.waitUntil(12_000) { runBlocking { dao.getTaskById(id)?.status } == MediaGenTaskEntity.STATUS_SUCCEEDED }
                assertEquals(listOf(id), runBlocking { dao.observeAllTasks().first().filter { it.providerId == providerId }.map { it.id } })
                assertEquals(id, runBlocking { dao.getTaskWithAssets(id)?.assets?.singleOrNull()?.taskId })
                assertEquals(1, server.requests.get())
            }
        } finally {
            runBlocking {
                dao.getTaskWithAssets(id)?.assets.orEmpty().forEach {
                    dao.deleteAsset(it.id, it.localPath, it.thumbnailPath, it.createdAt)
                    File(it.localPath).delete()
                }
                dao.deleteTask(id)
                settings.deleteProvider(providerId)
            }
        }
    }

    private class RetryImageServer : Closeable {
        private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        private val listener = Executors.newSingleThreadExecutor()
        private val release = CountDownLatch(1)
        val baseUrl = "http://127.0.0.1:${server.localPort}/v1"
        val requests = AtomicInteger()

        init {
            listener.submit {
                server.accept().use { connection ->
                    connection.soTimeout = 5_000
                    readRequest(connection.getInputStream().buffered().let(::DataInputStream))
                    requests.incrementAndGet()
                    check(release.await(14, TimeUnit.SECONDS))
                    val image = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
                    val bytes = """{"data":[{"b64_json":"$image"}]}""".toByteArray()
                    connection.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(bytes)
                        flush()
                    }
                }
            }
        }

        @Suppress("DEPRECATION")
        private fun readRequest(input: DataInputStream) {
            check(input.readLine()?.startsWith("POST /v1/images/generations ") == true)
            val length = generateSequence(input::readLine).takeWhile(String::isNotEmpty).single {
                it.substringBefore(':').equals("Content-Length", ignoreCase = true)
            }.substringAfter(':').trim().toInt()
            input.readFully(ByteArray(length))
        }

        fun allowResponse() { release.countDown() }

        override fun close() {
            release.countDown()
            server.close()
            listener.shutdownNow()
        }
    }
}
