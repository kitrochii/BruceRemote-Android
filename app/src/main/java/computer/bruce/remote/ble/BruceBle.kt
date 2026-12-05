// SPDX-License-Identifier: AGPL-3.0-only
@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
package computer.bruce.remote.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import computer.bruce.remote.protocol.*
import java.io.ByteArrayOutputStream
import java.util.UUID

/** All state and GATT operations are confined to main. One outstanding GATT write at a time. */
@SuppressLint("MissingPermission")
class BruceBle(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onState(state: State)
        fun onDevice(device: Device)
        fun onText(line: String)
        fun onPackets(packets: List<TftPacket>)
        fun onError(error: Error)
    }
    enum class State { IDLE, SCANNING, CONNECTING, DISCOVERING, READY, DISCONNECTED }
    enum class Error { PERMISSION, BLUETOOTH_OFF, SCAN, CONNECTION, SERVICE, SUBSCRIPTION, WRITE, TIMEOUT }
    data class Device(val address: String, val name: String, val rssi: Int)

    private val handler = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var gatt: BluetoothGatt? = null
    private var scanner: BluetoothLeScanner? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var mtu = 23
    private val queue = ArrayDeque<ByteArray>()
    private var writing = false
    private var writeAttempts = 0
    private var nextWriteAt = 0L
    private var state = State.IDLE
    val ready get() = state == State.READY
    var deviceName: String? = null
        private set
    private val demuxer = TftDemuxer()
    private val textLine = ByteArrayOutputStream()
    private val seen = mutableMapOf<String, Device>()
    private val setupTimeout = Runnable { fail(Error.TIMEOUT) }
    private val writeTimeout = Runnable { fail(Error.WRITE) }
    private val scanTimeout = Runnable { stopScan() }

    fun permitted(): Boolean {
        val permissions = if (Build.VERSION.SDK_INT >= 31)
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        return permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun update(value: State) { state = value; listener.onState(value) }

    fun scan() {
        if (!permitted()) { listener.onError(Error.PERMISSION); return }
        if (adapter?.isEnabled != true) { listener.onError(Error.BLUETOOTH_OFF); return }
        if (gatt != null) return
        stopScan()
        seen.clear()
        try {
            scanner = adapter?.bluetoothLeScanner
            update(State.SCANNING)
            scanner?.startScan(null, ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
            handler.postDelayed(scanTimeout, 15_000)
        } catch (_: SecurityException) { fail(Error.PERMISSION) }
    }

    fun stopScan() {
        handler.removeCallbacks(scanTimeout)
        try { scanner?.stopScan(scanCallback) } catch (_: SecurityException) { }
        scanner = null
        if (state == State.SCANNING) update(State.IDLE)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handler.post {
                if (state != State.SCANNING) return@post
                if (!permitted()) { fail(Error.PERMISSION); return@post }
                val name = result.scanRecord?.deviceName ?: result.device.name ?: ""
                // Current Bruce advertising is often truncated to "Bruc", with no service UUID.
                val services = result.scanRecord?.serviceUuids?.map { it.uuid }.orEmpty()
                if (!name.startsWith("bruc", true) && SERIAL_SERVICE !in services && NUS_SERVICE !in services)
                    return@post
                val device = Device(result.device.address, name.ifBlank { "Bruce" }, result.rssi)
                if (seen[device.address] != device) {
                    seen[device.address] = device
                    listener.onDevice(device)
                }
            }
        }
        override fun onScanFailed(errorCode: Int) { handler.post { fail(Error.SCAN) } }
    }

    fun connect(device: Device) {
        if (!permitted()) { listener.onError(Error.PERMISSION); return }
        disconnect()
        deviceName = device.name
        update(State.CONNECTING)
        handler.postDelayed(setupTimeout, 20_000)
        try {
            gatt = adapter?.getRemoteDevice(device.address)
                ?.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) fail(Error.CONNECTION)
        } catch (_: SecurityException) { fail(Error.PERMISSION) }
          catch (_: IllegalArgumentException) { fail(Error.CONNECTION) }
    }

    fun disconnect() {
        stopScan()
        handler.removeCallbacksAndMessages(null)
        val old = gatt
        gatt = null
        writeChar = null
        notifyChar = null
        queue.clear()
        writing = false
        writeAttempts = 0
        nextWriteAt = 0L
        mtu = 23
        demuxer.reset()
        textLine.reset()
        try { old?.disconnect(); old?.close() } catch (_: SecurityException) { }
        update(State.DISCONNECTED)
    }

    private fun fail(error: Error) {
        disconnect()
        listener.onError(error)
    }

    private inline fun current(g: BluetoothGatt, crossinline action: () -> Unit) {
        handler.post {
            if (gatt === g) {
                try { action() } catch (_: SecurityException) { fail(Error.PERMISSION) }
            }
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = current(g) {
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                fail(Error.CONNECTION)
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                update(State.DISCOVERING)
                // Discover first; MTU negotiation is optional and is never a readiness prerequisite.
                if (!g.discoverServices()) fail(Error.SERVICE)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = current(g) {
            if (status != BluetoothGatt.GATT_SUCCESS) { fail(Error.SERVICE); return@current }
            val serial = g.getService(SERIAL_SERVICE)?.getCharacteristic(SERIAL_CHAR)
            val nus = g.getService(NUS_SERVICE)
            if (serial != null) {
                writeChar = serial
                notifyChar = serial
            } else {
                writeChar = nus?.getCharacteristic(NUS_RX)
                notifyChar = nus?.getCharacteristic(NUS_TX)
            }
            val tx = notifyChar
            val rx = writeChar
            if (tx == null || rx == null ||
                rx.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) == 0) {
                fail(Error.SERVICE); return@current
            }
            val descriptor = tx.getDescriptor(CCCD)
            if (descriptor == null || !g.setCharacteristicNotification(tx, true)) {
                fail(Error.SUBSCRIPTION); return@current
            }
            val value = if (tx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            val accepted = if (Build.VERSION.SDK_INT >= 33)
                g.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            else { descriptor.value = value; g.writeDescriptor(descriptor) }
            if (!accepted) fail(Error.SUBSCRIPTION)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = current(g) {
            if (descriptor.uuid != CCCD) return@current
            if (status != BluetoothGatt.GATT_SUCCESS) { fail(Error.SUBSCRIPTION); return@current }
            // No other GATT operations are issued until the MTU callback or fallback.
            if (!g.requestMtu(247)) becomeReady()
            else handler.postDelayed(mtuFallback, 1_500)
        }

        override fun onMtuChanged(g: BluetoothGatt, value: Int, status: Int) = current(g) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = value.coerceIn(23, 517)
            handler.removeCallbacks(mtuFallback)
            if (!ready) becomeReady()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) = current(g) {
            if (!writing) return@current
            handler.removeCallbacks(writeTimeout)
            if (status != BluetoothGatt.GATT_SUCCESS) { fail(Error.WRITE); return@current }
            if (queue.isNotEmpty()) queue.removeFirst()
            writing = false
            writeAttempts = 0
            nextWriteAt = SystemClock.elapsedRealtime() + 40
            handler.postDelayed({ drain() }, 40)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            val copy = value.copyOf()
            current(g) { if (characteristic.uuid == notifyChar?.uuid) receive(copy) }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                val copy = characteristic.value?.copyOf() ?: return
                current(g) { if (characteristic.uuid == notifyChar?.uuid) receive(copy) }
            }
        }
    }

    private val mtuFallback = Runnable { if (gatt != null && !ready) becomeReady() }

    private fun becomeReady() {
        handler.removeCallbacks(setupTimeout)
        update(State.READY)
    }

    fun send(command: BruceCommand, echo: Boolean = true): Boolean {
        if (!ready) return false
        val line = command.line.trimEnd('\n', '\r')
        // A terminal submission is exactly one command; no accidental multi-line injection.
        if (line.isBlank() || '\n' in line || '\r' in line || line.toByteArray().size > 4096) return false
        val bytes = "$line\n".toByteArray(Charsets.UTF_8)
        if (queue.size + (bytes.size + mtu - 4) / (mtu - 3) > 256) {
            listener.onError(Error.WRITE); return false
        }
        bytes.asList().chunked(mtu - 3).forEach { queue.addLast(it.toByteArray()) }
        if (echo) listener.onText("> $line")
        drain()
        return true
    }

    private fun drain() {
        val g = gatt ?: return
        val ch = writeChar ?: return
        if (!ready || writing || queue.isEmpty()) return
        val wait = nextWriteAt - SystemClock.elapsedRealtime()
        if (wait > 0) { handler.postDelayed({ drain() }, wait); return }
        val type = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val bytes = queue.first()
        val accepted = try {
            if (Build.VERSION.SDK_INT >= 33)
                g.writeCharacteristic(ch, bytes, type) == BluetoothStatusCodes.SUCCESS
            else { ch.writeType = type; ch.value = bytes; g.writeCharacteristic(ch) }
        } catch (_: SecurityException) { fail(Error.PERMISSION); return }
        if (accepted) {
            writing = true
            handler.postDelayed(writeTimeout, 5_000)
        } else if (++writeAttempts < 4) {
            handler.postDelayed({ drain() }, 100)
        } else fail(Error.WRITE)
    }

    private fun receive(data: ByteArray) {
        val result = demuxer.consume(data)
        if (result.packets.isNotEmpty()) listener.onPackets(result.packets)
        for (byte in result.text) {
            if (byte == 10.toByte()) {
                listener.onText(textLine.toByteArray().toString(Charsets.UTF_8).trimEnd('\r'))
                textLine.reset()
            } else {
                textLine.write(byte.toInt())
                // A faulty device must not grow the line buffer indefinitely.
                if (textLine.size() >= 8192) {
                    listener.onText(textLine.toByteArray().toString(Charsets.UTF_8))
                    textLine.reset()
                }
            }
        }
    }

    companion object {
        val SERIAL_SERVICE: UUID = UUID.fromString("4371EC0B-3D43-49F9-B731-7C72A4A7BB91")
        val SERIAL_CHAR: UUID = UUID.fromString("D555ED97-BF2A-4F46-B3EB-D1FCDD7325E9")
        val NUS_SERVICE: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_RX: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_TX: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
