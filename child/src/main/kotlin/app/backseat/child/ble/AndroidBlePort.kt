package app.backseat.child.ble

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import app.backseat.protocol.BLE_FROM_PLAYER_UUID
import app.backseat.protocol.BLE_INFO_UUID
import app.backseat.protocol.BLE_SERVICE_UUID
import app.backseat.protocol.BLE_TO_PLAYER_UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * [BlePort] on Android's [BluetoothGattServer] and [android.bluetooth.le.BluetoothLeAdvertiser].
 * Kept thin: it translates callbacks into [BleEvent]s and calls into the system, nothing more.
 *
 * It serves while Bluetooth is on and both permissions (`BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`)
 * are granted: it follows Bluetooth being switched off and on by itself; a permission granted later
 * takes effect at the next [refresh]. Without Bluetooth hardware, with Bluetooth off, or without a
 * permission it does nothing, quietly. Every system call that can throw is guarded: nothing here can
 * stop the player.
 *
 * No characteristic or descriptor needs an encrypted link, so the system never asks to pair: who may
 * do what is [BleLink]'s to decide, from the remotes paired with a code.
 *
 * Callbacks come on Binder threads; state shared with the callers is guarded by [lock] or concurrent.
 */
class AndroidBlePort(private val context: Context, private val log: (String) -> Unit = {}) : BlePort {

    private val manager: BluetoothManager? = context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? get() = manager?.adapter

    private val lock = Any()
    private var onEvent: ((BleEvent) -> Unit)? = null
    private var server: BluetoothGattServer? = null
    private var fromPlayer: BluetoothGattCharacteristic? = null
    private var advertising: AdvertiseCallback? = null
    private var receiving = false

    @Volatile private var info = ByteArray(0)

    /** Connected phones, by address: the calls of [BlePort] name them by address only. */
    private val devices = ConcurrentHashMap<String, BluetoothDevice>()
    private val mtus = ConcurrentHashMap<String, Int>()

    /** Phones whose last write to the notify descriptor switched notifications on (to answer its reads). */
    private val notifying: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val _enabled = MutableStateFlow(isEnabled())

    /** Bluetooth is on, for the parent settings' "Turn on Bluetooth" row. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val adapterState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> {
                    _enabled.value = true
                    refresh()
                }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    _enabled.value = false
                    close(report = true)
                }
            }
        }
    }

    override fun start(onEvent: (BleEvent) -> Unit) {
        synchronized(lock) {
            this.onEvent = onEvent
            if (manager != null && !receiving) {
                // A system broadcast: delivered to a not-exported receiver too.
                ContextCompat.registerReceiver(
                    context, adapterState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                receiving = true
            }
        }
        refresh()
    }

    override fun stop() {
        synchronized(lock) {
            onEvent = null
            if (receiving) {
                context.unregisterReceiver(adapterState)
                receiving = false
            }
        }
        close(report = false)
    }

    /**
     * Starts serving if it can and is not already: after [start], when Bluetooth comes on, and whenever
     * a permission may have been granted (the app comes to the front).
     */
    fun refresh() {
        _enabled.value = isEnabled()
        synchronized(lock) {
            if (onEvent == null || server != null) return
            if (!isEnabled() || !granted(Manifest.permission.BLUETOOTH_CONNECT) || !granted(Manifest.permission.BLUETOOTH_ADVERTISE)) return
            open()
        }
    }

    // --- Server ---

    /** Under [lock], with Bluetooth on and both permissions. Advertising starts once the service is in. */
    private fun open() {
        val manager = manager ?: return
        val opened = try {
            manager.openGattServer(context, callback)
        } catch (e: SecurityException) {
            log("ble: cannot open the server: $e")
            null
        } ?: return
        val service = service()
        val added = try {
            opened.addService(service)
        } catch (e: SecurityException) {
            false
        }
        if (!added) {
            log("ble: cannot add the service")
            closeServer(opened)
            return
        }
        server = opened
        fromPlayer = service.getCharacteristic(FROM_PLAYER)
        log("ble: server open")
    }

