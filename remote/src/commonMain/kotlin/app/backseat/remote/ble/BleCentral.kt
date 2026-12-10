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
 * framing, no JSON, no rules. [BluetoothFinder] and [BluetoothLink] put the rules on top, and are tested
 * with a fake. `CoreBluetoothCentral` (iosMain) is the iPhone's; an Android one can follow.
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

/** Why an operation failed. */
enum class BleFailure {
    /**
     * ATT error 0x08, insufficient authorization: the player knows this phone's bond but does not have
     * it on its list of remotes (never added, or forgotten), or is still finishing a pairing.
     */
    NotAuthorized,

    /**
     * There is no working bond: pairing was declined, failed or timed out, or the player removed its
     * side of it (ATT insufficient authentication or encryption, "peer removed pairing information",
     * "encryption timed out").
     */
    NotPaired,

    /** Anything else: not connected, disconnected, an unexpected ATT error. */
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
     * identifier is stable for a bonded player and is what [connect] takes. Completes when the radio
     * stops being [BleRadio.On] (at once if it is not); throws nothing.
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
     * Reads the info characteristic (no encryption needed, so never a pairing prompt).
     *
     * @throws BleException on failure.
     */
    suspend fun readInfo(): ByteArray

    /**
     * Subscribes to "from player". Its descriptor needs an encrypted link: without a bond this is what
     * makes the system ask to pair, on both phones, and it returns only when that is over.
     *
     * @throws BleException with [BleFailure.NotAuthorized] when the player refuses this phone,
     *   [BleFailure.NotPaired] when pairing did not happen, [BleFailure.Failed] otherwise.
     */
    suspend fun subscribe()

    /**
     * Writes one fragment (at most [maxFragment] bytes) to "to player", with response.
     *
     * @throws BleException as [subscribe].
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
