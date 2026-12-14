package io.zer0.muse.data.plugin

import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

internal object ToolPkgMediaWave {
    private data class Format(val channels: Int, val rate: Int, val bits: Int)
    private data class Data(val offset: Long, val length: Long)
    data class Converted(val channels: Int, val rate: Int)

    suspend fun normalize(input: File, output: File, checkCurrent: suspend () -> Unit): Converted =
        RandomAccessFile(input, "r").use { source ->
            val (format, data) = readHeader(source)
            val size = data.length * (16 / format.bits)
            require(
                data.length % (format.channels * (format.bits / 8)) == 0L &&
                    size in 1..ToolPkgFiles.MEDIA_LIMIT - 44 &&
                    size / (format.channels * 2) <= format.rate * 600L,
            ) { "Invalid or oversized WAV samples" }
            source.seek(data.offset)
            DataOutputStream(output.outputStream().buffered()).use { target ->
                writeHeader(target, format, size.toInt())
                val buffer = ByteArray(128 * 1024)
                var remaining = data.length
                while (remaining > 0) {
                    checkCurrent()
                    val count = minOf(remaining, buffer.size.toLong()).toInt()
                    source.readFully(buffer, 0, count)
                    if (format.bits == 16) {
                        target.write(buffer, 0, count)
                    } else {
                        for (index in 0 until count) {
                            val signed = (buffer[index].toInt() and 0xff) - 128
                            target.writeLeShort(signed shl 8)
                        }
                    }
                    remaining -= count
                }
            }
            Converted(format.channels, format.rate)
        }

    private fun readHeader(source: RandomAccessFile): Pair<Format, Data> {
        require(source.ascii() == "RIFF") { "Expected RIFF PCM WAV input" }
        val end = source.readLeInt() + 8
        require(end in 12..source.length() && source.ascii() == "WAVE") { "Invalid WAV header" }
        var format: Format? = null
        var samples: Data? = null
        var chunks = 0
        while (source.filePointer <= end - 8) {
            require(++chunks <= 256) { "Too many WAV chunks" }
            val tag = source.ascii()
            val size = source.readLeInt()
            val offset = source.filePointer
            val next = offset + size + (size and 1)
            require(next <= end) { "Truncated WAV chunk" }
            when (tag) {
                "fmt " -> {
                    require(format == null && size >= 16) { "Invalid WAV format chunk" }
                    format = readFormat(source)
                }
                "data" -> {
                    require(samples == null) { "Multiple WAV data chunks" }
                    samples = Data(offset, size)
                }
            }
            source.seek(next)
        }
        require(source.filePointer == end) { "Invalid WAV chunk boundary" }
        return requireNotNull(format) { "Missing WAV format" } to requireNotNull(samples) { "Missing WAV samples" }
    }

    private fun readFormat(source: RandomAccessFile): Format {
        require(source.readLeShort() == 1) { "WAV input must be uncompressed 8-bit or 16-bit PCM" }
        val channels = source.readLeShort()
        val rate = source.readLeInt()
        val byteRate = source.readLeInt()
        val align = source.readLeShort()
        val bits = source.readLeShort()
        require(
            channels in 1..2 && rate in 8_000..96_000 && bits in setOf(8, 16) &&
                align == channels * (bits / 8) && byteRate == rate * align,
        ) { "Unsupported PCM format" }
        return Format(channels, rate.toInt(), bits)
    }

    private fun writeHeader(target: DataOutputStream, format: Format, size: Int) {
        target.writeBytes("RIFF")
        target.writeInt(Integer.reverseBytes(36 + size))
        target.writeBytes("WAVEfmt ")
        target.writeInt(Integer.reverseBytes(16))
        target.writeLeShort(1)
        target.writeLeShort(format.channels)
        target.writeInt(Integer.reverseBytes(format.rate))
        target.writeInt(Integer.reverseBytes(format.rate * format.channels * 2))
        target.writeLeShort(format.channels * 2)
        target.writeLeShort(16)
        target.writeBytes("data")
        target.writeInt(Integer.reverseBytes(size))
    }

    private fun RandomAccessFile.ascii() = ByteArray(4).also(::readFully).toString(StandardCharsets.US_ASCII)
    private fun RandomAccessFile.readLeInt() = Integer.toUnsignedLong(Integer.reverseBytes(readInt()))
    private fun RandomAccessFile.readLeShort() = readUnsignedByte() or (readUnsignedByte() shl 8)
    private fun DataOutputStream.writeLeShort(value: Int) {
        writeByte(value)
        writeByte(value shr 8)
    }
}
