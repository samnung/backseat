package app.backseat.remote

import app.backseat.protocol.BLE_FROM_PLAYER_UUID
import app.backseat.protocol.BLE_INFO_UUID
import app.backseat.protocol.BLE_SERVICE_UUID
import app.backseat.protocol.BLE_TO_PLAYER_UUID
import app.backseat.remote.ble.BleCentral
import app.backseat.remote.ble.BleConnection
import app.backseat.remote.ble.BleException
import app.backseat.remote.ble.BleFailure
import app.backseat.remote.ble.BleRadio
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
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
import platform.CoreBluetooth.CBATTErrorDomain
import platform.CoreBluetooth.CBATTErrorInsufficientAuthentication
import platform.CoreBluetooth.CBATTErrorInsufficientAuthorization
import platform.CoreBluetooth.CBATTErrorInsufficientEncryption
import platform.CoreBluetooth.CBATTErrorInsufficientEncryptionKeySize
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBCentralManagerOptionShowPowerAlertKey
import platform.CoreBluetooth.CBCharacteristic
import platform.CoreBluetooth.CBCharacteristicWriteWithResponse
import platform.CoreBluetooth.CBCharacteristicWriteWithoutResponse
import platform.CoreBluetooth.CBErrorDomain
import platform.CoreBluetooth.CBErrorEncryptionTimedOut
import platform.CoreBluetooth.CBErrorPeerRemovedPairingInformation
import platform.CoreBluetooth.CBManagerStatePoweredOff
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBManagerStateUnauthorized
import platform.CoreBluetooth.CBManagerStateUnsupported
import platform.CoreBluetooth.CBPeripheral
import platform.CoreBluetooth.CBPeripheralDelegateProtocol
import platform.CoreBluetooth.CBService
import platform.CoreBluetooth.CBUUID
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSLog
import platform.Foundation.NSNumber
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.darwin.NSObject
import platform.posix.memcpy

/*
 * The iPhone's Bluetooth LE central, on CoreBluetooth. Kept thin: every rule is in the common code
 * (BluetoothFinder, BluetoothLink); this only turns CoreBluetooth's delegate callbacks into suspending
 * calls and a channel. It has never run on a phone (there is no Bluetooth in the simulator).
 *
 * Threading: the central manager is created with a nil queue, so CoreBluetooth calls both delegates
 * on the main queue ("If the value is nil, the central manager dispatches central role events using
 * the main queue"), the thread the view model and the common code run on. Nothing here is touched from
 * another thread.
 *
 * Not used: state restoration (no restore identifier) and background modes; the app scans and
 * connects only while it is in front, and the view model stops everything when it is not.
 */

private val serviceUuid = CBUUID.UUIDWithString(BLE_SERVICE_UUID)
private val infoUuid = CBUUID.UUIDWithString(BLE_INFO_UUID)
private val toPlayerUuid = CBUUID.UUIDWithString(BLE_TO_PLAYER_UUID)
private val fromPlayerUuid = CBUUID.UUIDWithString(BLE_FROM_PLAYER_UUID)

@OptIn(ExperimentalForeignApi::class)
internal class CoreBluetoothCentral : BleCentral {
    private val _radio = MutableStateFlow(BleRadio.Unknown)
    override val radio: StateFlow<BleRadio> = _radio.asStateFlow()

    private var manager: CBCentralManager? = null

    // CBCentralManager.delegate and CBPeripheral.delegate are weak: these fields keep them alive.
    private val centralDelegate = CentralDelegate()

    /** Every peripheral seen or connected: CoreBluetooth cancels the connection of one that is freed. */
    private val peripherals = mutableMapOf<String, CBPeripheral>()
    private val connections = mutableMapOf<String, Connection>()
    private val scanners = mutableSetOf<SendChannel<String>>()
    private var scanning = false

    override fun start() {
        if (manager != null) return
        // The system's "turn on Bluetooth" alert is on by default; this app never nags about Bluetooth.
        val options = mapOf<Any?, Any?>(CBCentralManagerOptionShowPowerAlertKey to NSNumber(bool = false))
        manager = CBCentralManager(delegate = centralDelegate, queue = null, options = options)
    }

    override fun scan(): Flow<String> = callbackFlow {
        if (_radio.value != BleRadio.On) {
            close()
            return@callbackFlow
        }
        scanners += channel
        updateScan()
        // "A state with a value lower than poweredOn implies that scanning has stopped."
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
        val m = manager ?: return
        val wanted = scanners.isNotEmpty() && _radio.value == BleRadio.On
        if (wanted && !scanning) {
            m.scanForPeripheralsWithServices(listOf(serviceUuid), null)
        } else if (!wanted && scanning && m.state == CBManagerStatePoweredOn) {
            m.stopScan()
        }
        scanning = wanted
    }

