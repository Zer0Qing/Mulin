package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

internal object ToolPkgData {
    const val MAX_BYTES = 1024 * 1024

    fun run(args: JsonObject, checkActive: () -> Unit): JsonObject {
        checkActive()
        val value = when (args.string("op")) {
            "inflate" -> inflate(decode(args.string("data")), checkActive).decodeToString(throwOnInvalidSequence = true)
            "deflate" -> encode(deflate(decode(args.string("data")), checkActive))
            "md5" -> MessageDigest.getInstance("MD5").digest(text(args, "data"))
                .joinToString("") { "%02x".format(it) }
            "legacyDecrypt" -> decrypt(decode(args.string("data")), text(args, "key"))
            else -> error("Unknown ToolPkg data operation")
        }
        checkActive()
        return buildJsonObject { put("value", value) }
    }

    fun decode(encoded: String?): ByteArray {
        val value = requireNotNull(encoded) { "Base64 input required" }
        require(value.length <= ((MAX_BYTES + 2) / 3) * 4) { "Binary input exceeds its limit" }
        val bytes = Base64.getDecoder().decode(value)
        require(bytes.size <= MAX_BYTES) { "Binary input exceeds its limit" }
        val canonical = encode(bytes)
        require(value == canonical || value == canonical.trimEnd('=')) { "Invalid Base64 encoding" }
        return bytes
    }

    fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun text(args: JsonObject, name: String): ByteArray {
        val value = requireNotNull(args.string(name)) { "Text input required" }
        require(value.length <= MAX_BYTES) { "Text input exceeds its limit" }
        return value.encodeToByteArray(throwOnInvalidSequence = true).also {
            require(it.size <= MAX_BYTES) { "Text input exceeds its limit" }
        }
    }

    private fun inflate(data: ByteArray, checkActive: () -> Unit): ByteArray {
        if (data.isEmpty()) return data
        val inflater = Inflater(true)
        try {
            inflater.setInput(data)
            val output = ByteArrayOutputStream()
            val block = ByteArray(DEFAULT_BUFFER_SIZE)
            while (!inflater.finished()) {
                checkActive()
                val count = inflater.inflate(block)
                require(count > 0 || inflater.finished()) { "Incomplete or unsupported raw DEFLATE stream" }
                require(count <= MAX_BYTES - output.size()) { "Inflated output exceeds its limit" }
                output.write(block, 0, count)
            }
            require(inflater.remaining == 0) { "Trailing data after raw DEFLATE stream" }
            return output.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private fun deflate(data: ByteArray, checkActive: () -> Unit): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            val output = ByteArrayOutputStream()
            val block = ByteArray(DEFAULT_BUFFER_SIZE)
            while (!deflater.finished()) {
                checkActive()
                val count = deflater.deflate(block)
                check(count > 0 || deflater.finished()) { "Raw DEFLATE did not finish" }
                require(count <= MAX_BYTES - output.size()) { "Compressed output exceeds its limit" }
                output.write(block, 0, count)
            }
            return output.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun decrypt(data: ByteArray, key: ByteArray): String {
        require(key.size in setOf(16, 24, 32)) { "Invalid legacy AES key size" }
        require(data.isNotEmpty() && data.size % 16 == 0) { "Invalid legacy AES ciphertext size" }
        // Historical ciphertext has no integrity tag. The provider must validate every padding byte.
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(data).decodeToString(throwOnInvalidSequence = true)
    }
}
