package io.zer0.muse.data.plugin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

internal class ToolPkgImages : AutoCloseable {
    private data class Entry(val bitmap: Bitmap, val registered: Boolean)

    private val images = mutableMapOf<String, Entry>()
    private var pixels = 0
    private var registrationAttempts = 0
    private var registrationBytes = 0
    private var closed = false

    fun run(args: JsonObject, checkActive: () -> Unit, readPath: ((String) -> ByteArray)? = null): JsonObject = buildJsonObject {
        check(!closed) { "Image invocation ended" }
        checkActive()
        when (args.string("op")) {
            "read" -> put("id", decode(ToolPkgData.decode(args.string("data")), checkActive))
            "registerBase64" -> {
                val mime = args.string("mime")?.takeIf { it.length <= 32 }?.lowercase()
                require(mime == "image/png" || mime == "image/jpeg" || mime == "image/webp") { "Unsupported image MIME" }
                put(
                    "link",
                    register(mime, checkActive) {
                        try {
                            ToolPkgData.decode(args.string("data"))
                        } catch (_: IllegalArgumentException) {
                            error("Invalid or oversized Base64 image")
                        }
                    },
                )
            }
            "registerPath" -> {
                val path = requireNotNull(args.string("path")) { "Package image path required" }
                val read = requireNotNull(readPath) { "Package image access required" }
                put("link", register(null, checkActive) { read(path) })
            }
            "openRegistered" -> {
                val link = args.string("link")
                val id = link?.takeIf { it.length <= 128 }?.let { imageLink.matchEntire(it)?.groupValues?.get(1) }
                require(id != null && images[id]?.registered == true) { "Unknown or released image link" }
                put("id", id)
            }
            "create" -> put("id", create(args.integer("width"), args.integer("height"), checkActive))
            "size" -> image(args, "id").let {
                put("width", it.width)
                put("height", it.height)
            }
            "crop" -> put("id", crop(args, checkActive))
            "composite" -> {
                val target = image(args, "id")
                val source = image(args, "source")
                require(source !== target) { "Composite requires distinct images" }
                val x = args.coordinate("x")
                val y = args.coordinate("y")
                Canvas(target).drawBitmap(source, null, Rect(x, y, x + source.width, y + source.height), null)
                put("ok", true)
            }
            "export" -> put("data", encode(image(args, "id"), args.string("mime"), checkActive))
            "release" -> {
                images.remove(args.string("id"))?.bitmap?.let { bitmap ->
                    pixels -= bitmap.width * bitmap.height
                    bitmap.recycle()
                }
                put("ok", true)
            }
            else -> error("Unknown ToolPkg image operation")
        }
        checkActive()
    }

    private fun image(args: JsonObject, key: String): Bitmap =
        requireNotNull(images[args.string(key)]?.bitmap) { "Unknown or released image" }

    private fun JsonObject.integer(key: String): Int = requireNotNull(
        (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull,
    ) { "Expected an integer image argument" }

    private fun JsonObject.coordinate(key: String): Int = integer(key).also {
        require(it in -MAX_EDGE..MAX_EDGE) { "Image coordinate exceeds its limit" }
    }

    private fun checkRoom(width: Int, height: Int) {
        require(width in 1..MAX_EDGE && height in 1..MAX_EDGE && width * height <= MAX_IMAGE_PIXELS) {
            "Image dimensions exceed their limits"
        }
        require(images.size < MAX_IMAGES && width * height <= MAX_LIVE_PIXELS - pixels) { "Image quota exceeded" }
    }

    private fun store(bitmap: Bitmap, checkActive: () -> Unit, registered: Boolean = false): String {
        var stored = false
        try {
            checkRoom(bitmap.width, bitmap.height)
            checkActive()
            val id = UUID.randomUUID().toString()
            images[id] = Entry(bitmap, registered)
            pixels += bitmap.width * bitmap.height
            stored = true
            return id
        } finally {
            if (!stored) bitmap.recycle()
        }
    }

    private fun register(mime: String?, checkActive: () -> Unit, load: () -> ByteArray): String {
        require(registrationAttempts < MAX_IMAGES && registrationBytes < MAX_REGISTRATION_BYTES) { "Image registration quota exceeded" }
        registrationAttempts++
        val bytes = load()
        try {
            require(bytes.size <= MAX_REGISTRATION_BYTES - registrationBytes) { "Image registration byte quota exceeded" }
            registrationBytes += bytes.size
            val id = decode(bytes, checkActive, registered = true, expectedMime = mime)
            return "<link type=\"image\" id=\"$id\">"
        } finally {
            bytes.fill(0)
        }
    }

    private fun decode(bytes: ByteArray, checkActive: () -> Unit, registered: Boolean = false, expectedMime: String? = null): String {
        val mime = when {
            bytes.startsWith(pngHeader) -> "image/png"
            bytes.startsWith(jpegHeader) -> "image/jpeg"
            bytes.startsWith(riffHeader) && bytes.startsWith(webpHeader, 8) -> "image/webp"
            else -> error("Expected a PNG, JPEG or WebP image")
        }
        require(expectedMime == null || mime == expectedMime) { "Image data does not match its MIME" }
        if (registered) {
            checkActive()
            requireComplete(bytes, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return store(decodeComplete(bytes, checkActive), checkActive, registered = true)
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outMimeType == mime) { "Invalid image data" }
        checkRoom(bounds.outWidth, bounds.outHeight)
        checkActive()
        val decoding = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decoding)) { "Invalid image data" }
        return store(bitmap, checkActive, registered)
    }

