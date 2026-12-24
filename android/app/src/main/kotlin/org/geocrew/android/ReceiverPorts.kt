package org.geocrew.android

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import org.geocrew.core.project.gnss.NoReceiver
import org.geocrew.core.project.gnss.ReceiverPort

// The lines to outside receivers (ADR 0025): Bluetooth's serial port, and a USB cable to one that is a serial port itself.

/** A receiver, or what may be one, to pick: [address] finds it again, [supported] says whether this app can speak to it. */
data class FoundReceiver(val kind: Receiver.Kind, val address: String, val name: String, val supported: Boolean = true)

/** Whether the app may speak to paired Bluetooth devices. */
internal fun mayBluetooth(context: Context): Boolean = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

/** The Bluetooth devices paired in the phone's settings that may be receivers; those that say they are headphones, a phone or a watch come last, for some receivers' modules say so too. */
@SuppressLint("MissingPermission") // mayBluetooth checks it
internal fun pairedReceivers(context: Context): List<FoundReceiver> {
    if (!mayBluetooth(context)) return emptyList()
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
    val paired = runCatching { adapter.bondedDevices }.getOrNull().orEmpty()
    return paired.filter { d -> d.type != BluetoothDevice.DEVICE_TYPE_LE }
        .map { d -> FoundReceiver(Receiver.Kind.BLUETOOTH, d.address, d.name?.takeIf(String::isNotBlank) ?: d.address) to (d.bluetoothClass?.majorDeviceClass in NOT_RECEIVERS) }
        .sortedWith(compareBy({ it.second }, { it.first.name })).map { it.first }
}

private val NOT_RECEIVERS = setOf(BluetoothClass.Device.Major.AUDIO_VIDEO, BluetoothClass.Device.Major.PHONE, BluetoothClass.Device.Major.WEARABLE, BluetoothClass.Device.Major.PERIPHERAL, BluetoothClass.Device.Major.IMAGING)

private val SERIAL_PORT: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

/** The serial port of the paired device at [address]. Blocking, some seconds when it is out of reach. */
@SuppressLint("MissingPermission") // mayBluetooth checks it
internal fun bluetoothPort(context: Context, address: String): ReceiverPort {
    if (!mayBluetooth(context)) throw NoReceiver(NoReceiver.Why.NOT_ALLOWED)
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw NoReceiver(NoReceiver.Why.NOT_SUPPORTED)
    if (!adapter.isEnabled) throw NoReceiver(NoReceiver.Why.BLUETOOTH_OFF)
    val device = adapter.bondedDevices.orEmpty().firstOrNull { it.address == address } ?: throw NoReceiver(NoReceiver.Why.GONE)
    // Another app's search slows a connection down until it fails; not all phones let this one stop it.
    runCatching { adapter.cancelDiscovery() }
    val socket = device.createRfcommSocketToServiceRecord(SERIAL_PORT)
    try {
        socket.connect()
    } catch (e: IOException) {
        runCatching { socket.close() }
        throw e
    }
    return BluetoothPort(socket)
}

private class BluetoothPort(private val socket: BluetoothSocket) : ReceiverPort {
    override val input: InputStream = socket.inputStream
    override fun write(bytes: ByteArray, length: Int) = socket.outputStream.run { write(bytes, 0, length); flush() }
    override fun close() = socket.close()
}

/** The serial devices on the phone's USB port; those of a kind this app has no words for are listed as not [FoundReceiver.supported]. */
internal fun usbReceivers(context: Context): List<FoundReceiver> {
    val devices = context.getSystemService(UsbManager::class.java)?.deviceList?.values.orEmpty()
    return devices.filter { d -> cdc(d) != null || d.vendorId in SERIAL_CHIPS }
        .map { FoundReceiver(Receiver.Kind.USB, usbAddress(it), it.productName?.takeIf(String::isNotBlank) ?: "USB %04X:%04X".format(it.vendorId, it.productId), cdc(it) != null) }
}

// FTDI, Silicon Labs, WCH and Prolific: chips with ways of their own.
private val SERIAL_CHIPS = setOf(0x0403, 0x10C4, 0x1A86, 0x067B)

private fun usbAddress(d: UsbDevice) = "%04x:%04x".format(d.vendorId, d.productId)

/** The USB device at [address], if it is plugged in. */
internal fun usbDevice(context: Context, address: String): UsbDevice? = context.getSystemService(UsbManager::class.java)?.deviceList?.values?.firstOrNull { usbAddress(it) == address }

/** The serial port of the USB device at [address] that speaks as USB's own rules for one say (CDC-ACM), at 115200 bits a second. */
internal fun usbPort(context: Context, address: String): ReceiverPort {
    val manager = context.getSystemService(UsbManager::class.java) ?: throw NoReceiver(NoReceiver.Why.NOT_SUPPORTED)
    val device = usbDevice(context, address) ?: throw NoReceiver(NoReceiver.Why.GONE)
    val (control, data) = cdc(device) ?: throw NoReceiver(NoReceiver.Why.NOT_SUPPORTED)
    if (!manager.hasPermission(device)) throw NoReceiver(NoReceiver.Why.NOT_ALLOWED)
    val line = manager.openDevice(device) ?: throw IOException("cannot open the USB device")
    val ends = (0 until data.endpointCount).map(data::getEndpoint).filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
    val from = ends.firstOrNull { it.direction == UsbConstants.USB_DIR_IN }
    val to = ends.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT }
    if (from == null || to == null || !line.claimInterface(control, true) || !line.claimInterface(data, true)) {
        line.close()
        throw IOException("the USB device lends no serial port")
    }
    // 115200 bits a second, eight at a time, one stop, no parity (SET_LINE_CODING); then that somebody is there (SET_CONTROL_LINE_STATE).
    line.controlTransfer(0x21, 0x20, 0, control.id, byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0, 0, 8), 7, 1_000)
    line.controlTransfer(0x21, 0x22, 3, control.id, null, 0, 1_000)
    return UsbPort(line, listOf(control, data), from, to) { usbDevice(context, address) != null }
}

/** The two interfaces of a CDC-ACM serial port: the one it is set by, and the one the data go through. */
private fun cdc(device: UsbDevice): Pair<UsbInterface, UsbInterface>? {
    val all = (0 until device.interfaceCount).map(device::getInterface)
    val control = all.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_COMM && it.interfaceSubclass == 2 } ?: return null
    return control to (all.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA && it.endpointCount >= 2 } ?: return null)
}

private class UsbPort(
    private val line: UsbDeviceConnection, private val taken: List<UsbInterface>, private val from: UsbEndpoint, private val to: UsbEndpoint, private val there: () -> Boolean,
) : ReceiverPort {
    @Volatile private var closed = false

    override val input: InputStream = object : InputStream() {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (!closed) {
                val n = line.bulkTransfer(from, b, off, len, 500)
                if (n > 0) return n
                // Nothing in that time, or pulled out: both say -1.
                if (n < 0 && !there()) return -1
            }
            return -1
        }
    }

    override fun write(bytes: ByteArray, length: Int) {
        var at = 0
        while (at < length) {
            val n = line.bulkTransfer(to, bytes, at, minOf(length - at, 1024), 1_000)
            if (n <= 0) throw IOException("the USB device takes no more")
            at += n
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        for (i in taken) runCatching { line.releaseInterface(i) }
        line.close()
    }
}
