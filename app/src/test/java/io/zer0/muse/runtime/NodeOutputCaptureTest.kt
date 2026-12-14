package io.zer0.muse.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NodeOutputCaptureTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun bothStreamsKeepBoundedPreviewsAndCompleteFiles() = runBlocking {
        val text = "start" + "x".repeat(500_000) + "end"
        val process = Fixture(text.byteInputStream(), text.byteInputStream())
        val result = MuseRuntime.collectNodeOutput(temporary.root, process, 5_000, null)
        assertNull(result.captureError)
        assertTrue(result.stdout.length < text.length && result.stderr.length < text.length)
        assertEquals(text, result.stdoutFile?.readText())
        assertEquals(text, result.stderrFile?.readText())
    }

    @Test
    fun streamErrorsAreVisibleEvenWhenTheProcessSucceeds() = runBlocking {
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("fixture failure")
        }
        val result = MuseRuntime.collectNodeOutput(temporary.root, Fixture(broken), 5_000, null)
        assertEquals("fixture failure", result.captureError)
    }

    @Test
    fun cancellationStopsTheWaitingProcess() = runBlocking {
        val process = Fixture("".byteInputStream(), blocked = true)
        val job = launch(Dispatchers.IO) {
            MuseRuntime.collectNodeOutput(temporary.root, process, 60_000, null)
        }
        try {
            assertTrue(process.waiting.await(5, TimeUnit.SECONDS))
        } finally {
            job.cancelAndJoin()
        }
        assertFalse(process.isAlive)
    }

    private class Fixture(
        private val stdout: InputStream,
        private val stderr: InputStream = "".byteInputStream(),
        private val blocked: Boolean = false,
    ) : Process() {
        val waiting = CountDownLatch(1)
        private val finished = CountDownLatch(if (blocked) 1 else 0)
        override fun getInputStream() = stdout
        override fun getErrorStream() = stderr
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun exitValue(): Int = 0
        override fun isAlive() = finished.count > 0
        override fun destroy() = finished.countDown()
        override fun destroyForcibly(): Process = apply { destroy() }
        override fun waitFor(): Int {
            finished.await()
            return exitValue()
        }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            waiting.countDown()
            return finished.await(timeout, unit)
        }
    }
}