    private fun requireComplete(bytes: ByteArray, mime: String) {
        val complete = when (mime) {
            "image/png" -> bytes.startsWith(pngEnd, bytes.size - pngEnd.size)
            "image/jpeg" -> bytes.startsWith(jpegEnd, bytes.size - jpegEnd.size)
            "image/webp" -> {
                val size = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                size == bytes.size - 8
            }
            else -> false
        }
        require(complete) { "Incomplete image data" }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeComplete(bytes: ByteArray, checkActive: () -> Unit): Bitmap = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            checkRoom(info.size.width, info.size.height)
            checkActive()
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
            decoder.setMutableRequired(true)
        }
    } catch (_: ImageDecoder.DecodeException) {
        error("Invalid image data")
    }

    private fun create(width: Int, height: Int, checkActive: () -> Unit): String {
        checkRoom(width, height)
        return store(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888), checkActive)
    }

    private fun crop(args: JsonObject, checkActive: () -> Unit): String {
        val source = image(args, "id")
        val x = args.coordinate("x")
        val y = args.coordinate("y")
        val width = args.integer("width")
        val height = args.integer("height")
        checkRoom(width, height)
        require(x in 0..source.width - width && y in 0..source.height - height) { "Crop is outside the image" }
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        var drawn = false
        try {
            Canvas(output).drawBitmap(source, Rect(x, y, x + width, y + height), Rect(0, 0, width, height), null)
            drawn = true
        } finally {
            if (!drawn) output.recycle()
        }
        return store(output, checkActive)
    }

    private fun encode(bitmap: Bitmap, mime: String?, checkActive: () -> Unit): String {
        val format = when (mime) {
            "image/png" -> Bitmap.CompressFormat.PNG
            "image/jpeg" -> Bitmap.CompressFormat.JPEG
            else -> error("Unsupported image output MIME")
        }
        val bytes = ByteArrayOutputStream()
        val bounded = object : OutputStream() {
            override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

            override fun write(data: ByteArray, offset: Int, size: Int) {
                checkActive()
                require(size <= ToolPkgData.MAX_BYTES - bytes.size()) { "Encoded image exceeds its limit" }
                bytes.write(data, offset, size)
            }
        }
        check(bitmap.compress(format, 90, bounded)) { "Image encoding failed" }
        return ToolPkgData.encode(bytes.toByteArray())
    }

    override fun close() {
        closed = true
        images.values.forEach { it.bitmap.recycle() }
        images.clear()
        pixels = 0
    }

    private fun ByteArray.startsWith(prefix: ByteArray, offset: Int = 0): Boolean =
        offset >= 0 && size >= offset + prefix.size && prefix.indices.all { this[it + offset] == prefix[it] }

    private companion object {
        const val MAX_EDGE = 2048
        const val MAX_IMAGE_PIXELS = 1024 * 1024
        const val MAX_LIVE_PIXELS = 2 * MAX_IMAGE_PIXELS
        const val MAX_IMAGES = 16
        const val MAX_REGISTRATION_BYTES = 4 * ToolPkgData.MAX_BYTES
        val imageLink = Regex("""<link type="image" id="([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})">""")
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        val pngEnd = byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4e, 0x44, 0xae.toByte(), 0x42, 0x60, 0x82.toByte())
        val jpegHeader = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
        val jpegEnd = byteArrayOf(0xff.toByte(), 0xd9.toByte())
        val riffHeader = "RIFF".encodeToByteArray()
        val webpHeader = "WEBP".encodeToByteArray()
    }
}
