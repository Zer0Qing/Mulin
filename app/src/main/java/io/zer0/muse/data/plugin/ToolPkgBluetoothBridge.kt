package io.zer0.muse.data.plugin

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.Base64
import java.util.Locale
import java.util.UUID

internal object ToolPkgBluetoothBridge {
    const val ACTION = "toolpkg_bluetooth"
    const val CAPABILITY = "device.bluetooth"
    val legacyHostTools = setOf("get_bluetooth_devices", "toggle_bluetooth")

    fun failure(problem: ToolPkgBluetoothProblem): JsonObject = buildJsonObject {
        put("ok", false)
        put("code", problem.name.lowercase(Locale.ROOT))
        put("message", problem.detail)
    }

    suspend fun dispatch(source: ToolPkgBluetoothSource?, params: JsonObject): JsonElement {
        return try {
            val operation = params.text("op") ?: invalid()
            if (operation in setOf("scan", "listen", "accept")) {
                return failure(ToolPkgBluetoothProblem.UNSUPPORTED_OPERATION)
            }
            val page = source ?: return failure(ToolPkgBluetoothProblem.FOREGROUND_REQUIRED)
            val sessionId = { params.text("sessionId") ?: invalid() }
            when (operation) {
                "requestPermission" -> JsonPrimitive(page.requestPermission())
                "getState" -> adapterState(page.state())
                "requestEnable" -> JsonPrimitive(page.requestEnable())
                "listBondedDevices" -> buildJsonObject {
                    put("devices", JsonArray(listOfNotNull(page.choose()?.let(::device))))
                }
                "connect", "ble.connect" -> {
                    bluetoothRequire(params.flag("autoConnect") != true, ToolPkgBluetoothProblem.UNSUPPORTED_OPERATION)
                    val address = params.text("address") ?: invalid()
                    val mode = if (operation == "connect") ToolPkgBluetoothMode.CLASSIC else ToolPkgBluetoothMode.BLE
                    val uuid = params.text("uuid")?.let(::uuid)
                    connection(page.connect(address, mode, uuid))
                }
                "close" -> {
                    page.closeSession(sessionId())
                    JsonPrimitive("Bluetooth session closed")
                }
                "send", "read", "sendAndRead" -> classic(page, sessionId(), operation, params)
                "ble.discoverServices", "ble.readCharacteristic", "ble.writeCharacteristic", "ble.writeAndReadCharacteristic",
                "ble.subscribe", "ble.readNotifications",
                -> ble(page, sessionId(), operation, params)
                else -> failure(ToolPkgBluetoothProblem.UNSUPPORTED_OPERATION)
            }
        } catch (failure: ToolPkgBluetoothException) {
            failure(failure.problem)
        } catch (failure: SecurityException) {
            failure(ToolPkgBluetoothProblem.PERMISSION_REQUIRED)
        } catch (failure: IOException) {
            failure(ToolPkgBluetoothProblem.TRANSPORT)
        }
    }

    private suspend fun classic(source: ToolPkgBluetoothSource, id: String, operation: String, params: JsonObject): JsonObject =
        source.use(id) { link ->
            val transport = link as? ToolPkgClassicLink ?: invalid()
            val maxBytes = params.number("maxBytes", 4096, 16_384)
            val timeout = params.number("timeoutMs", 3000, 30_000).toLong()
            val written = if (operation != "read") {
                val bytes = params.payload(16_384)
                ToolPkgBluetoothSource.runTimed(5000) { transport.send(bytes) }
                bytes.size
            } else {
                0
            }
            if (operation == "send") {
                transfer(id, written)
            } else {
                read(id, withTimeoutOrNull(timeout) { transport.read(maxBytes) } ?: ByteArray(0))
            }
        }

    private suspend fun ble(source: ToolPkgBluetoothSource, id: String, operation: String, params: JsonObject): JsonObject {
        return source.use(id) { link ->
            val transport = link as? ToolPkgBleLink ?: invalid()
            val timeout = params.number("timeoutMs", if (operation == "ble.discoverServices") 10_000 else 5000, 30_000).toLong()
            when (operation) {
                "ble.discoverServices" -> services(id, ToolPkgBluetoothSource.runTimed(timeout) { transport.services() })
                "ble.readCharacteristic" -> {
                    val target = params.target("serviceUuid", "characteristicUuid")
                    read(id, ToolPkgBluetoothSource.runTimed(timeout) { transport.read(target) })
                }
                "ble.writeCharacteristic" -> write(transport, id, params, params.target("serviceUuid", "characteristicUuid"))
                "ble.writeAndReadCharacteristic" -> {
                    val writeTarget = params.target("writeServiceUuid", "writeCharacteristicUuid")
                    val readTarget = params.target("readServiceUuid", "readCharacteristicUuid")
                    write(transport, id, params, writeTarget)
                    read(id, ToolPkgBluetoothSource.runTimed(timeout) { transport.read(readTarget) })
                }
                "ble.subscribe" -> {
                    val target = params.target("serviceUuid", "characteristicUuid")
                    val enable = params.flag("enable") ?: true
                    ToolPkgBluetoothSource.runTimed(timeout) { transport.subscribe(target, enable) }
                    transfer(id, 0)
                }
                "ble.readNotifications" -> notifications(id, transport.notifications(params.number("limit", 20, 32)))
                else -> invalid()
            }
        }
    }

