package app.backseat.remote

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
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import app.backseat.protocol.BLE_FROM_PLAYER_UUID
import app.backseat.protocol.BLE_INFO_UUID
import app.backseat.protocol.BLE_SERVICE_UUID
import app.backseat.protocol.BLE_TO_PLAYER_UUID
import app.backseat.remote.ble.BleCentral
import app.backseat.remote.ble.BleConnection
import app.backseat.remote.ble.BleException
import app.backseat.remote.ble.BleFailure
import app.backseat.remote.ble.BleRadio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID

/*
 * The Android remote's Bluetooth LE central, on BluetoothLeScanner and BluetoothGatt: the counterpart
 * of the iPhone's CoreBluetoothCentral, and as thin. Every rule is in the common code (BluetoothFinder,
 * BluetoothLink); this turns the platform's callbacks into suspending calls and a channel. It has never
 * run on a phone; it has run between two API 36 emulators, whose virtual radios see each other.
 *
 * Only Android 12+ (API 31): BLUETOOTH_SCAN (never for location) and BLUETOOTH_CONNECT, asked for once
 * by the app. Below API 31, without Bluetooth LE, or without the permissions, the radio is Unsupported
 * or Unauthorized and nothing here touches Bluetooth.
 *
 * Threading: GATT callbacks are delivered on the main looper (connectGatt's Handler: "If null, callbacks
 * will happen on an un-specified background thread"), and scan and broadcast callbacks are handed to it,
 * the thread the view model and the common code run on. Nothing here is touched from another thread.
 *
 * The identifier is BluetoothDevice.getAddress(). The player advertises with a rotating private address,
 * so before bonding the address changes every few minutes. Once bonded, the stack resolves each new
 * private address with the player's key and reports the address the bond was made with (AOSP's
 * "pseudo address", btm_ble_addr.cc), so the address remembered after pairing (HostStore.pairedPlayer)
 * is the one later scans report. See the report's real-phone checklist.
 */

private val SERVICE = UUID.fromString(BLE_SERVICE_UUID)
private val INFO = UUID.fromString(BLE_INFO_UUID)
private val TO_PLAYER = UUID.fromString(BLE_TO_PLAYER_UUID)
private val FROM_PLAYER = UUID.fromString(BLE_FROM_PLAYER_UUID)

/** The client characteristic configuration descriptor, which switches notifications on. */
private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

private const val TAG = "Backseat"
private const val GATT_SUCCESS = 0

/** Asked for; Android 14+ asks for 517 at the first request whatever is given. */
private const val REQUESTED_MTU = 517

/**
 * How long a scan stays on after its last collector left. Android ignores an app that starts scans too
 * often (in AOSP, more than five starts in 30 s), and the finder starts one per attempt, every few
 * seconds while it fails; lingering keeps one scan running across attempts.
 */
private const val SCAN_LINGER_MS = 8_000L

/** The failure an operation's status means (`onCharacteristicRead`/`Write`, `onDescriptorWrite`). */
internal fun operationFailure(status: Int): BleFailure = when (status) {
    0x08 -> BleFailure.NotAuthorized // GATT_INSUFFICIENT_AUTHORIZATION: bonded, but not on the player's list
    0x05, // GATT_INSUFFICIENT_AUTHENTICATION
    0x0C, // ATT insufficient encryption key size
    0x0F, // GATT_INSUFFICIENT_ENCRYPTION
    0x89, // the stack's GATT_AUTH_FAIL: pairing declined, failed or timed out
    -> BleFailure.NotPaired
    else -> BleFailure.Failed
}

/** The failure a dropped connection means; its status is an HCI reason, where 0x08 is a timeout. */
internal fun disconnectFailure(status: Int): BleFailure = when (status) {
    0x05, // authentication failure
    0x06, // PIN or key missing: the player no longer has this phone's bond
    -> BleFailure.NotPaired
    else -> BleFailure.Failed
}

/** ATT_MTU − 3, which the player takes in one write, never more than 512 and never less than the default 20. */
internal fun fragmentFor(mtu: Int): Int = (mtu - 3).coerceIn(20, 512)

