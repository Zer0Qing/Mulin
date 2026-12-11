package io.zer0.muse.ui.settings

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import io.zer0.muse.R
import io.zer0.muse.localmodel.LocalTextBackend
import io.zer0.muse.localmodel.LocalTextInferenceEvent
import io.zer0.muse.localmodel.LocalTextModelStatus
import io.zer0.muse.localmodel.LocalTextModelStore
import io.zer0.muse.localmodel.LocalTextTimings
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class LocalTextModelDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = LocalTextModelStore

    @SdkSuppress(minSdkVersion = 29)
    @Test
    fun cpuRetryUsesFailedRequestAndStoppingKeepsPartialOutputAndDraft() = withModelFixture { modelContext, _ ->
        val calls = mutableListOf<Pair<String, LocalTextBackend>>()
        var show by mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides modelContext) {
                MuseTheme {
                    if (show) {
                        LocalTextModelDialog(onDismiss = { show = false }, detectNnapi = { true }) { _, prompt, backend, _ ->
                            flow {
                                calls += prompt to backend
                                check(backend != LocalTextBackend.NNAPI) { "fixture NNAPI error" }
                                if (prompt == "Stop after output") {
                                    emit(LocalTextInferenceEvent.Delta("Partial reply"))
                                    awaitCancellation()
                                }
                                emit(LocalTextInferenceEvent.Finished("CPU reply", LocalTextTimings(12, 8, 3, 2, false)))
                            }
                        }
                    }
                }
            }
        }
        try {
            awaitText(label(R.string.local_text_nnapi))
            node(R.string.local_text_nnapi).performScrollTo().performClick()
            node(R.string.local_text_nnapi).assertIsSelected()
            val prompt = compose.onNode(hasSetTextAction()).performScrollTo()
            prompt.performTextInput("Original prompt")
            node(R.string.local_text_generate).performScrollTo().performClick()
            awaitText(label(R.string.local_text_nnapi_failed))
            prompt.performScrollTo().performTextReplacement("Edited draft")
            node(R.string.local_text_retry_cpu).performScrollTo().performClick()
            awaitText("CPU reply")
            compose.runOnIdle {
                assertEquals(listOf("Original prompt" to LocalTextBackend.NNAPI, "Original prompt" to LocalTextBackend.CPU), calls)
            }
            node(R.string.local_text_cpu).assertIsSelected()
            compose.onNode(hasSetTextAction() and hasText("Edited draft")).assertExists()

            prompt.performScrollTo().performTextReplacement("Stop after output")
            node(R.string.local_text_generate).performScrollTo().performClick()
            awaitText("Partial reply")
            node(R.string.local_text_nnapi).assertIsNotEnabled()
            node(R.string.local_text_stop).performScrollTo().performClick()
            awaitText(label(R.string.local_text_stopped))
            compose.onNodeWithText("Partial reply").assertExists()
            compose.onNode(hasSetTextAction() and hasText("Stop after output")).assertExists()
            node(R.string.local_text_generate).assertIsEnabled()
        } finally {
            compose.runOnIdle { show = false }
            node(R.string.local_text_title).assertDoesNotExist()
        }
    }

    @Test
    fun pauseAndFailedPartialCleanupKeepVerifiedFilesUsable() = withModelFixture { modelContext, directory ->
        runBlocking {
            store.refresh(modelContext)
            assertTrue(store.status.value is LocalTextModelStatus.Ready)
            val acquired = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val holder = launch(Dispatchers.Default) {
                store.withInstalledModel(modelContext) {
                    acquired.complete(Unit)
                    release.await()
                }
            }
            try {
                withTimeout(5_000) { acquired.await() }
                store.start(modelContext)
                assertEquals(LocalTextModelStatus.PreparingDownload, store.status.value)
                store.pause()
                withTimeout(5_000) { store.status.first { it is LocalTextModelStatus.Ready } }
            } finally {
                release.complete(Unit)
                holder.join()
            }

            val obstruction = File(directory, "tokenizer.json.part").apply { mkdir() }
            val child = File(obstruction, "blocked-removal").apply { writeText("fixture") }
            val failure = runCatching { store.remove(modelContext) }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertTrue(File(directory, "verified.json").isFile)
            assertTrue(store.status.value is LocalTextModelStatus.Ready)
            assertTrue(child.delete())
            assertTrue(obstruction.delete())
            store.remove(modelContext)
            assertEquals(LocalTextModelStatus.Missing(0), store.status.value)
            assertFalse(File(directory, "verified.json").exists())
        }
    }

    private fun withModelFixture(test: (Context, File) -> Unit) {
        val sandbox = Files.createTempDirectory(context.cacheDir.toPath(), "local-text-fixture-").toFile()
        val wrapper = object : ContextWrapper(compose.activity) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = sandbox
        }
        try {
            val directory = File(sandbox, "smollm2-135m").apply { mkdirs() }
            val model = File(directory, "model_quantized.onnx")
            val tokenizer = File(directory, "tokenizer.json")
            RandomAccessFile(model, "rw").use { it.setLength(137_147_981L) }
            RandomAccessFile(tokenizer, "rw").use { it.setLength(2_104_556L) }
            File(directory, "verified.json").writeText(
                """{"revision":"${store.REVISION}","timestamps":{"${model.name}":${model.lastModified()},"${tokenizer.name}":${tokenizer.lastModified()}}}""",
            )
            test(wrapper, directory)
        } finally {
            runBlocking { store.refresh(context) }
            sandbox.deleteRecursively()
        }
    }

    private fun awaitText(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun node(resource: Int) = compose.onNodeWithText(label(resource))

    private fun label(resource: Int) = context.getString(resource)
}
