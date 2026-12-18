package io.zer0.muse.data.plugin

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import io.zer0.common.Logger
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TAG = "ToolPkgBluetooth"

// The bridge checks CONNECT and the foreground lease before calling the adapter and while a link is open.
@SuppressLint("MissingPermission")
internal class ToolPkgAndroidBluetooth(context: Context) : ToolPkgBluetoothAdapter {
    private val app = context.applicationContext
    private val adapter: BluetoothAdapter?
        get() = app.getSystemService(BluetoothManager::class.java)?.adapter

    override fun supported() = adapter != null
    override fun permitted() = Build.VERSION.SDK_INT < 31 ||
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    override fun state() = when (adapter?.state) {
        null -> ToolPkgBluetoothState.UNSUPPORTED
        BluetoothAdapter.STATE_OFF -> ToolPkgBluetoothState.OFF
        BluetoothAdapter.STATE_TURNING_ON -> ToolPkgBluetoothState.TURNING_ON
        BluetoothAdapter.STATE_ON -> ToolPkgBluetoothState.ON
        BluetoothAdapter.STATE_TURNING_OFF -> ToolPkgBluetoothState.TURNING_OFF
        else -> ToolPkgBluetoothState.UNKNOWN
    }

    override fun bonded(): List<ToolPkgBluetoothDevice> =
        adapter?.bondedDevices.orEmpty().asSequence().filter { it.bondState == BluetoothDevice.BOND_BONDED }
            .map { device ->
                ToolPkgBluetoothDevice(
                    device.address,
                    device.name,
                    when (device.type) {
                        BluetoothDevice.DEVICE_TYPE_CLASSIC -> ToolPkgBluetoothDeviceType.CLASSIC
                        BluetoothDevice.DEVICE_TYPE_LE -> ToolPkgBluetoothDeviceType.LE
                        BluetoothDevice.DEVICE_TYPE_DUAL -> ToolPkgBluetoothDeviceType.DUAL
                        else -> ToolPkgBluetoothDeviceType.UNKNOWN
                    },
                )
            }.sortedWith(compareBy({ it.name.orEmpty() }, { it.key })).take(100).toList()

    override fun stillBonded(device: ToolPkgBluetoothDevice): Boolean =
        adapter?.getRemoteDevice(device.key)?.bondState == BluetoothDevice.BOND_BONDED

    override fun link(device: ToolPkgBluetoothDevice, mode: ToolPkgBluetoothMode, uuid: UUID?): ToolPkgBluetoothLink {
        val bonded = adapter?.getRemoteDevice(device.key)?.takeIf { it.bondState == BluetoothDevice.BOND_BONDED }
            ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.NOT_BONDED)
        return when (mode) {
            ToolPkgBluetoothMode.CLASSIC -> {
                bluetoothRequire(device.type != ToolPkgBluetoothDeviceType.LE, ToolPkgBluetoothProblem.NOT_SUPPORTED)
                AndroidClassicLink(bonded.createRfcommSocketToServiceRecord(uuid ?: SPP))
            }
            ToolPkgBluetoothMode.BLE -> {
                bluetoothRequire(
                    app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) &&
                        device.type != ToolPkgBluetoothDeviceType.CLASSIC,
                    ToolPkgBluetoothProblem.NOT_SUPPORTED,
                )
                AndroidBleLink(app, bonded)
            }
        }
    }

    companion object {
        private val SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
    }
}

@SuppressLint("MissingPermission")
private class AndroidClassicLink(private val socket: BluetoothSocket) : ToolPkgClassicLink {
    private val closed = AtomicBoolean()
    override val disconnected = CompletableDeferred<Unit>()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
    private val received = Channel<ByteArray>(8)
    private var remainder = ByteArray(0)

    override suspend fun connect() {
        blocking { socket.connect() }
        io.launch {
            try {
                val input = socket.inputStream
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    // A full application buffer cannot delay observing loss of the remote link.
                    if (received.trySend(buffer.copyOf(count)).isFailure) break
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IOException) {
                if (!closed.get()) Logger.w(TAG, "Bluetooth socket read ended")
            } catch (failure: SecurityException) {
                if (!closed.get()) Logger.w(TAG, "Bluetooth socket access ended")
            } finally {
                close()
            }
        }
    }

    override suspend fun send(bytes: ByteArray) = blocking {
        socket.outputStream.write(bytes)
        socket.outputStream.flush()
    }

