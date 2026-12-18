package io.zer0.muse.runtime

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.automation.executors.TeachReplayFixtureActivity
import io.zer0.muse.data.plugin.ToolPkgDeviceAccess
import io.zer0.muse.data.plugin.ToolPkgDeviceOwner
import io.zer0.muse.data.plugin.ToolPkgFiles
import io.zer0.muse.data.plugin.ToolPkgMediaConvert
import io.zer0.muse.data.plugin.ToolPkgMediaConvertOptions
import io.zer0.muse.data.plugin.ToolPkgMediaPlayback
import io.zer0.muse.data.plugin.ToolPkgTaskerTransport
import io.zer0.muse.data.plugin.int
import io.zer0.muse.data.plugin.string
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class ToolPkgDeviceAndroidTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val owner = ToolPkgDeviceOwner("fixture", "hash", "chat", "space", "assistant")

    @Test fun privatePlaybackOwnsQueueAndReleasesAfterRevocationAndPause() = runBlocking {
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "device-audio-").toFile()
        try {
            val file = root.resolve("sample.wav")
            file.writeBytes(wave())
            ActivityScenario.launch(TeachReplayFixtureActivity::class.java).use { scenario ->
                lateinit var activity: Activity
                scenario.onActivity { activity = it }
                val allowed = AtomicBoolean(true)
                fun access(source: ToolPkgDeviceOwner = owner, invocation: String = "fixture") =
                    ToolPkgDeviceAccess(source, activity, invocation) { allowed.get() }
                val media = ToolPkgMediaPlayback(context)
                val files = ToolPkgFiles(root)
                suspend fun op(name: String, authorization: ToolPkgDeviceAccess = access()) =
                    media.handle(authorization, files, obj("""{"op":"$name"}"""))
                suspend fun start(auth: ToolPkgDeviceAccess = access()) = media.handle(
                    auth,
                    files,
                    obj(
                        """{
                    "op":"playQueue","options":{"items":[{"source":"sample.wav","sourceType":"path","title":"First"},
                    {"source":"sample.wav","sourceType":"path","title":"Second"}],"volume":0,"startIndex":1,"startPositionMs":"200"}
                }""",
                    ),
                )

                val playing = start()
                assertEquals(2, playing.int("queueSize"))
                assertEquals(1, playing.int("queueIndex"))
                assertEquals("Second", playing.string("title"))
                assertTrue(runCatching { op("pause", access(owner.copy(sessionId = "other"))) }.isFailure)
                assertEquals("paused", op("pause").string("state"))
                media.handle(access(), files, obj("""{"op":"seek","positionMs":"1500"}"""))
                withTimeout(3_000) {
                    while ((op("status").int("positionMs") ?: 0) < 1400) delay(25)
                }
                op("resume")
                assertEquals("stopped", op("close").string("state"))
                assertEquals("stopped", op("close").string("state"))
                start(access(invocation = "older"))
                start(access(invocation = "newer"))
                media.abort("older")
                assertEquals("Second", op("status").string("title"))
                media.abort("newer")
                assertEquals("idle", op("status").string("state"))
                start()
                allowed.set(false)
                assertTrue(runCatching { op("resume") }.isFailure)
                val checkAfterRevoke = ToolPkgDeviceAccess(owner, activity) { true }
                assertEquals("idle", op("status", checkAfterRevoke).string("state"))
                allowed.set(true)
                val beforePause = access()
                start(beforePause)
                scenario.moveToState(Lifecycle.State.STARTED)
                assertTrue(runCatching { op("resume", beforePause) }.isFailure)
                scenario.moveToState(Lifecycle.State.RESUMED)
                assertEquals("idle", op("status").string("state"))
            }
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    @Test fun taskerTransportRequiresCurrentNonceAndIgnoresLateAndDuplicateCallbacks() = runBlocking {
        var stale = ""
        val denied = ToolPkgTaskerTransport.await(context, 300, { false }) { error("Revoked request reached transport") }
        assertEquals(ToolPkgTaskerTransport.Outcome.REVOKED, denied)
        val timedOut = ToolPkgTaskerTransport.await(context, 400, { true }) { id ->
            stale = id
            ack("wrong")
        }
        assertEquals(ToolPkgTaskerTransport.Outcome.NO_REPLY, timedOut)
        val received = ToolPkgTaskerTransport.await(context, 2_500, { true }) { id ->
            check(id != stale)
            ack(stale)
            ack(id)
            ack(id)
        }
        assertEquals(ToolPkgTaskerTransport.Outcome.ACKNOWLEDGED, received)
        val allowed = AtomicBoolean(true)
        val revoked = ToolPkgTaskerTransport.await(context, 2_500, allowed::get) { id ->
            allowed.set(false)
            ack(id)
        }
        assertEquals(ToolPkgTaskerTransport.Outcome.REVOKED, revoked)
        var cancelledId = ""
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            ToolPkgTaskerTransport.await(context, 2_500, { true }) { id -> cancelledId = id }
        }
        withTimeout(1_500) { while (cancelledId.isEmpty()) delay(25) }
        pending.cancelAndJoin()
        val noReplay = ToolPkgTaskerTransport.await(context, 400, { true }) { ack(cancelledId) }
        assertEquals(ToolPkgTaskerTransport.Outcome.NO_REPLY, noReplay)
    }

    @Test fun androidRemuxPublishesVideoWithUnchangedCompressedSamples() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 28)
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "device-video-").toFile()
        try {
            val input = root.resolve("input.mp4")
            encodeFixture(input)
            val files = ToolPkgFiles(root)
            val options = ToolPkgMediaConvertOptions.parse(obj("""{"video_codec":"h264","resolution":"64x64"}"""))
            val receipt = ToolPkgMediaConvert.convertFile(files, input.name, "output.mp4", options) {}
            assertEquals("h264", receipt.getValue("videoStreams").jsonArray.single().jsonObject.string("codec"))
            val output = root.resolve("output.mp4")
            assertTrue(output.isFile)
            assertArrayEquals(firstSample(input), firstSample(output))
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    private fun ack(id: String) = context.sendBroadcast(
        Intent(ToolPkgTaskerTransport.RECEIPT_ACTION).setPackage(context.packageName)
            .putExtra(ToolPkgTaskerTransport.REQUEST_ID, id),
    )

    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    private fun wave(): ByteArray {
        val bytes = 8_000 * 2 * 8
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".encodeToByteArray()).putInt(36 + bytes).put("WAVEfmt ".encodeToByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
            .put("data".encodeToByteArray()).putInt(bytes).array()
    }

    private fun encodeFixture(file: File) {
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 64, 64).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 10)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val plane = ByteArray(64 * 64 * 3 / 2) { 0x70 }
                val info = MediaCodec.BufferInfo()
                var track = -1
                var frames = 0
                val deadline = System.nanoTime() + 7_000_000_000
                while (System.nanoTime() < deadline) {
                    if (frames <= 4) {
                        val input = encoder.dequeueInputBuffer(10_000)
                        if (input >= 0) {
                            val end = frames == 4
                            if (!end) {
                                val buffer = requireNotNull(encoder.getInputBuffer(input))
                                buffer.clear()
                                buffer.put(plane)
                            }
                            encoder.queueInputBuffer(
                                input,
                                0,
                                if (end) 0 else plane.size,
                                frames * 100_000L,
                                if (end) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                            )
                            frames++
                        }
                    }
                    val encoded = encoder.dequeueOutputBuffer(info, 10_000)
                    if (encoded == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                    } else if (encoded >= 0) {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            muxer.writeSampleData(track, requireNotNull(encoder.getOutputBuffer(encoded)), info)
                        }
                        encoder.releaseOutputBuffer(encoded, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            muxer.stop()
                            return
                        }
                    }
                }
                error("Synthetic video encoder timed out")
            } finally {
                muxer.release()
            }
        } finally {
            encoder.release()
        }
    }

    private fun firstSample(file: File): ByteArray {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            extractor.selectTrack(0)
            val buffer = ByteBuffer.allocate(64 * 1024)
            val size = extractor.readSampleData(buffer, 0)
            check(size > 0)
            return buffer.array().copyOf(size)
        } finally {
            extractor.release()
        }
    }
}