/** Bluetooth for the remote: Android 12+ with Bluetooth LE. */
fun bluetoothSupported(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 31 &&
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) &&
        context.getSystemService(BluetoothManager::class.java)?.adapter != null

/** The runtime permissions Bluetooth needs that are not granted yet; empty below Android 12. */
fun missingBluetoothPermissions(context: Context): List<String> {
    if (Build.VERSION.SDK_INT < 31) return emptyList()
    return listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        .filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
}

@SuppressLint("MissingPermission") // every Bluetooth call is made only while radio is On, which needs both permissions
class AndroidBleCentral(context: Context) : BleCentral {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val supported = bluetoothSupported(app)

    private val _radio = MutableStateFlow(BleRadio.Unknown)
    override val radio: StateFlow<BleRadio> = _radio.asStateFlow()

    private var started = false
    private val devices = mutableMapOf<String, BluetoothDevice>()
    private val connections = mutableMapOf<String, Connection>()
    private val scanners = mutableSetOf<SendChannel<String>>()
    private var scanning = false
    private val stopLater = Runnable { stopScan() }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = onMain { seen(result.device) }

        override fun onBatchScanResults(results: MutableList<ScanResult>) = onMain { results.forEach { seen(it.device) } }

        override fun onScanFailed(errorCode: Int) = onMain {
            Log.w(TAG, "ble scan failed: $errorCode")
            scanning = false
            // Ends this round of the finder's; it tries again in a moment.
            scanners.toList().forEach { it.close() }
        }
    }

    override fun start() {
        if (started) return
        started = true
        if (!supported) {
            _radio.value = BleRadio.Unsupported
            return
        }
        // A system broadcast: no export flag is needed, and refresh() reads the adapter itself anyway.
        app.registerReceiver(stateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        refresh()
    }

    /** Reads the permissions and the adapter again; the app calls it when it comes to the front. */
    fun refresh() {
        if (!started || !supported) return
        val now = when {
            missingBluetoothPermissions(app).isNotEmpty() -> BleRadio.Unauthorized
            adapter?.isEnabled == true -> BleRadio.On
            else -> BleRadio.Off
        }
        if (now != BleRadio.On) {
            // Turning off ends every connection and scan; the callbacks for them may never come.
            endAll("radio $now")
            main.removeCallbacks(stopLater)
            scanning = false
        }
        if (now != _radio.value) Log.i(TAG, "ble radio $now")
        _radio.value = now
        updateScan()
    }

    /** The app left the front: stop scanning now and end every connection (the view model has stopped). */
    fun pause() {
        stopScan()
        endAll("paused")
    }

    /** The app is gone. */
    fun close() {
        pause()
        if (started && supported) {
            try {
                app.unregisterReceiver(stateReceiver)
            } catch (e: IllegalArgumentException) {
                // not registered
            }
        }
    }

    override fun scan(): Flow<String> = callbackFlow {
        if (_radio.value != BleRadio.On) {
            close()
            return@callbackFlow
        }
        scanners += channel
        updateScan()
        launch {
            radio.first { it != BleRadio.On }
            channel.close()
        }
        awaitClose {
            scanners -= channel
            updateScan()
        }
    }

    private fun updateScan() {
        val wanted = scanners.isNotEmpty() && _radio.value == BleRadio.On
        if (wanted) {
            main.removeCallbacks(stopLater)
            if (!scanning) startScan()
        } else if (scanning) {
            main.removeCallbacks(stopLater)
            main.postDelayed(stopLater, SCAN_LINGER_MS)
        }
    }

    private fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: return
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(filters, settings, scanCallback)
            scanning = true
        } catch (e: RuntimeException) { // SecurityException, or the adapter turning off meanwhile
            Log.w(TAG, "ble scan: $e")
        }
    }

    private fun stopScan() {
        main.removeCallbacks(stopLater)
        if (!scanning) return
        scanning = false
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: RuntimeException) {
            // the adapter is off: the scan is gone already
        }
    }

    private fun seen(device: BluetoothDevice) {
        if (_radio.value != BleRadio.On) return
        val id = device.address
        devices[id] = device
        scanners.toList().forEach { it.trySend(id) }
    }

    private fun endAll(why: String) {
        connections.values.toList().forEach { it.disconnect(why) }
        connections.clear()
    }

    override suspend fun connect(peripheral: String): BleConnection {
        if (_radio.value != BleRadio.On) throw BleException(BleFailure.Failed, "Bluetooth is not on")
        val device = devices[peripheral]
            ?: peripheral.takeIf { BluetoothAdapter.checkBluetoothAddress(it) }?.let { adapter?.getRemoteDevice(it) }
            ?: throw BleException(BleFailure.Failed, "unknown peripheral")
        connections.remove(peripheral)?.disconnect("replaced")
        val connection = Connection(peripheral, device)
        connections[peripheral] = connection
        try {
            connection.open()
            return connection
        } catch (e: Throwable) {
            connection.disconnect("connect failed")
            if (e is CancellationException || e is BleException) throw e
            throw BleException(BleFailure.Failed, e.message ?: "connect failed")
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private enum class Op { Mtu, Discover, Read, Subscribe, Write }

    private class Pending(val op: Op, val result: CompletableDeferred<ByteArray?>)

    /** One connection; its own callback turns the GATT callbacks into the one pending operation's result. */
    private inner class Connection(override val peripheral: String, private val device: BluetoothDevice) : BleConnection {
        private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        override val notifications: ReceiveChannel<ByteArray> = incoming

        private var mtu = 23
        override val maxFragment: Int get() = fragmentFor(mtu)

        private var gatt: BluetoothGatt? = null
        private var connecting: CompletableDeferred<Unit>? = null
        private var pending: Pending? = null
        private var info: BluetoothGattCharacteristic? = null
        private var toPlayer: BluetoothGattCharacteristic? = null
        private var fromPlayer: BluetoothGattCharacteristic? = null
        private var connected = false
        private var ended = false

        /** Connects, asks for a larger MTU, then finds the service and its characteristics. */
        suspend fun open() {
            val ready = CompletableDeferred<Unit>()
            connecting = ready
            val g = try {
                // Deprecated in API 37 for connectGatt(BluetoothGattConnectionSettings, Executor, ...),
                // which API 31–36 do not have; this one (API 26) works on all of them.
                @Suppress("DEPRECATION")
                device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, main)
            } catch (e: SecurityException) {
                null
            } ?: throw BleException(BleFailure.Failed, "connectGatt refused")
            gatt = g
            ready.await() // never times out by itself: the finder's timeout cancels it
            // A refused MTU request is no failure: the default (20-byte fragments) still works.
            try {
                operation(Op.Mtu) { g.requestMtu(REQUESTED_MTU) }
            } catch (e: BleException) {
                if (ended) throw e
            }
            operation(Op.Discover) { g.discoverServices() }
            val service = g.getService(SERVICE) ?: throw BleException(BleFailure.Failed, "no Backseat service")
            info = service.getCharacteristic(INFO)
            toPlayer = service.getCharacteristic(TO_PLAYER)
            fromPlayer = service.getCharacteristic(FROM_PLAYER)
            if (info == null || toPlayer == null || fromPlayer == null) {
                throw BleException(BleFailure.Failed, "characteristics missing")
            }
            Log.i(TAG, "ble $peripheral open, mtu $mtu, bond ${device.bondState}")
        }

        override suspend fun readInfo(): ByteArray {
            val c = info ?: throw BleException(BleFailure.Failed, "not open")
            return operation(Op.Read) { gatt?.readCharacteristic(c) == true } ?: ByteArray(0)
        }

        /**
         * Notifications on, then the descriptor written. The descriptor needs an encrypted link: without a
         * bond the player answers "insufficient authentication", and Android's BluetoothGatt then asks
         * the stack to pair (the system's prompt) and writes again by itself, reporting only the last
         * answer; so this returns when pairing is over, as the port asks.
         */
        override suspend fun subscribe() {
            val g = gatt ?: throw BleException(BleFailure.Failed, "not open")
            val c = fromPlayer ?: throw BleException(BleFailure.Failed, "not open")
            val cccd = c.getDescriptor(CCCD) ?: throw BleException(BleFailure.Failed, "no notification descriptor")
            if (!g.setCharacteristicNotification(c, true)) throw BleException(BleFailure.Failed, "cannot enable notifications")
            operation(Op.Subscribe) { writeDescriptor(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) }
            Log.i(TAG, "ble $peripheral subscribed, bond ${device.bondState}")
        }

        override suspend fun write(fragment: ByteArray) {
            val g = gatt ?: throw BleException(BleFailure.Failed, "not open")
            val c = toPlayer ?: throw BleException(BleFailure.Failed, "not open")
            operation(Op.Write) { writeCharacteristic(g, c, fragment) }
        }

        override fun disconnect() = disconnect("disconnect")

        fun disconnect(why: String) {
            if (ended) return
            try {
                gatt?.disconnect()
            } catch (e: SecurityException) {
                // permission revoked: close() below releases it anyway
            }
            end(why, BleFailure.Failed)
        }

        /** The connection is over: the client is released, nothing more comes, every wait ends. Idempotent. */
        private fun end(why: String, failure: BleFailure) {
            if (ended) return
            ended = true
            Log.i(TAG, "ble $peripheral ended: $why")
            if (connections[peripheral] === this) connections.remove(peripheral)
            try {
                gatt?.close()
            } catch (e: SecurityException) {
                // nothing more to release
            }
            gatt = null
            val gone = BleException(failure, why)
            connecting?.completeExceptionally(gone)
            pending?.result?.completeExceptionally(gone)
            incoming.close()
        }

        /** Starts one operation and waits for its callback; the common code runs one at a time. */
        private suspend fun operation(op: Op, start: () -> Boolean): ByteArray? {
            if (ended) throw BleException(BleFailure.Failed, "not connected")
            val result = CompletableDeferred<ByteArray?>()
            val mine = Pending(op, result)
            pending = mine
            val began = try {
                start()
            } catch (e: SecurityException) {
                false
            }
            try {
                if (!began) throw BleException(BleFailure.Failed, "$op not started")
                return result.await()
            } finally {
                if (pending === mine) pending = null
            }
        }

        private fun finish(op: Op, status: Int, value: ByteArray? = null) {
            val p = pending?.takeIf { it.op == op } ?: return
            if (status == GATT_SUCCESS) {
                p.result.complete(value)
            } else {
                p.result.completeExceptionally(BleException(operationFailure(status), "$op failed: status $status"))
            }
        }

        // Every method is called on the main looper (the Handler given to connectGatt).
        private val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == GATT_SUCCESS) {
                    connected = true
                    connecting?.complete(Unit)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != GATT_SUCCESS) {
                    val failure = disconnectFailure(status)
                    end(if (connected) "disconnected: status $status" else "could not connect: status $status", failure)
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                // Also sent when the player asks for a new MTU: then there is no request to finish.
                if (status == GATT_SUCCESS) this@Connection.mtu = mtu
                finish(Op.Mtu, GATT_SUCCESS)
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = finish(Op.Discover, status)

            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
                if (c.uuid == INFO) finish(Op.Read, status, value.copyOf())
            }

            @Deprecated("Below API 33 only")
            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT < 33 && c.uuid == INFO) finish(Op.Read, status, c.value?.copyOf())
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                if (c.uuid == TO_PLAYER) finish(Op.Write, status)
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                if (d.uuid == CCCD) finish(Op.Subscribe, status)
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
                if (c.uuid == FROM_PLAYER && !ended) incoming.trySend(value.copyOf())
            }

            @Deprecated("Below API 33 only")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                val value = c.value
                if (Build.VERSION.SDK_INT < 33 && c.uuid == FROM_PLAYER && !ended && value != null) incoming.trySend(value.copyOf())
            }
        }
    }
}

/** With response. API 33 replaced the write that read the value from the characteristic object. */
@SuppressLint("MissingPermission")
private fun writeCharacteristic(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray): Boolean {
    val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    return if (Build.VERSION.SDK_INT >= 33) {
        g.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS
    } else {
        @Suppress("DEPRECATION")
        run {
            c.writeType = type
            c.value = value
            g.writeCharacteristic(c)
        }
    }
}

@SuppressLint("MissingPermission")
private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean =
    if (Build.VERSION.SDK_INT >= 33) {
        g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
    } else {
        @Suppress("DEPRECATION")
        run {
            d.value = value
            g.writeDescriptor(d)
        }
    }