    override suspend fun read(maxBytes: Int): ByteArray {
        val chunk = remainder.takeIf { it.isNotEmpty() } ?: received.receiveCatching().getOrNull()
            ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.DISCONNECTED)
        val size = minOf(maxBytes, chunk.size)
        remainder = chunk.copyOfRange(size, chunk.size)
        return chunk.copyOf(size)
    }

    private suspend fun <T> blocking(action: () -> T): T = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { close() }
        // Closing the socket also unblocks a native connect or write when Android ignores thread interruption.
        val work = io.launch {
            try {
                continuation.resume(action())
            } catch (failure: Exception) {
                continuation.resumeWithException(failure)
            }
        }
        work.invokeOnCompletion { failure ->
            if (failure != null && continuation.isActive) {
                continuation.resumeWithException(ToolPkgBluetoothException(ToolPkgBluetoothProblem.DISCONNECTED))
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        disconnected.complete(Unit)
        received.cancel()
        io.cancel()
        runCatching { socket.close() }.onFailure { Logger.w(TAG, "Bluetooth socket was already unavailable during close") }
    }
}

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
private class AndroidBleLink(private val context: Context, private val device: BluetoothDevice) : ToolPkgBleLink {
    private sealed interface Event {
        val status: Int
        data class Services(override val status: Int) : Event
        data class Read(val characteristic: BluetoothGattCharacteristic, val bytes: ByteArray, override val status: Int) : Event
        data class Write(val characteristic: BluetoothGattCharacteristic, override val status: Int) : Event
        data class Descriptor(val descriptor: BluetoothGattDescriptor, override val status: Int) : Event
    }

    private class Pending(val matches: (Event) -> Boolean, val accept: (Event) -> Unit) {
        val result = CompletableDeferred<Event>()
    }

    private val closed = AtomicBoolean()
    private val gatt = AtomicReference<BluetoothGatt?>()
    private val ready = CompletableDeferred<Unit>()
    override val disconnected = CompletableDeferred<Unit>()
    private val pending = AtomicReference<Pending?>()
    private val notificationLock = java.util.concurrent.locks.ReentrantLock()
    private val subscriptions = mutableSetOf<ToolPkgBluetoothCharacteristic>()
    private val notices = ArrayDeque<Pair<ToolPkgBluetoothCharacteristic, ToolPkgBluetoothNotice>>()
    private var discovered = false

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            when {
                status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED -> close()
                state == BluetoothProfile.STATE_CONNECTED -> ready.complete(Unit)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = event(Event.Services(status))
        override fun onServiceChanged(g: BluetoothGatt) = close()

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            event(Event.Read(c, value.copyOf(), status))

        @Deprecated("Called by Android before API 33")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) event(Event.Read(c, c.value?.copyOf() ?: ByteArray(0), status))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = event(Event.Write(c, status))

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = event(Event.Descriptor(d, status))

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = notify(c, value)