    private suspend fun write(
        transport: ToolPkgBleLink,
        id: String,
        params: JsonObject,
        target: ToolPkgBluetoothCharacteristic,
    ): JsonObject {
        val bytes = params.payload(512)
        ToolPkgBluetoothSource.runTimed(5000) { transport.write(target, bytes) }
        return transfer(id, bytes.size)
    }

    private fun adapterState(state: ToolPkgBluetoothState) = buildJsonObject {
        put("supported", state != ToolPkgBluetoothState.UNSUPPORTED)
        put("enabled", state == ToolPkgBluetoothState.ON)
        put("state", state.wire)
    }

    private fun device(selected: ToolPkgBluetoothSource.Selected) = buildJsonObject {
        selected.device.name?.let(::safeBluetoothLabel)?.takeIf(String::isNotBlank)?.let { put("name", it) }
        put("address", selected.token)
        put("type", selected.device.type.wire)
        put("bondState", "bonded")
    }

    private fun connection(session: ToolPkgBluetoothSource.Session) = buildJsonObject {
        put("sessionId", session.id)
        put("address", session.selection.token)
        put("mode", session.mode.wire)
    }

    private fun transfer(id: String, count: Int) = buildJsonObject {
        put("sessionId", id)
        put("bytesWritten", count)
    }

    private fun read(id: String, bytes: ByteArray) = JsonObject(bytesFields(bytes) + ("sessionId" to JsonPrimitive(id)))

    private fun bytesFields(bytes: ByteArray) = buildJsonObject {
        put("bytesRead", bytes.size)
        if (bytes.isNotEmpty()) {
            put("text", bytes.toString(Charsets.UTF_8))
            put("dataBase64", Base64.getEncoder().encodeToString(bytes))
        }
    }

    private fun services(id: String, values: List<ToolPkgBluetoothService>) = buildJsonObject {
        put("sessionId", id)
        put(
            "services",
            JsonArray(
                values.take(64).map { service ->
                    buildJsonObject {
                        put("uuid", service.uuid.toString())
                        put(
                            "characteristics",
                            JsonArray(
                                service.characteristics.entries.take(64).map { (uuid, properties) ->
                                    buildJsonObject {
                                        put("uuid", uuid.toString())
                                        put("properties", JsonArray(properties.map(::JsonPrimitive)))
                                    }
                                },
                            ),
                        )
                    }
                },
            ),
        )
    }

    private fun notifications(id: String, values: List<ToolPkgBluetoothNotice>) = buildJsonObject {
        put("sessionId", id)
        put(
            "notifications",
            JsonArray(
                values.map { notice ->
                    JsonObject(
                        bytesFields(notice.bytes) + mapOf(
                            "characteristicUuid" to JsonPrimitive(notice.characteristic.toString()),
                            "timestamp" to JsonPrimitive(notice.timestamp),
                        ),
                    )
                },
            ),
        )
    }

    private fun JsonObject.optional(name: String): JsonPrimitive? {
        val value = get(name) ?: return null
        if (value == JsonNull) return null
        return value as? JsonPrimitive ?: invalid()
    }

    private fun JsonObject.text(name: String) = optional(name)?.let { if (it.isString) it.content else invalid() }

    private fun JsonObject.flag(name: String) = optional(name)?.let { if (!it.isString) it.booleanOrNull ?: invalid() else invalid() }

    private fun JsonObject.number(name: String, default: Int, max: Int): Int =
        optional(name)?.let { it.content.toIntOrNull()?.takeIf { number -> number in 1..max } ?: invalid() } ?: default

    private fun JsonObject.target(service: String, characteristic: String) =
        ToolPkgBluetoothCharacteristic(uuid(text(service) ?: invalid()), uuid(text(characteristic) ?: invalid()))

    private fun uuid(text: String): UUID {
        bluetoothRequire(text.matches(uuidPattern), ToolPkgBluetoothProblem.INVALID_ARGUMENT)
        return UUID.fromString(text)
    }

    private fun JsonObject.payload(max: Int): ByteArray {
        val encoded = text("dataBase64")
        val bytes = if (encoded != null) {
            bluetoothRequire(encoded.length <= ((max + 2) / 3) * 4, ToolPkgBluetoothProblem.INVALID_ARGUMENT)
            try {
                Base64.getDecoder().decode(encoded)
            } catch (failure: IllegalArgumentException) {
                invalid()
            }
        } else {
            val value = text("text") ?: invalid()
            bluetoothRequire(value.length <= max, ToolPkgBluetoothProblem.INVALID_ARGUMENT)
            value.toByteArray(Charsets.UTF_8)
        }
        bluetoothRequire(bytes.size <= max, ToolPkgBluetoothProblem.INVALID_ARGUMENT)
        return bytes
    }

    private fun invalid(): Nothing = throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.INVALID_ARGUMENT)

    private val uuidPattern = Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")
}

internal fun safeBluetoothLabel(label: String): String =
    label.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }.trim().take(100)
