package com.cvapp.drive.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/*
 * A BLE serial dongle such as the Veepeak OBDCheck BLE: no PIN, no bonding,
 * connecting is enough (measured 2026-11-03).
 *
 * The serial stream is a write characteristic and one or more notify ones, usually
 * in service FFF0 (Veepeak: write FFF2, answers on FFF1). Dongles disagree on which
 * does what, so they are chosen by the properties each declares. The Veepeak also
 * declares a notify characteristic with the UUID 2902, which is really a
 * descriptor's and stays silent: picking it means connecting fine and then hearing
 * nothing, so it is skipped.
 *
 * Android runs one GATT operation at a time and reports each by callback; [gattOp]
 * waits for that callback before the next.
 *
 * Every way a connection can fail comes out as [LinkClosed]. A coroutine timeout would
 * not do: it is a kind of cancellation, and passes for the service being stopped.
 */

private val PREFERRED_SERVICES = listOf("fff0", "ffe0", "18f0")
private const val DESCRIPTOR_SHORT = "2902"
private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
private const val CHUNK = 20

private fun short(uuid: UUID) = uuid.toString().lowercase().substring(4, 8)

@SuppressLint("MissingPermission") // the service starts only once BLUETOOTH_CONNECT is granted
class BleLink(
    private val context: Context,
    private val address: String,
    /** Wait in the background until the dongle is heard, instead of trying now. */
    private val background: Boolean = false,
    private val waitMs: Long = 20_000,
) : BufferedLink() {
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
    private val opLock = Mutex()
    @Volatile private var pending: CompletableDeferred<Int>? = null
    private val connected = CompletableDeferred<Unit>()
    private val discovered = CompletableDeferred<Int>()

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected.completeExceptionally(LinkClosed("disconnected (status $status)"))
                discovered.completeExceptionally(LinkClosed("disconnected (status $status)"))
                pending?.completeExceptionally(LinkClosed("disconnected (status $status)"))
                markClosed()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            discovered.complete(status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            pending?.complete(status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pending?.complete(status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            feed(value)
        }

        @Deprecated("Android 12 and below")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                c.value?.let { feed(it.copyOf()) }
            }
        }
    }

    override suspend fun open() {
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter: BluetoothAdapter = manager?.adapter ?: throw LinkClosed("no Bluetooth on this phone")
        if (!adapter.isEnabled) throw LinkClosed("Bluetooth is off")
        val device: BluetoothDevice = adapter.getRemoteDevice(address)
        gatt = device.connectGatt(context, background, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw LinkClosed("refused by Android")
        try {
            withTimeoutOrNull(waitMs) { connected.await() } ?: throw LinkClosed("not in reach")
            val g = gatt!!
            if (!g.discoverServices()) throw LinkClosed("could not ask for the dongle's services")
            val status = withTimeoutOrNull(15_000) { discovered.await() } ?: throw LinkClosed("service discovery: no answer")
            if (status != BluetoothGatt.GATT_SUCCESS) throw LinkClosed("service discovery failed ($status)")
            val (write, notify) = choose(g.services) ?: throw LinkClosed("no serial-like characteristics on this device")
            writeChar = write
            writeType = if (write.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            for (c in notify) enableNotify(g, c)
        } catch (e: Exception) {
            close()
            throw if (e is LinkClosed || e is CancellationException) e else LinkClosed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun choose(services: List<BluetoothGattService>): Pair<BluetoothGattCharacteristic, List<BluetoothGattCharacteristic>>? {
        val ranked = services.sortedBy { PREFERRED_SERVICES.indexOf(short(it.uuid)).let { i -> if (i < 0) 99 else i } }
        for (service in ranked) {
            var write: BluetoothGattCharacteristic? = null
            val notify = mutableListOf<BluetoothGattCharacteristic>()
            for (c in service.characteristics) {
                val p = c.properties
                if (write == null && p and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                    write = c
                }
                if (p and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 &&
                    short(c.uuid) != DESCRIPTOR_SHORT) {
                    notify += c
                }
            }
            if (write != null && notify.isNotEmpty()) return write to notify
        }
        return null
    }

    private suspend fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
        g.setCharacteristicNotification(c, true)
        val descriptor = c.getDescriptor(CCCD) ?: return
        val value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        gattOp("enable notifications") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = value
                @Suppress("DEPRECATION")
                g.writeDescriptor(descriptor)
            }
        }
    }

    /** Start one GATT operation and wait for its callback. */
    private suspend fun gattOp(what: String, start: () -> Boolean) = opLock.withLock {
        val done = CompletableDeferred<Int>()
        pending = done
        try {
            if (!start()) throw LinkClosed("$what: refused by Android")
            val status = withTimeoutOrNull(5_000) { done.await() } ?: throw LinkClosed("$what: no answer")
            if (status != BluetoothGatt.GATT_SUCCESS) throw LinkClosed("$what failed ($status)")
        } finally {
            pending = null
        }
    }

    override suspend fun write(data: ByteArray) {
        if (closed) throw LinkClosed()
        val g = gatt ?: throw LinkClosed()
        val c = writeChar ?: throw LinkClosed()
        var i = 0
        while (i < data.size) {
            val chunk = data.copyOfRange(i, minOf(i + CHUNK, data.size))
            gattOp("write") {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(c, chunk, writeType) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    c.writeType = writeType
                    @Suppress("DEPRECATION")
                    c.value = chunk
                    @Suppress("DEPRECATION")
                    g.writeCharacteristic(c)
                }
            }
            i += CHUNK
        }
    }

    /** End a wait for the dongle, so that it can be tried directly. No effect once connected. */
    fun giveUp() {
        connected.completeExceptionally(LinkClosed("heard: trying directly"))
    }

    override suspend fun close() {
        markClosed()
        gatt?.let {
            try {
                it.disconnect()
            } catch (_: Exception) {
            }
            it.close()
        }
        gatt = null
    }
}