        @Deprecated("Called by Android before API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) c.value?.let { notify(c, it) }
        }
    }

    override suspend fun connect() {
        requireOpen()
        val next = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.TRANSPORT)
        gatt.set(next)
        if (closed.get()) gatt.getAndSet(null)?.let(::closeGatt)
        select {
            disconnected.onAwait { throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.DISCONNECTED) }
            ready.onAwait { requireOpen() }
        }
    }

    override suspend fun services(): List<ToolPkgBluetoothService> {
        val active = activeGatt()
        discover(active)
        return active.services.map { service ->
            ToolPkgBluetoothService(service.uuid, service.characteristics.associate { it.uuid to properties(it.properties) })
        }
    }

    override suspend fun read(target: ToolPkgBluetoothCharacteristic): ByteArray {
        val active = activeGatt()
        val characteristic = characteristic(active, target)
        bluetoothRequire(
            characteristic.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0,
            ToolPkgBluetoothProblem.UNSUPPORTED_OPERATION,
        )
        val response = transact({ it is Event.Read && it.characteristic === characteristic }) {
            active.readCharacteristic(characteristic)
        }
        return (response as? Event.Read)?.bytes ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.TRANSPORT)
    }

    override suspend fun write(target: ToolPkgBluetoothCharacteristic, bytes: ByteArray) {
        val active = activeGatt()
        val characteristic = characteristic(active, target)
        val type = when {
            characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 ->
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 ->
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else -> throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.UNSUPPORTED_OPERATION)
        }
        transact({ it is Event.Write && it.characteristic === characteristic }) {
            if (Build.VERSION.SDK_INT >= 33) {
                active.writeCharacteristic(characteristic, bytes, type) == BluetoothStatusCodes.SUCCESS
            } else {
                characteristic.writeType = type
                characteristic.value = bytes
                active.writeCharacteristic(characteristic)
            }
        }
    }

    override suspend fun subscribe(target: ToolPkgBluetoothCharacteristic, enable: Boolean) {
        val active = activeGatt()
        val characteristic = characteristic(active, target)
        val value = when {
            !enable -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 ->
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            characteristic.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 ->
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            else -> throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.UNSUPPORTED_OPERATION)
        }
        val descriptor = characteristic.getDescriptor(CCCD)
            ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.UNSUPPORTED_OPERATION)
        val alreadyEnabled = synchronized(notificationLock) { target in subscriptions }
        if (enable == alreadyEnabled) return
        bluetoothRequire(active.setCharacteristicNotification(characteristic, enable), ToolPkgBluetoothProblem.TRANSPORT)
        transact(
            matches = { it is Event.Descriptor && it.descriptor === descriptor },
            accept = {
                synchronized(notificationLock) {
                    if (enable && !closed.get()) subscriptions.add(target)
                    if (!enable) {
                        subscriptions.remove(target)
                        notices.removeAll { it.first == target }
                    }
                }
            },
        ) {
            if (Build.VERSION.SDK_INT >= 33) {
                active.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            } else {
                descriptor.value = value
                active.writeDescriptor(descriptor)
            }
        }
    }

    override fun notifications(limit: Int): List<ToolPkgBluetoothNotice> = synchronized(notificationLock) {
        List(minOf(notices.size, limit)) { notices.removeFirst().second }
    }

    private suspend fun discover(active: BluetoothGatt) {
        if (discovered) return
        transact({ it is Event.Services }) { active.discoverServices() }
        discovered = true
    }

    private suspend fun characteristic(active: BluetoothGatt, target: ToolPkgBluetoothCharacteristic): BluetoothGattCharacteristic {
        discover(active)
        val candidates = active.services.filter { it.uuid == target.service }.flatMap { service ->
            service.characteristics.filter { it.uuid == target.characteristic }
        }
        return candidates.singleOrNull() ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.INVALID_ARGUMENT)
    }

    private suspend fun transact(matches: (Event) -> Boolean, accept: (Event) -> Unit = {}, start: () -> Boolean): Event {
        requireOpen()
        val operation = Pending(matches, accept)
        bluetoothRequire(pending.compareAndSet(null, operation), ToolPkgBluetoothProblem.BUSY)
        try {
            requireOpen()
            bluetoothRequire(start(), ToolPkgBluetoothProblem.TRANSPORT)
            val response = select {
                disconnected.onAwait { throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.DISCONNECTED) }
                operation.result.onAwait { it }
            }
            bluetoothRequire(response.status == BluetoothGatt.GATT_SUCCESS, ToolPkgBluetoothProblem.TRANSPORT)
            return response
        } finally {
            pending.compareAndSet(operation, null)
        }
    }

    private fun event(event: Event) {
        val operation = pending.get() ?: return
        if (closed.get() || !operation.matches(event) || !pending.compareAndSet(operation, null)) return
        if (event.status == BluetoothGatt.GATT_SUCCESS) operation.accept(event)
        operation.result.complete(event)
    }

    private fun notify(characteristic: BluetoothGattCharacteristic, bytes: ByteArray) {
        val target = ToolPkgBluetoothCharacteristic(characteristic.service.uuid, characteristic.uuid)
        synchronized(notificationLock) {
            if (closed.get() || target !in subscriptions || bytes.size > 512) return
            if (notices.size == 32) notices.removeFirst()
            notices.addLast(target to ToolPkgBluetoothNotice(characteristic.uuid, bytes.copyOf(), System.currentTimeMillis()))
        }
    }

    private fun requireOpen() = bluetoothRequire(!closed.get(), ToolPkgBluetoothProblem.DISCONNECTED)

    private fun activeGatt(): BluetoothGatt =
        gatt.get()?.takeUnless { closed.get() } ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.DISCONNECTED)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        disconnected.complete(Unit)
        synchronized(notificationLock) {
            subscriptions.clear()
            notices.clear()
        }
        gatt.getAndSet(null)?.let(::closeGatt)
    }

    private fun closeGatt(g: BluetoothGatt) {
        runCatching { g.close() }.onFailure { Logger.w(TAG, "Bluetooth GATT was already unavailable during close") }
    }

    companion object {
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val propertyNames = mapOf(
            BluetoothGattCharacteristic.PROPERTY_READ to "read",
            BluetoothGattCharacteristic.PROPERTY_WRITE to "write",
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE to "write_no_response",
            BluetoothGattCharacteristic.PROPERTY_NOTIFY to "notify",
            BluetoothGattCharacteristic.PROPERTY_INDICATE to "indicate",
        )

        private fun properties(flags: Int) = propertyNames.filterKeys { flags and it != 0 }.values.toList()
    }
}