    /** Stops advertising and closes the server; [report]s [BleEvent.Stopped] if one was open. */
    private fun close(report: Boolean) {
        val closed: BluetoothGattServer?
        val listener: ((BleEvent) -> Unit)?
        synchronized(lock) {
            stopAdvertising()
            closed = server
            server = null
            fromPlayer = null
            devices.clear()
            mtus.clear()
            notifying.clear()
            listener = onEvent
        }
        if (closed == null) return
        closeServer(closed)
        log("ble: server closed")
        if (report) listener?.invoke(BleEvent.Stopped)
    }

    private fun closeServer(server: BluetoothGattServer) {
        try {
            server.close()
        } catch (e: SecurityException) {
            log("ble: cannot close the server: $e")
        }
    }

    private fun service() = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
        addCharacteristic(
            BluetoothGattCharacteristic(INFO, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ),
        )
        addCharacteristic(
            BluetoothGattCharacteristic(
                TO_PLAYER,
                BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE,
            ),
        )
        addCharacteristic(
            BluetoothGattCharacteristic(
                FROM_PLAYER,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ,
            ).apply {
                addDescriptor(
                    BluetoothGattDescriptor(
                        CLIENT_CONFIG,
                        BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
                    ),
                )
            },
        )
    }

    // --- Advertising ---

    /** Under [lock]. (Re)starts advertising the service: connectable, low power, until stopped. */
    private fun startAdvertising() {
        stopAdvertising()
        if (server == null) return
        val advertiser = adapter?.bluetoothLeAdvertiser ?: return log("ble: this phone cannot advertise")
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false) // 31 bytes: the flags and the 128-bit UUID fit, a name would not
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(SERVICE))
            .build()
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) = log("ble: advertising")
            override fun onStartFailure(errorCode: Int) = log("ble: advertising failed: $errorCode")
        }
        try {
            advertiser.startAdvertising(settings, data, callback)
            advertising = callback
        } catch (e: SecurityException) {
            log("ble: cannot advertise: $e")
        } catch (e: IllegalStateException) {
            log("ble: cannot advertise: $e") // Bluetooth went off meanwhile
        }
    }

    /** Under [lock]. */
    private fun stopAdvertising() {
        val callback = advertising ?: return
        advertising = null
        try {
            adapter?.bluetoothLeAdvertiser?.stopAdvertising(callback)
        } catch (e: SecurityException) {
            log("ble: cannot stop advertising: $e")
        } catch (e: IllegalStateException) {
            // Bluetooth is off: advertising has stopped anyway.
        }
    }

    // --- BlePort ---

    override fun setInfo(value: ByteArray) {
        info = value
    }

    override fun notify(device: String, fragment: ByteArray): Boolean = synchronized(lock) {
        val server = server ?: return false
        val characteristic = fromPlayer ?: return false
        val target = devices[device] ?: return false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                server.notifyCharacteristicChanged(target, characteristic, false, fragment) == BluetoothStatusCodes.SUCCESS
            } else {
                // API 31-32 have only this overload; the value is read from the characteristic during
                // the call, and calls are serialized by [lock].
                @Suppress("DEPRECATION")
                characteristic.value = fragment
                @Suppress("DEPRECATION")
                server.notifyCharacteristicChanged(target, characteristic, false)
            }
        } catch (e: SecurityException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    // The error is "write not permitted" (ATT 0x03): a real one-byte ATT code that Android's and iOS's
    // centrals both report as a failed write (status 3 in onCharacteristicWrite and onDescriptorWrite,
    // CBATTError.writeNotPermitted in didWriteValueFor and didUpdateNotificationStateFor). Unlike the
    // "insufficient authentication / encryption" codes it never makes a central start system pairing,
    // and unlike GATT_FAILURE (0x101) it is not cut to another code on its way into one byte.
    override fun answer(device: String, requestId: Int, ok: Boolean) {
        respond(device, requestId, if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_WRITE_NOT_PERMITTED)
    }

    override fun fragmentSize(device: String): Int =
        ((mtus[device] ?: DEFAULT_MTU) - ATT_HEADER).coerceIn(DEFAULT_MTU - ATT_HEADER, MAX_ATTRIBUTE)

    override fun disconnect(device: String) {
        val target = devices[device] ?: return
        try {
            synchronized(lock) { server }?.cancelConnection(target)
        } catch (e: SecurityException) {
            log("ble: cannot disconnect: $e")
        }
    }

    // --- Callbacks ---

    private fun emit(event: BleEvent) {
        synchronized(lock) { onEvent }?.invoke(event)
    }

    private fun respond(device: String, requestId: Int, status: Int, offset: Int = 0, value: ByteArray? = null) {
        val target = devices[device] ?: return
        respond(target, requestId, status, offset, value)
    }

    private fun respond(device: BluetoothDevice, requestId: Int, status: Int, offset: Int = 0, value: ByteArray? = null) {
        try {
            synchronized(lock) { server }?.sendResponse(device, requestId, status, offset, value)
        } catch (e: SecurityException) {
            log("ble: cannot answer: $e")
        }
    }

    /** Answers a read of [value] at [offset]: the part from [offset] on (a long read comes in parts). */
    private fun respondRead(device: BluetoothDevice, requestId: Int, offset: Int, value: ByteArray) {
        if (offset > value.size) {
            respond(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
        } else {
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value.copyOfRange(offset, value.size))
        }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                synchronized(lock) { startAdvertising() }
            } else {
                log("ble: the service was not added: $status")
                close(report = true)
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            val address = device.address
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                devices[address] = device
                emit(BleEvent.Connected(address))
            } else {
                devices.remove(address)
                mtus.remove(address)
                notifying.remove(address)
                emit(BleEvent.Disconnected(address))
            }
            // A connection may end connectable advertising on some controllers: start it again, so a
            // second remote (or this one, after a drop) still finds the player.
            synchronized(lock) { startAdvertising() }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            mtus[device.address] = mtu
            emit(BleEvent.FragmentSizeChanged(device.address, fragmentSize(device.address)))
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid == INFO) {
                respondRead(device, requestId, offset, info)
            } else {
                respond(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED)
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            when {
                characteristic.uuid != TO_PLAYER ->
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED)
                // One write is one fragment: long (prepared) writes are not part of the link.
                preparedWrite || offset != 0 ->
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED)
                // A connection this server never saw begin (it was opened before the server) is no
                // phone of the link's: refused here, as the link would, since answer() could not reach it.
                !devices.containsKey(device.address) ->
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED)
                else -> emit(BleEvent.Written(device.address, requestId.takeIf { responseNeeded }, value ?: ByteArray(0)))
            }
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            if (descriptor.uuid == CLIENT_CONFIG) {
                val on = device.address in notifying
                respondRead(device, requestId, offset, if (on) NOTIFY_ON else NOTIFY_OFF)
            } else {
                respond(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED)
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (descriptor.uuid != CLIENT_CONFIG || preparedWrite || offset != 0 || value == null || value.size != 2) {
                if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED)
                return
            }
            if (!devices.containsKey(device.address)) { // as for a write
                if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED)
                return
            }
            // Bit 0: notifications. Indications (bit 1) are not offered.
            val on = value[0].toInt() and 0x01 != 0
            if (on) notifying += device.address else notifying -= device.address
            emit(BleEvent.Subscribed(device.address, requestId.takeIf { responseNeeded }, on))
        }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS) // nothing is ever queued: prepared writes are refused
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            emit(BleEvent.NotificationSent(device.address, status == BluetoothGatt.GATT_SUCCESS))
        }
    }

    private fun isEnabled(): Boolean = adapter?.isEnabled == true

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        val SERVICE: UUID = UUID.fromString(BLE_SERVICE_UUID)
        val INFO: UUID = UUID.fromString(BLE_INFO_UUID)
        val TO_PLAYER: UUID = UUID.fromString(BLE_TO_PLAYER_UUID)
        val FROM_PLAYER: UUID = UUID.fromString(BLE_FROM_PLAYER_UUID)

        /** The standard Client Characteristic Configuration descriptor. */
        val CLIENT_CONFIG: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val NOTIFY_ON = byteArrayOf(0x01, 0x00)
        val NOTIFY_OFF = byteArrayOf(0x00, 0x00)

        const val DEFAULT_MTU = 23
        const val ATT_HEADER = 3
        const val MAX_ATTRIBUTE = 512
    }
}
