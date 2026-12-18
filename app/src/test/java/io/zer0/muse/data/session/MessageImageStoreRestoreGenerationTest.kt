package io.zer0.muse.data.session

import io.zer0.common.ProcessWriteGate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MessageImageStoreRestoreGenerationTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun repeatedSharedReferencesStillUseOneReadPerRestoreRevision() {
        val file = temp.newFile("owned.bin").apply { writeBytes(byteArrayOf(1, 2)) }
        val readCount = AtomicInteger()
        val store = MessageImageStore(temp.root) { source ->
            readCount.incrementAndGet()
            source.readBytes()
        }
        val uri = "file://${file.absolutePath}"

        assertEquals(listOf("AQI=", "AQI="), store.toBase64List(listOf(uri, uri)))
        assertEquals(listOf("AQI="), store.toBase64List(listOf(uri)))
        assertEquals(1, readCount.get())

        // 设置导入也经过恢复门控；没有图片写入时内容保持，共享引用仍然只在新代次读一次。
        check(ProcessWriteGate.begin())
        ProcessWriteGate.end()
        assertEquals(listOf("AQI=", "AQI="), store.toBase64List(listOf(uri, uri)))
        assertEquals(2, readCount.get())
    }

    @Test
    fun lateReadThatStartedBeforeRestoreCannotRefillTheCache() {
        val file = temp.newFile("owned.bin").apply { writeBytes(byteArrayOf(1)) }
        val firstRead = CountDownLatch(1)
        val finishFirstRead = CountDownLatch(1)
        val readCount = AtomicInteger()
        val store = MessageImageStore(temp.root) { source ->
            val bytes = source.readBytes()
            if (readCount.incrementAndGet() == 1) {
                firstRead.countDown()
                check(finishFirstRead.await(5, TimeUnit.SECONDS))
            }
            bytes
        }
        val executor = Executors.newSingleThreadExecutor()
        val uri = "file://${file.absolutePath}"
        try {
            val result = executor.submit<List<String>> { store.toBase64List(listOf(uri)) }
            check(firstRead.await(5, TimeUnit.SECONDS))
            replaceWithinRestore(file, byteArrayOf(2))
            finishFirstRead.countDown()
            assertEquals(listOf("Ag=="), result.get(5, TimeUnit.SECONDS))
            assertEquals(listOf("Ag=="), store.toBase64List(listOf(uri)))
            assertEquals(2, readCount.get())
        } finally {
            finishFirstRead.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun aReadOfIntermediateBytesDoesNotSurviveRollback() {
        val original = byteArrayOf(1, 2)
        val temporary = byteArrayOf(3, 4)
        val file = temp.newFile("owned.bin").apply { writeBytes(original) }
        val store = MessageImageStore(temp.root)
        val uri = "file://${file.absolutePath}"
        fun read(): ByteArray = Base64.getDecoder().decode(store.toBase64List(listOf(uri)).single())
        assertArrayEquals(original, read())

        check(ProcessWriteGate.begin())
        try {
            writeReplacement(file, temporary)
            assertArrayEquals(temporary, read())
            writeReplacement(file, original)
        } finally {
            ProcessWriteGate.end()
        }

        assertArrayEquals(original, read())
    }

    private fun replaceWithinRestore(file: File, bytes: ByteArray) {
        check(ProcessWriteGate.begin())
        try {
            writeReplacement(file, bytes)
        } finally {
            ProcessWriteGate.end()
        }
    }

    private fun writeReplacement(file: File, bytes: ByteArray) {
        io.zer0.muse.data.AtomicFileStore.writeBytes(file, bytes)
    }
}
