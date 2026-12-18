package io.zer0.muse.data.plugin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ToolPkgDeviceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun convertsEightBitPcmToLittleEndianSixteenBitInPrivateFolder() = runBlocking {
        val input = folder.newFile("8bit.wav")
        input.writeBytes(wave(byteArrayOf(0, 127, -128, -1)))
        val files = ToolPkgFiles(folder.root)
        val options = ToolPkgMediaConvertOptions.parse(obj("""{"audio_codec":"pcm"}"""))
        val result = ToolPkgMediaConvert.convertFile(files, "8bit.wav", "16bit.wav", options, { 42 }) {}
        assertEquals("android", result.string("engine"))
        assertEquals("16bit.wav", result.string("outputPath"))
        assertEquals(0, result.int("returnCode"))
        val output = folder.root.resolve("16bit.wav").readBytes()
        assertEquals(52, output.size)
        assertEquals(16, ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN).getShort(34).toInt())
        assertArrayEquals(byteArrayOf(0, -128, 0, -1, 0, 0, 0, 127), output.copyOfRange(44, output.size))
    }

    @Test fun revokedInvalidAndCanceledConversionsNeverPublishOutput() {
        val input = folder.newFile("fixture.wav")
        input.writeBytes(wave(byteArrayOf(0, -1)))
        val files = ToolPkgFiles(folder.root)
        val options = ToolPkgMediaConvertOptions.parse(JsonObject(emptyMap()))
        var checks = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                ToolPkgMediaConvert.convertFile(files, "fixture.wav", "revoked.wav", options, { 0 }) {
                    check(++checks < 3) { "revoked after decoding" }
                }
            }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking {
                ToolPkgMediaConvert.convertFile(files, "fixture.wav", "cancelled.wav", options, { 0 }) {
                    throw CancellationException("cancelled")
                }
            }
        }
        input.writeBytes(wave(byteArrayOf(0, -1)).copyOf(45))
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { ToolPkgMediaConvert.convertFile(files, "fixture.wav", "invalid.wav", options, { 0 }) {} }
        }
        assertEquals(listOf("fixture.wav"), folder.root.list()?.toList())
    }

    @Test fun rejectsOutputConflictAndNonPrivateMediaPaths() {
        val taken = folder.newFile("taken.wav").apply { writeText("existing") }
        val staged = folder.newFile("staged.wav").apply { writeText("staged") }
        val files = ToolPkgFiles(folder.root)
        for (path in listOf("/etc/profile", "C:/test.wav", "../test.wav", "file:///test.wav", "/config/../../test.wav")) {
            assertThrows(IllegalArgumentException::class.java) { files.mediaOutput(path) }
        }
        assertThrows(IllegalArgumentException::class.java) { files.mediaOutput("taken.wav") }
        assertThrows(IllegalArgumentException::class.java) { files.mediaOutput("missing/fresh.wav") }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { files.publishMedia(staged, "taken.wav") {} }
        }
        assertEquals("existing", taken.readText())
        assertEquals("staged", staged.readText())
    }

    @Test fun conversionDecodesOnlyStructuredOptions() {
        val parsed = ToolPkgMediaConvertOptions.parse(
            obj("""{"video_codec":"h264","audio_codec":"aac","resolution":"1280x720","bitrate":"2M"}"""),
        )
        assertEquals("h264", parsed.video)
        assertEquals("aac", parsed.audio)
        assertEquals(1280 to 720, parsed.resolution)
        assertEquals(2_000_000, parsed.bitrate)
        for (bad in listOf(
            """{"command":"-version"}""",
            """{"video_codec":"h264 -f"}""",
            """{"video_codec":null}""",
            """{"bitrate":"80001k"}""",
            """{"resolution":"1x4321"}""",
            """{"resolution":"1x1;"}""",
        )) assertThrows(IllegalArgumentException::class.java) { ToolPkgMediaConvertOptions.parse(obj(bad)) }
    }

    @Test fun musicQueueDecodesNumbersAndRejectsExternalSources() {
        folder.newFile("local.wav").writeBytes(wave(byteArrayOf(0, -1)))
        val files = ToolPkgFiles(folder.root)
        val parsed = ToolPkgMediaQueue.parse(
            obj("""{"items":[{"source":"local.wav","sourceType":"path"}],"volume":"0.3","startPositionMs":"500","loop":true}"""),
            files,
            true,
        )
        assertEquals(0.3f, parsed.volume)
        assertEquals(500L, parsed.position)
        assertTrue(parsed.loop)
        for (bad in listOf(
            """{"source":"https://fixture.invalid/audio","sourceType":"url"}""",
            """{"source":"content://fixture/audio","sourceType":"uri"}""",
            """{"source":"local.wav","sourceType":"path","volume":"NaN"}""",
            """{"source":"local.wav","sourceType":"path","loop":"true"}""",
        )) assertThrows(IllegalArgumentException::class.java) { ToolPkgMediaQueue.parse(obj(bad), files, false) }
    }

    @Test fun taskerReceiptAcceptsOneMatchingCallback() = runBlocking {
        val receipt = ToolPkgTaskerReceipt("fixture-request")
        assertFalse(receipt.accept(null))
        assertFalse(receipt.accept("previous-request"))
        assertTrue(receipt.accept("fixture-request"))
        assertFalse(receipt.accept("fixture-request"))
        receipt.await()
        val parsed = ToolPkgTaskerEvent.parse(obj("""{"task_type":"fixture","arg1":"text","args_json":"{\"id\":1}"}"""))
        assertEquals(mapOf("arg1" to "text", "args_json" to """{"id":1}"""), parsed.arguments)
        assertThrows(
            IllegalArgumentException::class.java,
        ) { ToolPkgTaskerEvent.parse(obj("""{"task_type":"fixture","package":"any.app"}""")) }
        Unit
    }

    @Test fun allSupportedApiVersionsDeclareDevicePermissionsAndRetainTheRuntimeBudgetGate() {
        val code = """
            Tools.System.music.play({}); Tools.FFmpeg.convert("a.wav","b.wav");
            Tools.Tasker.triggerEvent({}); Tools.System.intent({}); Tools.System.getSetting("screen_brightness");
        """.trimIndent()
        for (version in ToolPkgApiCompatibility.versions) {
            val capabilities = ToolPkgFeatures(listOf(code), version, false).capabilities.toList()
            assertTrue(
                capabilities.containsAll(
                    listOf(
                        "device.media",
                        "device.tasker",
                        "resource.read",
                        "resource.write",
                        "device.info",
                        "host.tool.invoke",
                        PluginCapabilityGateway.RUNTIME_LONG,
                    ),
                ),
            )
            val requested = ToolPkgDeviceAccess.requestedTimeout(capabilities)
            assertEquals(40_000L, requested)
            assertEquals(10_000L, PluginExecutionBudget.effectiveTimeoutMs(requested, longTaskAllowed = false))
            assertEquals(40_000L, PluginExecutionBudget.effectiveTimeoutMs(requested, longTaskAllowed = true))
        }
    }

    @Test fun navigationOnlyAcceptsADeclaredTargetShape() {
        ToolPkgDeviceNavigation.validate("open_app", obj("""{"packageName":"com.fixture","activity":".Launcher"}"""))
        ToolPkgDeviceNavigation.validate("open_system_setting", obj("""{"category":"display"}"""))
        assertThrows(IllegalArgumentException::class.java) {
            ToolPkgDeviceNavigation.validate("open_app", obj("""{"packageName":"com.fixture","data_uri":"content://fixture"}"""))
        }
        assertThrows(IllegalStateException::class.java) {
            ToolPkgDeviceNavigation.validate("open_system_setting", obj("""{"category":"android.settings.ACTION_MANAGE_WRITE_SETTINGS"}"""))
        }
    }

    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    private fun wave(samples: ByteArray): ByteArray = ByteBuffer.allocate(44 + samples.size).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".encodeToByteArray()).putInt(36 + samples.size).put("WAVEfmt ".encodeToByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(8_000).putShort(1).putShort(8)
        .put("data".encodeToByteArray()).putInt(samples.size).put(samples).array()
}
