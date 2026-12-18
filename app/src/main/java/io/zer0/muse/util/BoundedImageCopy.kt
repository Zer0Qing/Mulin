package io.zer0.muse.util

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

// 输入流可能没有长度，最多多读一个字节来区分刚好到上限和超限。
internal suspend fun InputStream.copyImageTo(output: OutputStream, limit: Int, failure: () -> String): Int {
    require(limit in 1 until Int.MAX_VALUE)
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    val context = currentCoroutineContext()
    while (true) {
        context.ensureActive()
        val count = read(buffer, 0, minOf(buffer.size, limit - total + 1))
        context.ensureActive()
        if (count < 0 && total > 0) return total
        if (count <= 0 || count > limit - total) throw IOException(failure())
        output.write(buffer, 0, count)
        total += count
    }
}
