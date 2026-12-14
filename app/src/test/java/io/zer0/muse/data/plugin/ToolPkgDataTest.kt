package io.zer0.muse.data.plugin

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.CharacterCodingException
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class ToolPkgDataTest {
    @Test fun rawCompressionInteroperatesWithStreamsAndPreservesUtf8() {
        val text = "一聆 🧪\u0000 café\n".repeat(1200)
        val original = text.encodeToByteArray()
        assertEquals(text, run("inflate", raw(original)))
        assertEquals("", run("inflate", ""))
        assertEquals("", run("inflate", raw(byteArrayOf())))
        val compressed = Base64.getDecoder().decode(run("deflate", encode(original)))
        val inflater = Inflater(true)
        try {
            InflaterInputStream(compressed.inputStream(), inflater).use { assertArrayEquals(original, it.readBytes()) }
        } finally {
            inflater.end()
        }
    }

    @Test fun limitsAndMalformedInputsFailBeforeAResult() {
        val max = ToolPkgData.MAX_BYTES
        val maximum = raw(ByteArray(max) { 'a'.code.toByte() })
        assertEquals(max, run("inflate", maximum).length)
        assertThrows(IllegalArgumentException::class.java) { run("inflate", raw(ByteArray(max + 1))) }
        assertThrows(IllegalArgumentException::class.java) { run("deflate", encode(ByteArray(max + 1))) }
        assertThrows(IllegalArgumentException::class.java) { run("inflate", "AB==") }
        assertThrows(CharacterCodingException::class.java) { run("inflate", raw(byteArrayOf(0xc3.toByte(), 0x28))) }
        val bytes = Base64.getDecoder().decode(raw("abc".encodeToByteArray()))
        assertThrows(IllegalArgumentException::class.java) { run("inflate", encode(bytes + 0.toByte())) }
        assertThrows(IllegalArgumentException::class.java) { run("inflate", encode(bytes.copyOf(bytes.size - 1))) }
        assertThrows(IllegalArgumentException::class.java) { run("md5", "一".repeat(max / 3 + 1)) }
    }

    @Test fun cancellationStopsInflatingInProgress() {
        var checks = 0
        assertThrows(CancellationException::class.java) {
            run("inflate", raw(ByteArray(512 * 1024))) {
                if (++checks == 5) throw CancellationException("Fixture cancelled")
            }
        }
        assertEquals(5, checks)
    }

    @Test fun legacyCryptoVectorsAndErrorsAreExplicit() {
        assertEquals("5d41402abc4b2a76b9719d911017c592", run("md5", "hello"))
        assertEquals("7eca689f0d3389d9dea66ae112e5cfd7", run("md5", "你好"))
        val key = "0011223344556677"
        val text = "树 🌱"
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.encodeToByteArray(), "AES"))
        assertEquals(text, run("legacyDecrypt", encode(cipher.doFinal(text.encodeToByteArray())), key))
        assertThrows(IllegalArgumentException::class.java) { run("legacyDecrypt", "AA==", key) }
        assertThrows(IllegalArgumentException::class.java) { run("legacyDecrypt", encode(ByteArray(16)), "short") }
        val rawCipher = Cipher.getInstance("AES/ECB/NoPadding")
        rawCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.encodeToByteArray(), "AES"))
        assertThrows(BadPaddingException::class.java) { run("legacyDecrypt", encode(rawCipher.doFinal(ByteArray(16))), key) }
    }

    private fun run(op: String, data: String, key: String? = null, active: () -> Unit = {}): String = requireNotNull(
        ToolPkgData.run(
            buildJsonObject {
                put("op", op)
                put("data", data)
                put("key", key)
            },
            active,
        ).string("value"),
    )

    private fun encode(data: ByteArray): String = Base64.getEncoder().encodeToString(data)

    private fun raw(data: ByteArray): String {
        val buffer = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.BEST_SPEED, true)
        try {
            DeflaterOutputStream(buffer, deflater).use { it.write(data) }
        } finally {
            deflater.end()
        }
        return encode(buffer.toByteArray())
    }
}