    override suspend fun connect(peripheral: String): BleConnection {
        val m = manager ?: throw BleException(BleFailure.Failed, "Bluetooth not started")
        if (_radio.value != BleRadio.On) throw BleException(BleFailure.Failed, "Bluetooth is not on")
        val p = peripherals[peripheral]
            ?: NSUUID(uUIDString = peripheral).let { m.retrievePeripheralsWithIdentifiers(listOf(it)).firstOrNull() as? CBPeripheral }
            ?: throw BleException(BleFailure.Failed, "unknown peripheral")
        peripherals[peripheral] = p
        connections.remove(peripheral)?.end("replaced")
        val connection = Connection(peripheral, p)
        connections[peripheral] = connection
        try {
            connection.open(m)
            return connection
        } catch (e: Throwable) {
            connection.disconnect()
            if (e is CancellationException || e is BleException) throw e
            throw BleException(BleFailure.Failed, e.message ?: "connect failed")
        }
    }

    private fun radioChanged(state: Long) {
        val radio = when (state) {
            CBManagerStatePoweredOn -> BleRadio.On
            CBManagerStatePoweredOff -> BleRadio.Off
            CBManagerStateUnauthorized -> BleRadio.Unauthorized
            CBManagerStateUnsupported -> BleRadio.Unsupported
            else -> BleRadio.Unknown // unknown, resetting
        }
        NSLog("%@", "backseat: ble radio $radio")
        if (radio != BleRadio.On) {
            // Below poweredOn every connection is gone, and the docs do not promise a didDisconnect
            // for each: end them here. Below poweredOff the peripheral objects are invalid too.
            connections.values.toList().forEach { it.end("radio $radio") }
            connections.clear()
            peripherals.clear()
            scanning = false
        }
        _radio.value = radio
        updateScan()
    }

    @OptIn(ExperimentalForeignApi::class)
    private inner class CentralDelegate : NSObject(), CBCentralManagerDelegateProtocol {
        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            radioChanged(central.state)
        }

        override fun centralManager(
            central: CBCentralManager,
            didDiscoverPeripheral: CBPeripheral,
            advertisementData: Map<Any?, *>,
            RSSI: NSNumber,
        ) {
            val id = didDiscoverPeripheral.identifier.UUIDString
            peripherals[id] = didDiscoverPeripheral
            scanners.toList().forEach { it.trySend(id) }
        }

