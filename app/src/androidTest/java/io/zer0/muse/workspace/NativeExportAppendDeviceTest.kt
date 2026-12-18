package io.zer0.muse.workspace

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.FutureTask

@RunWith(AndroidJUnit4::class)
class NativeExportAppendDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun nativeAppendPreservesFlagsAndConcurrentBytesOnTheBorrowedHandle() {
        assertTrue(NativeExportAppend.available)
        val file = File.createTempFile("export-append-", ".tmp", context.cacheDir)
        try {
            val handle = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
            handle.use {
                val fd = it.fileDescriptor
                assertFalse(NativeExportAppend.check(it, enable = false))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0) or OsConstants.O_NONBLOCK
                    Os.fcntlInt(fd, OsConstants.F_SETFL, flags)
                    assertTrue(NativeExportAppend.check(it, enable = true))
                    assertEquals(flags or OsConstants.O_APPEND, Os.fcntlInt(fd, OsConstants.F_GETFL, 0))
                }
                assertTrue(NativeExportAppend.check(it, enable = true))
                assertTrue(NativeExportAppend.check(it, enable = false))
                assertEquals(0L, Os.fstat(fd).st_size)
                val other = FutureTask { file.appendText("external") }
                Thread(other).start()
                other.get()
                assertEquals(4, Os.write(fd, "ours".toByteArray(), 0, 4))
                assertEquals("externalours", file.readText())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
                    Os.fcntlInt(fd, OsConstants.F_SETFL, flags and OsConstants.O_APPEND.inv())
                    assertFalse(NativeExportAppend.check(it, enable = false))
                }
            }
            assertFalse(NativeExportAppend.check(handle, enable = true))
        } finally {
            check(file.delete())
        }
    }

    @Test
    fun nativeAppendRejectsReadOnlyAndNonFileDescriptors() {
        assertTrue(NativeExportAppend.available)
        val file = File.createTempFile("export-read-", ".tmp", context.cacheDir)
        try {
            file.writeText("unchanged")
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                assertFalse(NativeExportAppend.check(it, enable = true))
                assertEquals(9L, Os.fstat(it.fileDescriptor).st_size)
            }
            assertEquals("unchanged", file.readText())
            val pair = ParcelFileDescriptor.createSocketPair()
            pair[0].use { left ->
                pair[1].use { right ->
                    assertFalse(NativeExportAppend.check(left, enable = true))
                    assertFalse(NativeExportAppend.check(right, enable = false))
                }
            }
        } finally {
            check(file.delete())
        }
    }
}
