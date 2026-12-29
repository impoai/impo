@file:Suppress("DEPRECATION")

package ai.impo.nativebridge

import ai.impo.client.GadgetBle
import ai.impo.client.GadgetSetupException
import ai.impo.client.GadgetSetupIssue
import ai.impo.client.GadgetSetupTransport
import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal enum class GadgetBluetoothAccess { READY, UNAVAILABLE, PERMISSION, BLUETOOTH_OFF, LOCATION_OFF }

internal data class NearbyGadget(
    val address: String,
    val device: BluetoothDevice,
    val name: String?,
    val isSetUp: Boolean,
    val signal: Int,
)

@SuppressLint("MissingPermission")
internal class AndroidGadgetBluetooth(private val context: Context) {
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    val needsNearbyPermission: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun permissions(): Array<String> = if (needsNearbyPermission) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun access(): GadgetBluetoothAccess {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE))
            return GadgetBluetoothAccess.UNAVAILABLE
        val bluetooth = adapter ?: return GadgetBluetoothAccess.UNAVAILABLE
        if (permissions().any { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED })
            return GadgetBluetoothAccess.PERMISSION
        if (!bluetooth.isEnabled) return GadgetBluetoothAccess.BLUETOOTH_OFF
        if (!needsNearbyPermission && context.getSystemService(LocationManager::class.java)?.isLocationEnabled != true)
            return GadgetBluetoothAccess.LOCATION_OFF
        return GadgetBluetoothAccess.READY
    }

    fun nearby() = callbackFlow {
        if (access() != GadgetBluetoothAccess.READY) throw bluetoothFailure()
        val scanner = adapter?.bluetoothLeScanner ?: throw bluetoothFailure()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord ?: return
                val configured = record.getManufacturerSpecificData(0xFFFF)?.firstOrNull() == 1.toByte()
                val name = record.deviceName?.filterNot(Char::isISOControl)?.trim()?.takeIf { it.isNotEmpty() }
                trySend(NearbyGadget(result.device.address, result.device, name, configured, result.rssi))
            }

            override fun onScanFailed(errorCode: Int) {
                close(bluetoothFailure())
            }
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(GadgetBle.service)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(listOf(filter), settings, callback)
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }

    suspend fun connect(gadget: NearbyGadget): GadgetSetupTransport {
        if (access() != GadgetBluetoothAccess.READY) throw bluetoothFailure()
        val link = AndroidGadgetLink()
        try {
            val gatt = gadget.device.connectGatt(
                context, false, link.callback, BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, Handler(Looper.getMainLooper()),
            ) ?: throw bluetoothFailure()
            link.gatt = gatt
            link.prepare()
            return link
        } catch (failure: Exception) {
            link.close()
            throw failure
        }
    }
}

@SuppressLint("MissingPermission")
private class AndroidGadgetLink : GadgetSetupTransport {
    private val events = Channel<ByteArray>(512)
    override val packets = events
    private val connected = CompletableDeferred<Unit>()
    private val negotiatedMtu = CompletableDeferred<Int>()
    private val services = CompletableDeferred<Unit>()
    private val notifications = CompletableDeferred<Unit>()
    private var writeResult: CompletableDeferred<Unit>? = null
    private lateinit var command: BluetoothGattCharacteristic

    var gatt: BluetoothGatt? = null
    override var writeLength = 20
        private set

    val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                connected.complete(Unit)
            } else if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                fail()
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            negotiatedMtu.complete(if (status == BluetoothGatt.GATT_SUCCESS) mtu else 23)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            services.finish(status)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == cccd && descriptor.characteristic.uuid == eventUuid) notifications.finish(status)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (characteristic.uuid == commandUuid) writeResult?.finish(status)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            receive(characteristic, value)
        }

        @Deprecated("Used on Android 12 and earlier")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            characteristic.value?.let { receive(characteristic, it.copyOf()) }
        }

        private fun receive(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == eventUuid && !events.trySend(value).isSuccess) fail()
        }
    }

    suspend fun prepare() {
        val gatt = gatt ?: throw bluetoothFailure()
        connected.await()
        if (gatt.requestMtu(185)) {
            val mtu = withTimeoutOrNull(3_000) { negotiatedMtu.await() } ?: 23
            writeLength = (mtu - 3).coerceAtLeast(20)
        }
        if (!gatt.discoverServices()) throw bluetoothFailure()
        services.await()
        val service = gatt.getService(serviceUuid) ?: throw bluetoothFailure()
        command = service.getCharacteristic(commandUuid) ?: throw bluetoothFailure()
        val event = service.getCharacteristic(eventUuid) ?: throw bluetoothFailure()
        val descriptor = event.getDescriptor(cccd) ?: throw bluetoothFailure()
        if (!gatt.setCharacteristicNotification(event, true)) throw bluetoothFailure()
        val value = if (event.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        } else {
            descriptor.value = value
            gatt.writeDescriptor(descriptor)
        }
        if (!accepted) throw bluetoothFailure()
        notifications.await()
    }

    override suspend fun write(packet: ByteArray) {
        val gatt = gatt ?: throw bluetoothFailure()
        val result = CompletableDeferred<Unit>()
        writeResult = result
        try {
            val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(command, packet, type) == BluetoothStatusCodes.SUCCESS
            } else {
                command.writeType = type
                command.value = packet
                gatt.writeCharacteristic(command)
            }
            if (!accepted) throw bluetoothFailure()
            withTimeoutOrNull(5_000) { result.await() } ?: throw bluetoothFailure()
        } finally {
            writeResult = null
        }
    }

    override fun close() {
        val link = gatt
        gatt = null
        events.cancel()
        runCatching { link?.disconnect() }
        runCatching { link?.close() }
    }

    private fun fail() {
        val failure = bluetoothFailure()
        connected.completeExceptionally(failure)
        negotiatedMtu.completeExceptionally(failure)
        services.completeExceptionally(failure)
        notifications.completeExceptionally(failure)
        writeResult?.completeExceptionally(failure)
        events.close(failure)
    }

    private fun CompletableDeferred<Unit>.finish(status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) complete(Unit) else completeExceptionally(bluetoothFailure())
    }

    companion object {
        private val serviceUuid = UUID.fromString(GadgetBle.service)
        private val commandUuid = UUID.fromString(GadgetBle.command)
        private val eventUuid = UUID.fromString(GadgetBle.event)
        private val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}

private fun bluetoothFailure() = GadgetSetupException(GadgetSetupIssue.CONNECTION)
