package io.zer0.muse.workspace

import java.io.InputStream
import java.security.MessageDigest

/** 对照实际写出的字节核实目标，读取上限为预期长度加一个字节。 */
internal inline fun matchesWorkspaceOutput(
    input: InputStream,
    size: Long,
    digest: ByteArray,
    checkActive: () -> Unit = {},
): Boolean {
    val actual = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(8 * 1024)
    var remaining = size
    while (remaining > 0) {
        checkActive()
        val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
        if (count <= 0) return false
        actual.update(buffer, 0, count)
        remaining -= count
    }
    checkActive()
    return input.read() == -1 && MessageDigest.isEqual(actual.digest(), digest)
}

/** 交付版本复核的结果：区分一致、等长替换和长度变化，等长替换不能被当成同一版本。 */
internal enum class WorkspaceOutputComparison {
    MATCH,
    DIFFERENT_SAME_SIZE,
    DIFFERENT_SIZE,
}

/** 小写十六进制 SHA-256 摘要（64 位）的格式判定。 */
internal fun isWorkspaceSha256Hex(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

/**
 * 用已读出的字节对照交付时记录的摘要与大小。
 *
 * 长度不同先判为 [WorkspaceOutputComparison.DIFFERENT_SIZE]；长度一致时再比摘要，
 * 所以同名等长改写（A→B）会落到 [WorkspaceOutputComparison.DIFFERENT_SAME_SIZE]，不会被当成一致。
 */
internal fun compareWorkspaceOutput(
    bytes: ByteArray,
    expectedSize: Long,
    expectedSha256Hex: String,
): WorkspaceOutputComparison {
    if (bytes.size.toLong() != expectedSize) return WorkspaceOutputComparison.DIFFERENT_SIZE
    if (!isWorkspaceSha256Hex(expectedSha256Hex)) return WorkspaceOutputComparison.DIFFERENT_SAME_SIZE
    val expected = ByteArray(32) { index ->
        expectedSha256Hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
    val actual = MessageDigest.getInstance("SHA-256").digest(bytes)
    return if (MessageDigest.isEqual(actual, expected)) {
        WorkspaceOutputComparison.MATCH
    } else {
        WorkspaceOutputComparison.DIFFERENT_SAME_SIZE
    }
}
