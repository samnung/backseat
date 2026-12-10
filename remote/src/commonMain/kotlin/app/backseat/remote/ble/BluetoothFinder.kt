package app.backseat.remote.ble

import app.backseat.protocol.BLE_LINK_VERSION
import app.backseat.protocol.BleCodec
import app.backseat.protocol.BleInfo
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.remote.HostStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What to tell the parent about Bluetooth while there is no link. */
enum class BluetoothHint {
    /** A player is in reach, this phone is not one of its remotes, and its pairing mode is closed. */
    PairThisPhone,

    /** The player's pairing mode is open and this phone is pairing: the system's prompt may be up. */
    Pairing,

    /** The player speaks another link or protocol version. */
    VersionMismatch,
}

/**
 * Finds the player over Bluetooth and opens a [BluetoothLink] to it, never making a pairing prompt
 * appear by accident:
 *
 * 1. Scan for the service (the player this phone paired with is preferred when both are in reach),
 *    connect, and read the info characteristic, which needs no encryption.
 * 2. A link or protocol version this remote does not know: [BluetoothHint.VersionMismatch], and the
 *    info is read again every few seconds.
 * 3. Only when this phone paired with that player before ([HostStore.pairedPlayer]) or the info says
 *    pairing mode is open does it subscribe, which is what may bring up the system's pairing prompt on
 *    both phones. Otherwise: [BluetoothHint.PairThisPhone], and the info is read every second until
 *    pairing mode opens.
 * 4. A subscription that succeeds is remembered as the paired player and handed over as the link.
 * 5. Refused for authorization (ATT 0x08): just after a pairing the player may still see the bond as
 *    under way, so while pairing mode is open it is tried again a few times, a second apart. Otherwise
 *    the player has forgotten this phone: the remembered player is forgotten too, back to 3.
 * 6. No bond (pairing declined, failed, or removed on the player): forgotten as well, and no new attempt
 *    for [PAIRING_COOLDOWN_MS], so a declined prompt does not come straight back.
 *
 * While the radio is not on, it waits quietly: no hint, nothing on screen.
 */
