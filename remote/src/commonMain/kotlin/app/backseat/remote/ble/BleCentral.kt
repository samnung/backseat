package app.backseat.remote.ble

import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow

/*
 * The remote's side of the Bluetooth LE link (see `app.backseat.protocol.Ble.kt`) is a central: it
 * scans for the player's service, connects, reads the info characteristic, subscribes to "from player"
 * and writes fragments to "to player". [BleCentral] and [BleConnection] are that, and nothing more: no
 * framing, no messages, no rules. [BluetoothFinder] and [BlePipe] put the rules on top, and are tested
 * with a fake. `CoreBluetoothCentral` (iosMain) is the iPhone's, `AndroidBleCentral` (androidMain) the
 * Android phone's. Nothing here needs encryption, so nothing makes the system ask to pair.
 *
 * Threading: every member is called on the view model's thread (the main thread), one call at a time
 * per connection: at most one of [BleConnection.readInfo], [BleConnection.subscribe] and
 * [BleConnection.write] is under way on a connection at any moment. An implementation whose radio
 * calls back on another thread must hand results over safely itself.
 */

/** What the radio lets the app do now. Only [On] allows anything; the rest are quiet "no Bluetooth". */
enum class BleRadio {
    /** Not known yet (on iOS: before the central manager has reported its first state). */
    Unknown,
    On,
    Off,

    /** The user (or a policy) did not allow this app to use Bluetooth. */
    Unauthorized,

    /** No Bluetooth LE on this device, or on this platform at all (the desktop build). */
    Unsupported,
}

/**
 * Why an operation failed. Whether this phone may talk to the player is settled by the messages (a
 * pairing, a session), never by the radio, so every failure is the same to the code above.
 */
enum class BleFailure {
    /** Not connected, disconnected, an ATT error, or anything else. */
    Failed,
}

class BleException(val failure: BleFailure, message: String) : Exception(message)

interface BleCentral {
    /** The radio's state, as it changes. */
    val radio: StateFlow<BleRadio>

    /**
     * Starts using Bluetooth (on iOS this creates the central manager, which is when the system asks
     * for permission, once per install). Until then [radio] is [BleRadio.Unknown]. Calling it again does
     * nothing. Never shows anything about Bluetooth being off.
     */
    fun start()

    /**
     * Scans for players (peripherals advertising `BLE_SERVICE_UUID`) for as long as it is collected and
     * emits each one's identifier when it is seen; the same one may be emitted more than once. The
     * identifier is what [connect] takes; it may change when the player's private address rotates (no
     * bond resolves it), so the player is known by the id its info tells, never by this. Completes when
     * the radio stops being [BleRadio.On] (at once if it is not); throws nothing.
     */
    fun scan(): Flow<String>

    /**
     * Connects to [peripheral] (an identifier [scan] emitted) and finds the service and its three
     * characteristics. Never times out by itself (the caller cancels it, which cancels the attempt).
     *
     * @throws BleException when the connection fails or the peripheral does not have the service.
     */
    suspend fun connect(peripheral: String): BleConnection
}

/** One connection to a player, from [BleCentral.connect] until [disconnect] or the link drops. */
interface BleConnection {
    val peripheral: String

    /**
     * The largest fragment that fits one write now, in bytes: ATT_MTU - 3 (on iOS
     * `maximumWriteValueLength(for: .withoutResponse)`, also for the writes with response this link
     * makes; the player takes no prepared, long writes).
     */
    val maxFragment: Int

    /**
     * Every notification of the "from player" characteristic, in order, from the moment [subscribe]
     * succeeds; buffered without limit. Closed when the connection ends, whichever side ended it.
     */
    val notifications: ReceiveChannel<ByteArray>

    /**
     * Reads the info characteristic.
     *
     * @throws BleException on failure.
     */
    suspend fun readInfo(): ByteArray

    /**
     * Subscribes to "from player" (writes its client configuration descriptor) and returns once the
     * player has confirmed it: the player drops what is written before that, so nothing may be.
     *
     * @throws BleException on failure, an error answer included (as for [write]).
     */
    suspend fun subscribe()

    /**
     * Writes one fragment (at most [maxFragment] bytes) to "to player", with response; returns once the
     * player has answered with success (the answer tells nothing more).
     *
     * @throws BleException on failure, an error answer included: the player answers so when it no longer
     *   holds this connection, which then is of no use.
     */
    suspend fun write(fragment: ByteArray)

    /** Ends the connection; closes [notifications]. Calling it again does nothing. */
    fun disconnect()
}

/** No Bluetooth: the desktop build, and tests that are not about Bluetooth. */
object NoBleCentral : BleCentral {
    private val unsupported = MutableStateFlow(BleRadio.Unsupported)
    override val radio: StateFlow<BleRadio> = unsupported.asStateFlow()
    override fun start() = Unit
    override fun scan(): Flow<String> = emptyFlow()
    override suspend fun connect(peripheral: String): BleConnection =
        throw BleException(BleFailure.Failed, "no Bluetooth")
}