        override fun centralManager(central: CBCentralManager, didConnectPeripheral: CBPeripheral) {
            connections[didConnectPeripheral.identifier.UUIDString]?.connected()
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didFailToConnectPeripheral: CBPeripheral, error: NSError?) {
            connections[didFailToConnectPeripheral.identifier.UUIDString]?.failedToConnect(error)
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didDisconnectPeripheral: CBPeripheral, error: NSError?) {
            val id = didDisconnectPeripheral.identifier.UUIDString
            // Only a connection that got as far as didConnect: a late callback for a connection already
            // replaced must not end the new one that is still connecting.
            val connection = connections[id]?.takeIf { it.isConnected } ?: return
            connection.end("disconnected: ${error?.localizedDescription}")
            connections.remove(id)
        }
    }

    /** One connection; its delegate turns the peripheral's callbacks into the one pending operation's result. */
    @OptIn(ExperimentalForeignApi::class)
    private inner class Connection(override val peripheral: String, private val p: CBPeripheral) : BleConnection {
        private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        override val notifications: ReceiveChannel<ByteArray> = incoming

        // "maximumWriteValueLength(for:)": the most one write of that type can carry. For
        // .withoutResponse that is the ATT MTU less 3, which is what the player takes in one write (it
        // refuses prepared, long writes); the value for .withResponse can be larger because CoreBluetooth
        // would split it into a long write. So the .withoutResponse value, also for writes with response.
        override val maxFragment: Int get() = p.maximumWriteValueLengthForType(CBCharacteristicWriteWithoutResponse).toInt()

        private val delegate = PeripheralDelegate()
        private var connecting: CompletableDeferred<Unit>? = null
        private var pending: CompletableDeferred<NSData?>? = null
        private var info: CBCharacteristic? = null
        private var toPlayer: CBCharacteristic? = null
        private var fromPlayer: CBCharacteristic? = null
        private var ended = false
        var isConnected = false
            private set

        /** Connects, then finds the service and its characteristics. */
        suspend fun open(m: CBCentralManager) {
            p.delegate = delegate
            val connected = CompletableDeferred<Unit>()
            connecting = connected
            m.connectPeripheral(p, null) // never times out by itself: the caller's timeout cancels it
            connected.await()
            operation { p.discoverServices(listOf(serviceUuid)) }
            val service = p.services?.firstOrNull { (it as CBService).UUID == serviceUuid } as CBService?
                ?: throw BleException(BleFailure.Failed, "no Backseat service")
            operation { p.discoverCharacteristics(listOf(infoUuid, toPlayerUuid, fromPlayerUuid), service) }
            val characteristics = service.characteristics.orEmpty().map { it as CBCharacteristic }
            info = characteristics.firstOrNull { it.UUID == infoUuid }
            toPlayer = characteristics.firstOrNull { it.UUID == toPlayerUuid }
            fromPlayer = characteristics.firstOrNull { it.UUID == fromPlayerUuid }
            if (info == null || toPlayer == null || fromPlayer == null) throw BleException(BleFailure.Failed, "characteristics missing")
        }

        fun connected() {
            isConnected = true
            connecting?.complete(Unit)
        }

        fun failedToConnect(error: NSError?) {
            connecting?.completeExceptionally(failure(error, "could not connect"))
        }

        override suspend fun readInfo(): ByteArray {
            val c = info ?: throw BleException(BleFailure.Failed, "not open")
            return operation { p.readValueForCharacteristic(c) }?.toByteArray() ?: ByteArray(0)
        }

        override suspend fun subscribe() {
            val c = fromPlayer ?: throw BleException(BleFailure.Failed, "not open")
            operation { p.setNotifyValue(true, c) }
        }

        override suspend fun write(fragment: ByteArray) {
            val c = toPlayer ?: throw BleException(BleFailure.Failed, "not open")
            val data = fragment.toNSData()
            operation { p.writeValue(data, c, CBCharacteristicWriteWithResponse) }
        }

        override fun disconnect() {
            if (ended) return
            end("disconnect")
            if (connections[peripheral] === this) connections.remove(peripheral)
            manager?.cancelPeripheralConnection(p)
        }

        /** The connection is over: nothing more comes, every wait ends. Idempotent. */
        fun end(why: String) {
            if (ended) return
            ended = true
            NSLog("%@", "backseat: ble $peripheral ended: $why")
            val gone = BleException(BleFailure.Failed, why)
            connecting?.completeExceptionally(gone)
            pending?.completeExceptionally(gone)
            incoming.close()
        }

        /** Starts one operation and waits for its delegate callback; the common code runs one at a time. */
        private suspend fun operation(start: () -> Unit): NSData? {
            if (ended) throw BleException(BleFailure.Failed, "not connected")
            val result = CompletableDeferred<NSData?>()
            pending = result
            start()
            try {
                return result.await()
            } finally {
                if (pending === result) pending = null
            }
        }

        private fun finish(error: NSError?, value: NSData? = null) {
            val op = pending ?: return
            if (error == null) op.complete(value) else op.completeExceptionally(failure(error, "failed"))
        }

        private inner class PeripheralDelegate : NSObject(), CBPeripheralDelegateProtocol {
            override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
                finish(didDiscoverServices)
            }

            @ObjCSignatureOverride
            override fun peripheral(peripheral: CBPeripheral, didDiscoverCharacteristicsForService: CBService, error: NSError?) {
                finish(error)
            }

            /** A read's answer, or a notification: told apart by the characteristic. */
            @ObjCSignatureOverride
            override fun peripheral(peripheral: CBPeripheral, didUpdateValueForCharacteristic: CBCharacteristic, error: NSError?) {
                if (didUpdateValueForCharacteristic.UUID == fromPlayerUuid) {
                    if (error == null) didUpdateValueForCharacteristic.value?.let { incoming.trySend(it.toByteArray()) }
                } else {
                    finish(error, didUpdateValueForCharacteristic.value)
                }
            }

            @ObjCSignatureOverride
            override fun peripheral(peripheral: CBPeripheral, didWriteValueForCharacteristic: CBCharacteristic, error: NSError?) {
                finish(error)
            }

            @ObjCSignatureOverride
            override fun peripheral(peripheral: CBPeripheral, didUpdateNotificationStateForCharacteristic: CBCharacteristic, error: NSError?) {
                finish(error)
            }
        }
    }
}

/**
 * The failure an operation's error means. ATT 0x08 is the player's refusal (bonded, not on its list);
 * insufficient authentication or encryption, a removed bond, or encryption timing out mean there is no
 * working bond (a pairing declined or failed, or forgotten on the player's side).
 */
@OptIn(ExperimentalForeignApi::class)
private fun failure(error: NSError?, what: String): BleException {
    if (error == null) return BleException(BleFailure.Failed, what)
    val code = error.code
    val kind = when (error.domain) {
        CBATTErrorDomain -> when (code) {
            CBATTErrorInsufficientAuthorization -> BleFailure.NotAuthorized
            CBATTErrorInsufficientAuthentication, CBATTErrorInsufficientEncryption, CBATTErrorInsufficientEncryptionKeySize -> BleFailure.NotPaired
            else -> BleFailure.Failed
        }
        CBErrorDomain -> when (code) {
            CBErrorPeerRemovedPairingInformation, CBErrorEncryptionTimedOut -> BleFailure.NotPaired
            else -> BleFailure.Failed
        }
        else -> BleFailure.Failed
    }
    return BleException(kind, "$what: ${error.domain} ${error.code} ${error.localizedDescription}")
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val out = ByteArray(size)
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}
