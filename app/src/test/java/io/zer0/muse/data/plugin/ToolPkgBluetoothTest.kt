package io.zer0.muse.data.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class ToolPkgBluetoothTest {
    @Test
    fun unsupportedRoutesAndMissingSourceNeverOpenTransport() = runBlocking {
        listOf("scan", "listen", "accept").forEach { operation ->
            assertEquals("unsupported_operation", call(null, operation).text("code"))
        }
        val adapter = FakeAdapter()
        source(adapter).use { page ->
            assertEquals("foreground_required", call(page, "getState").text("code"))
            assertEquals("foreground_required", call(null, "listBondedDevices").text("code"))
            page.setForeground(true)
            adapter.present = false
            val state = call(page, "getState")
            assertEquals("unsupported", state.text("state"))
            assertEquals("false", state.text("supported"))
            assertEquals("not_supported", call(page, "requestPermission").text("code"))
            adapter.present = true
            adapter.permission = false
            assertEquals("permission_required", call(page, "getState").text("code"))
            assertEquals("permission_required", call(page, "listBondedDevices").text("code"))
            assertEquals(0, adapter.bondedCalls)
            assertEquals(0, adapter.connectionCalls)
        }
    }

    @Test
    fun systemPermissionRequiresARealResultAndDoesNotPreserveHandlesAcrossPause() = runBlocking {
        val adapter = FakeAdapter().apply { permission = false }
        source(adapter).use { page ->
            page.setForeground(true)
            val denied = async { call(page, "requestPermission") }
            val first = awaitPrompt(page)
            assertEquals(ToolPkgBluetoothSource.PromptKind.PERMISSION, first.kind)
            assertTrue(page.canConfirm(first))
            first.response.complete(ToolPkgBluetoothSource.Choice.Dismissed)
            assertEquals("cancelled", denied.await().text("code"))

            val granted = async { ToolPkgBluetoothBridge.dispatch(page, buildJsonObject { put("op", "requestPermission") }) }
            val pending = awaitPrompt(page)
            page.setForeground(false)
            assertFalse(page.canConfirm(pending))
            adapter.permission = true
            pending.response.complete(ToolPkgBluetoothSource.Choice.Confirmed)
            page.setForeground(true)
            assertEquals("Bluetooth permission granted", granted.await().jsonPrimitive.content)

            val token = chooseToken(page)
            classicId(page, token)
            adapter.state = ToolPkgBluetoothState.OFF
            val enable = async { ToolPkgBluetoothBridge.dispatch(page, buildJsonObject { put("op", "requestEnable") }) }
            val confirmation = awaitPrompt(page)
            assertEquals(ToolPkgBluetoothSource.PromptKind.ENABLE, confirmation.kind)
            page.setForeground(false)
            assertTrue(adapter.classic.disconnected.isCompleted)
            adapter.state = ToolPkgBluetoothState.ON
            confirmation.response.complete(ToolPkgBluetoothSource.Choice.Confirmed)
            page.setForeground(true)
            assertEquals("Bluetooth enable request opened", enable.await().jsonPrimitive.content)
            assertEquals("choice_required", call(page, "connect") { put("address", token) }.text("code"))
        }
    }

    @Test
    fun pairedChoiceAndClassicDataStayWithinTheIssuingPage() = runBlocking {
        val adapter = FakeAdapter()
        source(adapter).use { page ->
            source(adapter).use { otherPage ->
                page.setForeground(true)
                otherPage.setForeground(true)
                assertEquals("choice_required", call(page, "connect") { put("address", FIRST.key) }.text("code"))
                val token = chooseToken(page)
                assertNotEquals(FIRST.key, token)
                assertNotEquals(SECOND.key, token)
                assertEquals("choice_required", call(otherPage, "connect") { put("address", token) }.text("code"))
                assertEquals(0, adapter.connectionCalls)
                val id = classicId(page, token)
                assertEquals(SECOND, adapter.connectedDevice)
                assertEquals("invalid_session", call(otherPage, "read") { put("sessionId", id) }.text("code"))
                assertEquals("invalid_session", call(otherPage, "close") { put("sessionId", id) }.text("code"))
                val result = call(page, "sendAndRead") {
                    put("sessionId", id)
                    put("text", "ignored")
                    put("dataBase64", "AP8=")
                    put("maxBytes", "1")
                }
                assertArrayEquals(byteArrayOf(0, -1), adapter.classic.sent.single())
                assertEquals("1", result.text("bytesRead"))
                assertEquals("eA==", result.text("dataBase64"))
                assertEquals(
                    "invalid_argument",
                    call(page, "send") {
                        put("sessionId", id)
                        put("dataBase64", "not base64!")
                    }.text("code"),
                )
                val closed = ToolPkgBluetoothBridge.dispatch(
                    page,
                    buildJsonObject {
                        put("op", "close")
                        put("sessionId", id)
                    },
                )
                assertEquals("Bluetooth session closed", closed.jsonPrimitive.content)
                assertTrue(adapter.classic.disconnected.isCompleted)
                assertEquals("invalid_session", call(page, "read") { put("sessionId", id) }.text("code"))
            }
        }
    }

    @Test
    fun bleAcknowledgedOperationsAndSyntheticEventsStayOnTheirLink() = runBlocking {
        val adapter = FakeAdapter()
        source(adapter).use { page ->
            page.setForeground(true)
            val token = chooseToken(page)
            assertEquals(
                "unsupported_operation",
                call(page, "ble.connect") {
                    put("address", token)
                    put("autoConnect", true)
                }.text("code"),
            )
            val id = call(page, "ble.connect") { put("address", token) }.text("sessionId")
            val discovery = call(page, "ble.discoverServices") { put("sessionId", id) }
            assertEquals(TARGET.service.toString(), discovery.getValue("services").jsonArray.single().jsonObject.text("uuid"))
            val read = call(page, "ble.writeAndReadCharacteristic") {
                put("sessionId", id)
                put("writeServiceUuid", TARGET.service.toString())
                put("writeCharacteristicUuid", TARGET.characteristic.toString())
                put("readServiceUuid", TARGET.service.toString())
                put("readCharacteristicUuid", TARGET.characteristic.toString())
                put("text", "hello")
            }
            assertEquals("hello", read.text("text"))
            assertEquals(listOf("write", "read"), adapter.ble.operations)
            val receipt = call(page, "ble.subscribe") {
                put("sessionId", id)
                put("serviceUuid", TARGET.service.toString())
                put("characteristicUuid", TARGET.characteristic.toString())
            }
            assertEquals("0", receipt.text("bytesWritten"))
            adapter.ble.emit(byteArrayOf(1))
            adapter.ble.emit(byteArrayOf(2))
            val notes = call(page, "ble.readNotifications") {
                put("sessionId", id)
                put("limit", "1")
            }.getValue("notifications").jsonArray
            assertEquals("AQ==", notes.single().jsonObject.text("dataBase64"))
            call(page, "ble.subscribe") {
                put("sessionId", id)
                put("serviceUuid", TARGET.service.toString())
                put("characteristicUuid", TARGET.characteristic.toString())
                put("enable", false)
            }
            adapter.ble.emit(byteArrayOf(3))
            assertEquals(
                JsonArray(emptyList()),
                call(page, "ble.readNotifications") {
                    put("sessionId", id)
                }["notifications"],
            )
            adapter.ble.close()
            assertTrue(
                call(page, "ble.discoverServices") { put("sessionId", id) }.text("code") in
                    setOf("disconnected", "invalid_session"),
            )
        }
    }

    @Test
    fun revokeUnpairOsPermissionCancelAndGattTimeoutReclaimTheLink() = runBlocking {
        for (reason in listOf("grant", "bond", "permission", "cancel", "timeout")) {
            val adapter = FakeAdapter()
            val allowed = AtomicBoolean(true)
            source(adapter, allowed).use { page ->
                page.setForeground(true)
                val token = chooseToken(page)
                val id = call(page, "ble.connect") { put("address", token) }.text("sessionId")
                when (reason) {
                    "grant" -> allowed.set(false)
                    "bond" -> adapter.isBonded = false
                    "permission" -> adapter.permission = false
                    "cancel", "timeout" -> {
                        adapter.ble.blockReads = true
                        val work = async {
                            call(page, "ble.readCharacteristic") {
                                put("sessionId", id)
                                put("serviceUuid", TARGET.service.toString())
                                put("characteristicUuid", TARGET.characteristic.toString())
                                if (reason == "timeout") put("timeoutMs", 20)
                            }
                        }
                        withTimeout(2000) { adapter.ble.readStarted.await() }
                        if (reason == "cancel") {
                            work.cancelAndJoin()
                        } else {
                            assertEquals("timeout", work.await().text("code"))
                        }
                    }
                }
                withTimeout(3000) { adapter.ble.disconnected.await() }
                val code = call(page, "ble.discoverServices") { put("sessionId", id) }.text("code")
                assertTrue("$reason: $code", code in setOf("invalid_session", "disconnected"))
            }
        }
    }

    @Test
    fun revokeWhileChooserIsOpenCannotReturnADevice() = runBlocking {
        val adapter = FakeAdapter()
        val allowed = AtomicBoolean(true)
        source(adapter, allowed).use { page ->
            page.setForeground(true)
            val selecting = async { call(page, "listBondedDevices") }
            val prompt = awaitPrompt(page)
            allowed.set(false)
            assertFalse(page.canConfirm(prompt))
            assertEquals("revoked", withTimeout(2000) { selecting.await() }.text("code"))
            assertEquals(0, adapter.connectionCalls)
        }
    }

    @Test
    fun eachApiVersionRequestsASeparateCapabilityForBothSdkEntrypoints() {
        for (version in listOf("1.0.0", "1.0.1", "1.1.0", "1.2.0")) {
            for (source in listOf("Tools.System.bluetooth.getState()", "toolCall('bluetooth_ble_connect', opts)")) {
                val detected = ToolPkgFeatures(listOf(source), version, main = true).capabilities
                assertTrue(ToolPkgBluetoothBridge.CAPABILITY in detected)
            }
        }
        assertFalse(
            ToolPkgBluetoothBridge.CAPABILITY in ToolPkgFeatures(listOf("Tools.System.getDeviceInfo()"), "1.2.0", true).capabilities,
        )
    }

    private suspend fun chooseToken(page: ToolPkgBluetoothSource): String = kotlinx.coroutines.coroutineScope {
        val choosing = async { call(page, "listBondedDevices") }
        val prompt = awaitPrompt(page)
        assertEquals(listOf(FIRST, SECOND), prompt.devices)
        assertTrue(page.canConfirm(prompt))
        prompt.response.complete(ToolPkgBluetoothSource.Choice.Device(1))
        val devices = choosing.await().getValue("devices").jsonArray
        assertEquals(SECOND.name, devices.single().jsonObject.text("name"))
        devices.single().jsonObject.text("address")
    }

    private suspend fun classicId(page: ToolPkgBluetoothSource, token: String) =
        call(page, "connect") { put("address", token) }.text("sessionId")

    private suspend fun awaitPrompt(source: ToolPkgBluetoothSource) = withTimeout(3000) { source.prompts.filterNotNull().first() }

    private suspend fun call(
        page: ToolPkgBluetoothSource?,
        operation: String,
        params: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {},
    ): JsonObject = ToolPkgBluetoothBridge.dispatch(
        page,
        buildJsonObject {
            params()
            put("op", operation)
        },
    ).jsonObject

    private fun source(adapter: FakeAdapter, allowed: AtomicBoolean = AtomicBoolean(true)) =
        ToolPkgBluetoothSource(ToolPkgIdentity("owner", "signature"), "Synthetic package", adapter) { allowed.get() }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    private class FakeAdapter : ToolPkgBluetoothAdapter {
        @Volatile var permission = true

        @Volatile var isBonded = true

        @Volatile var state = ToolPkgBluetoothState.ON
        var present = true
        var connectionCalls = 0
        var bondedCalls = 0
        var connectedDevice: ToolPkgBluetoothDevice? = null
        val classic = FakeClassic()
        val ble = FakeBle()
        override fun supported() = present
        override fun permitted() = permission
        override fun state() = state
        override fun bonded(): List<ToolPkgBluetoothDevice> {
            bondedCalls++
            return listOf(FIRST, SECOND)
        }
        override fun stillBonded(device: ToolPkgBluetoothDevice) = isBonded && device in listOf(FIRST, SECOND)
        override fun link(device: ToolPkgBluetoothDevice, mode: ToolPkgBluetoothMode, uuid: UUID?): ToolPkgBluetoothLink {
            connectionCalls++
            connectedDevice = device
            return if (mode == ToolPkgBluetoothMode.CLASSIC) classic else ble
        }
    }

    private class FakeClassic : ToolPkgClassicLink {
        override val disconnected = CompletableDeferred<Unit>()
        val sent = mutableListOf<ByteArray>()
        override suspend fun connect() = Unit
        override suspend fun send(bytes: ByteArray) {
            sent += bytes.copyOf()
        }
        override suspend fun read(maxBytes: Int) = "xyz".encodeToByteArray().take(maxBytes).toByteArray()
        override fun close() {
            disconnected.complete(Unit)
        }
    }

    private class FakeBle : ToolPkgBleLink {
        override val disconnected = CompletableDeferred<Unit>()
        val readStarted = CompletableDeferred<Unit>()
        val operations = mutableListOf<String>()
        var blockReads = false
        private var subscribed = false
        private var value = ByteArray(0)
        private val notices = ArrayDeque<ToolPkgBluetoothNotice>()
        override suspend fun connect() = Unit
        override suspend fun services() = listOf(
            ToolPkgBluetoothService(TARGET.service, mapOf(TARGET.characteristic to listOf("read", "write", "notify"))),
        )
        override suspend fun read(target: ToolPkgBluetoothCharacteristic): ByteArray {
            assertEquals(TARGET, target)
            operations.add("read")
            readStarted.complete(Unit)
            if (blockReads) delay(10_000)
            return value.copyOf()
        }
        override suspend fun write(target: ToolPkgBluetoothCharacteristic, bytes: ByteArray) {
            assertEquals(TARGET, target)
            operations.add("write")
            value = bytes.copyOf()
        }
        override suspend fun subscribe(target: ToolPkgBluetoothCharacteristic, enable: Boolean) {
            assertEquals(TARGET, target)
            subscribed = enable
            if (!enable) notices.clear()
        }
        override fun notifications(limit: Int) = List(minOf(limit, notices.size)) { notices.removeFirst() }
        fun emit(bytes: ByteArray) {
            if (subscribed) notices.add(ToolPkgBluetoothNotice(TARGET.characteristic, bytes, 123))
        }
        override fun close() {
            disconnected.complete(Unit)
        }
    }

    companion object {
        private val FIRST = ToolPkgBluetoothDevice("synthetic-first", "First", ToolPkgBluetoothDeviceType.CLASSIC)
        private val SECOND = ToolPkgBluetoothDevice("synthetic-second", "Second", ToolPkgBluetoothDeviceType.DUAL)
        private val TARGET = ToolPkgBluetoothCharacteristic(UUID(1, 2), UUID(3, 4))
    }
}