class BluetoothFinder(
    private val central: BleCentral,
    private val store: HostStore,
    private val log: (String) -> Unit = {},
) {
    /**
     * Returns the next link, trying until there is one; [onHint] hears every change of hint (null:
     * nothing to tell), and null again before it returns. Throws nothing but cancellation. Call on the
     * view model's thread.
     */
    suspend fun open(onHint: (BluetoothHint?) -> Unit): BluetoothLink {
        central.start()
        var shown: BluetoothHint? = null
        val show = { hint: BluetoothHint? ->
            if (hint != shown) {
                shown = hint
                onHint(hint)
            }
        }
        while (true) {
            if (central.radio.value != BleRadio.On) {
                show(null)
                central.radio.first { it == BleRadio.On }
            }
            val link = try {
                attempt(show)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("ble: ${e::class.simpleName}: ${e.message}")
                null
            }
            // A hint is about a player in reach: with the connection gone, so is the hint.
            show(null)
            if (link != null) return link
            delay(RETRY_MS)
        }
    }

    private sealed interface Info {
        data class Known(val info: BleInfo) : Info
        data object Unknown : Info // read, but not what this remote understands
    }

    /** One connection's worth: a link, or null when the connection failed or ended. */
    private suspend fun attempt(show: (BluetoothHint?) -> Unit): BluetoothLink? {
        val id = pick() ?: return null
        val connection = try {
            withTimeoutOrNull(CONNECT_TIMEOUT_MS) { central.connect(id) }
        } catch (e: BleException) {
            log("ble: connect $id: ${e.message}")
            null
        } ?: return null
        var handedOver = false
        try {
            var refusals = 0
            while (true) {
                val info = when (val read = readInfo(connection) ?: return null) {
                    Info.Unknown -> null
                    is Info.Known -> read.info.takeIf { it.link == BLE_LINK_VERSION && it.protocol == PROTOCOL_VERSION }
                }
                if (info == null) {
                    show(BluetoothHint.VersionMismatch)
                    delay(MISMATCH_POLL_MS)
                    continue
                }
                val paired = store.pairedPlayer == id
                if (!paired && !info.pairing) {
                    show(BluetoothHint.PairThisPhone)
                    delay(INFO_POLL_MS)
                    continue
                }
                show(if (paired) null else BluetoothHint.Pairing)
                when (subscribe(connection)) {
                    null -> {
                        if (!paired) log("ble: paired with $id")
                        store.pairedPlayer = id
                        handedOver = true
                        return BluetoothLink(connection, onForgotten = { forget(id) })
                    }
                    BleFailure.NotAuthorized -> {
                        if (info.pairing && ++refusals < MAX_REFUSALS) {
                            delay(REFUSAL_RETRY_MS) // the player may still be finishing the bond
                        } else {
                            forget(id)
                            show(BluetoothHint.PairThisPhone)
                            delay(if (refusals >= MAX_REFUSALS) PAIRING_COOLDOWN_MS else INFO_POLL_MS)
                            refusals = 0
                        }
                    }
                    BleFailure.NotPaired -> {
                        forget(id)
                        show(BluetoothHint.PairThisPhone)
                        delay(PAIRING_COOLDOWN_MS)
                    }
                    BleFailure.Failed -> return null
                }
            }
        } finally {
            if (!handedOver) connection.disconnect()
        }
    }

    private fun forget(id: String) {
        if (store.pairedPlayer == id) {
            log("ble: $id forgot this phone")
            store.pairedPlayer = null
        }
    }

    /**
     * The first player seen; but when that is not the one this phone paired with, that one is given
     * [PREFER_PAIRED_MS] more to show up. Null when the scan ended (the radio went off).
     */
    private suspend fun pick(): String? = coroutineScope {
        val seen = Channel<String>(Channel.UNLIMITED)
        val scanning = launch {
            central.scan().collect { seen.send(it) }
            seen.close()
        }
        try {
            val first = seen.receiveCatching().getOrNull() ?: return@coroutineScope null
            val paired = store.pairedPlayer
            if (paired == null || first == paired) return@coroutineScope first
            withTimeoutOrNull(PREFER_PAIRED_MS) {
                var found: String? = null
                while (found == null) {
                    val next = seen.receiveCatching().getOrNull() ?: break
                    if (next == paired) found = next
                }
                found
            } ?: first
        } finally {
            scanning.cancel()
        }
    }

    /** Null when the read failed. */
    private suspend fun readInfo(connection: BleConnection): Info? {
        val bytes = try {
            withTimeoutOrNull(READ_TIMEOUT_MS) { connection.readInfo() }
        } catch (e: BleException) {
            null
        } ?: return null
        return BleCodec.decodeInfo(bytes)?.let { Info.Known(it) } ?: Info.Unknown
    }

    /** Null on success; a timeout is [BleFailure.Failed]. */
    private suspend fun subscribe(connection: BleConnection): BleFailure? = try {
        if (withTimeoutOrNull(SUBSCRIBE_TIMEOUT_MS) { connection.subscribe() } == null) BleFailure.Failed else null
    } catch (e: BleException) {
        e.failure
    }

    internal companion object {
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val READ_TIMEOUT_MS = 5_000L

        /** Long enough for two people to accept the pairing prompts on two phones. */
        const val SUBSCRIBE_TIMEOUT_MS = 60_000L
        const val INFO_POLL_MS = 1_000L
        const val MISMATCH_POLL_MS = 5_000L
        const val REFUSAL_RETRY_MS = 1_000L
        const val MAX_REFUSALS = 5
        const val PAIRING_COOLDOWN_MS = 10_000L
        const val PREFER_PAIRED_MS = 1_000L
        const val RETRY_MS = 2_000L
    }
}
