package app.backseat.remote.ble

import app.backseat.protocol.BLE_LINK_VERSION
import app.backseat.protocol.BleCodec
import app.backseat.protocol.BleInfo
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.secure.Pairing
import app.backseat.remote.net.Link
import app.backseat.remote.net.NotPairedException
import app.backseat.remote.net.PairOutcome
import app.backseat.remote.net.SecureLink
import app.backseat.remote.net.handshake
import app.backseat.remote.net.pair
import app.backseat.remote.pairing.PairingOffer
import app.backseat.remote.pairing.PairingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import app.backseat.protocol.secure.Channel as SessionChannel

/** What to tell the parent about Bluetooth while there is no link. Pairing is told through the offer. */
enum class BluetoothHint {
    /** The player speaks another link or protocol version. */
    VersionMismatch,
}

/** A link [BluetoothFinder] opened (a session on channel `ble`), and a tick per fragment received on it. */
class BluetoothLinkHandle(val link: Link, val activity: Flow<Unit>)

/**
 * Finds the player over Bluetooth and opens a session with it, one connection at a time:
 *
 * 1. Scan for the service, connect, and read the info characteristic. A link or protocol version this
 *    remote does not know: [BluetoothHint.VersionMismatch], and the info is read again every 5 s. Not
 *    for a player left as another one's by 2, which comes first.
 * 2. With a pairing stored, a player whose id is not the pairing's is remembered as another player for
 *    a minute, left, and the next one seen is taken. When only such players are in reach, the first is
 *    stayed with and offered for pairing. No Hello ever goes to a player whose id is not the pairing's.
 *    While staying, a second scan runs: without it a remote would stay on a stranger's player for as long
 *    as that one is in reach, even with its own beside it, and finding its own player is worth the scan.
 *    The stay is broken only for an identifier not read yet in this search (or one read as this remote's
 *    player), and never while a code is being tried or once one paired on that connection: players
 *    already read are not read again when their minute lapses, so the offer is not taken away for them.
 * 3. Subscribe to "from player" (it needs no encryption: the system never asks to pair), and only once
 *    that is confirmed write anything: the player drops what comes before.
 * 4. With a pairing for this player: the handshake, on channel `ble`; a session is the link. When the
 *    player does not know this remote, the pairing is kept (the answer is not authenticated, anyone could
 *    fake it), but this phone counts as unpaired with that player: it is offered, as in 5, and the
 *    handshake is tried again 10 s later, and so on, but at most [MAX_TRIES_PER_CONNECTION] times on one
 *    connection: the player disconnects a phone on its fifth refusal, which would take the offer (and a
 *    code being typed) away. After that the phone stays on the connection as unpaired; a new connection
 *    counts afresh. A pairing not tried on this connection yet (one a code just made here, or one made
 *    over Wi-Fi meanwhile) is tried once whatever the count; it counts too, so retries stay within it.
 * 5. Unpaired: an offer ([PairingOffer]) that follows the info, read every second. Its [PairingOffer.pair]
 *    runs the exchange on this connection, between info reads. Once a pairing for this player is stored
 *    (the view model keeps the one a code made), the offer goes and the handshake follows at once, on
 *    the same connection. A Failed the player sent leaves the connection as it is; a write the player
 *    refuses, or a step it does not answer at all, ends it (see [pair] and [BlePipe]): the player has let
 *    this phone go, or its answers no longer arrive, and the next code is tried on a new connection.
 *    Likewise a handshake with no answer in time ends the connection.
 *
 * Info reads, the pairing exchange and the handshake share the connection and take turns: one at a time,
 * so a central never has two operations under way, and nothing is written between a Hello and its Ready.
 *
 * While the radio is not on, it waits quietly: no hint, no offer.
 */
class BluetoothFinder(
    private val central: BleCentral,
    private val pairings: PairingStore,
    private val name: String,
    private val log: (String) -> Unit = {},
) {
    /**
     * Returns the next link, trying until there is one. Throws nothing but cancellation. Call on the view
     * model's thread; [onHint] and [onOffer] are called there too.
     *
     * [onHint] hears every change of hint (null: nothing to tell). [onOffer] hears every change of offer:
     * an offer while this phone may pair with the player connected to; null once a pairing for that player
     * is stored, before a link is returned, and whenever a connection ends. At the end of a connection it
     * hears null even when no offer was shown: whoever waits for that connection (a view model, after a
     * code paired) learns that it is gone.
     */
    suspend fun open(onHint: (BluetoothHint?) -> Unit, onOffer: (PairingOffer?) -> Unit): BluetoothLinkHandle {
        central.start()
        var handed: Handed? = null
        try {
            return coroutineScope {
                try {
                    Search(this, onHint, onOffer).run().also { handed = it }
                } finally {
                    coroutineContext.cancelChildren() // the timers
                }
            }.handle
        } catch (e: CancellationException) {
            // Cancelled as the link was being returned (waiting for the timers to end, or resuming the
            // caller): nobody will read or close it, so it is closed here.
            handed?.pipe?.close()
            throw e
        }
    }

    /** A link, and the pipe under it, to close if it can no longer be handed over. */
    private class Handed(val handle: BluetoothLinkHandle, val pipe: BlePipe)

    private sealed interface Outcome {
        class Up(val handed: Handed) : Outcome

        /** Another player: the next one seen, at once. */
        data object Next : Outcome

        /** No connection, or it failed or ended: again in a moment. */
        data object Retry : Outcome
    }

    private sealed interface Shake {
        class Up(val handed: Handed) : Shake

        /** The player does not know this remote. */
        data object Refused : Shake

        data object Failed : Shake

        /** Not sent: the pairing was replaced while the handshake waited for its turn. */
        data object Stale : Shake
    }

    private sealed interface Info {
        data class Known(val info: BleInfo) : Info
        data object Unknown : Info // read, but not what this remote understands
    }

    /** The peripheral to connect to; [stay] when only other players are in reach and it is the first of them. */
    private class Picked(val peripheral: String, val stay: Boolean)

    /** What one [open] knows: what is shown, the other players seen, a refused pairing. Timers run in [scope]. */
    private inner class Search(
        private val scope: CoroutineScope,
        private val onHint: (BluetoothHint?) -> Unit,
        private val onOffer: (PairingOffer?) -> Unit,
    ) {
        private var hint: BluetoothHint? = null
        private var offer: Offer? = null

        /** Players found to be another than the stored pairing's: Bluetooth identifier to the id they told. */
        private val others = mutableMapOf<String, Other>()

        /** The stored pairing a player said it does not know; tried again once [mayRetry] is over. */
        private var refused: Pairing? = null
        private var mayRetry: Job? = null

        private inner class Other(val player: String, val forgetting: Job)

        /** Every identifier whose info was read in this search, with the player id it told. */
        private val read = mutableMapOf<String, String>()

        suspend fun run(): Handed {
            while (true) {
                if (central.radio.value != BleRadio.On) central.radio.first { it == BleRadio.On }
                val outcome = try {
                    attempt()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("ble: ${e::class.simpleName}: ${e.message}")
                    Outcome.Retry
                }
                when (outcome) {
                    is Outcome.Up -> return outcome.handed
                    Outcome.Next -> Unit
                    Outcome.Retry -> delay(RETRY_MS)
                }
            }
        }

        private fun show(next: BluetoothHint?) {
            if (next == hint) return
            hint = next
            onHint(next)
        }

        private fun offer(next: Offer?) {
            if (next === offer) return
            offer = next
            onOffer(next)
        }

        /** True for a player known to be another than the one of the pairing stored now. */
        private fun isOther(peripheral: String): Boolean =
            others[peripheral]?.let { it.player != pairings.pairing?.playerId } == true

        private fun remember(peripheral: String, player: String) {
            others.remove(peripheral)?.forgetting?.cancel()
            val forgetting = scope.launch {
                delay(OTHER_PLAYER_MS)
                others.remove(peripheral)
            }
            others[peripheral] = Other(player, forgetting)
        }

        private fun refuse(pairing: Pairing) {
            refused = pairing
            mayRetry?.cancel()
            mayRetry = scope.launch { delay(RETRY_REFUSED_MS) }
        }

        /** One connection's worth. */
        private suspend fun attempt(): Outcome {
            val picked = pick() ?: return Outcome.Retry
            val connection = try {
                withTimeoutOrNull(CONNECT_TIMEOUT_MS) { central.connect(picked.peripheral) }
            } catch (e: BleException) {
                log("ble: connect ${picked.peripheral}: ${e.message}")
                null
            } ?: return Outcome.Retry
            val talk = Talk(picked.peripheral, connection)
            var outcome: Outcome = Outcome.Retry
            try {
                outcome = talk.run(picked.stay)
                return outcome
            } finally {
                talk.over = true
                show(null)
                if (outcome is Outcome.Up) {
                    offer(null)
                } else {
                    talk.pipe.close()
                    // Told even when no offer was shown: see open().
                    offer = null
                    onOffer(null)
                }
            }
        }

        /**
         * The first player seen that is not known to be another one. When for [OTHERS_ONLY_MS] only such
         * players are seen, the first of them, to stay with. Null when the scan ended (the radio went off).
         */
        private suspend fun pick(): Picked? = coroutineScope {
            val seen = Channel<String>(Channel.UNLIMITED)
            val scanning = launch {
                central.scan().collect { seen.send(it) }
                seen.close()
            }
            try {
                val first = seen.receiveCatching().getOrNull() ?: return@coroutineScope null
                if (!isOther(first)) return@coroutineScope Picked(first, stay = false)
                val better = withTimeoutOrNull(OTHERS_ONLY_MS) {
                    var found: String? = null
                    while (found == null) {
                        val next = seen.receiveCatching().getOrNull() ?: break
                        if (!isOther(next)) found = next
                    }
                    found
                }
                if (better != null) Picked(better, stay = false) else Picked(first, stay = true)
            } finally {
                scanning.cancel()
            }
        }

        /** One connection to [peripheral]: what runs on it takes turns ([turn]). */
        private inner class Talk(val peripheral: String, private val connection: BleConnection) {
            val pipe = BlePipe(connection)

            /** One conversation at a time: an info read, the pairing exchange, the handshake. */
            private val turn = Mutex()

            /** Handed over as a link, or ended: the offer's pair no longer writes here. */
            var over = false

            /** A code paired on this connection: it goes on to the handshake, wherever else a player is seen. */
            private var pairedHere = false

            /** Handshakes on this connection, and the pairings they were with (see the class comment). */
            private var tries = 0
            private val tried = mutableListOf<Pairing>()

            suspend fun run(stay: Boolean): Outcome = coroutineScope {
                // Staying with another player: one not read yet in this search, or this remote's own, ends that.
                var elsewhere = false
                if (stay) launch {
                    val found = central.scan().firstOrNull { id ->
                        id != peripheral && read[id].let { it == null || it == pairings.pairing?.playerId }
                    }
                    if (found != null) elsewhere = true
                }
                try {
                    converse(stay) { elsewhere }
                } finally {
                    coroutineContext.cancelChildren()
                }
            }

            /**
             * The connection is being left: from now on the offer's pair writes nothing here. Set at the
             * moment of deciding, before anything suspends, so a pair handed the turn meanwhile sees it.
             */
            private fun leave(outcome: Outcome): Outcome {
                over = true
                return outcome
            }

            private suspend fun converse(stay: Boolean, elsewhere: () -> Boolean): Outcome {
                var subscribed = false
                var info: BleInfo? = null
                var straight = false // a pairing for this player was just stored: to the handshake without a read
                var wokeFor: Pairing? = null // what the last wait woke for, until something is read or tried
                while (true) {
                    if (!straight) {
                        val got = turn.withLock {
                            // Never in the middle of a code being tried, nor once one paired here.
                            if (elsewhere() && !pairedHere) return leave(Outcome.Next)
                            readInfo(connection) ?: return leave(Outcome.Retry)
                        }
                        wokeFor = null
                        info = (got as? Info.Known)?.info
                        info?.let { read[peripheral] = it.player }
                    }
                    straight = false
                    val current = info
                    val stored = pairings.pairing
                    // Whose player it is comes before its version: another one's is no concern of this remote's.
                    if (current != null && stored != null && stored.playerId != current.player && !stay) {
                        log("ble: $peripheral is another player, ${current.player}")
                        remember(peripheral, current.player)
                        return leave(Outcome.Next)
                    }
                    if (current == null || current.link != BLE_LINK_VERSION || current.protocol != PROTOCOL_VERSION) {
                        offer(null)
                        show(BluetoothHint.VersionMismatch)
                        delay(MISMATCH_POLL_MS)
                        continue
                    }
                    show(null)
                    val player = current.player
                    if (!subscribed) {
                        if (!turn.withLock { subscribe(connection) }) return leave(Outcome.Retry)
                        subscribed = true
                    }
                    val mine = stored?.takeIf { it.playerId == player }
                    val due = mine !== refused || mayRetry?.isCompleted == true
                    if (mine != null && due && (tried.none { it === mine } || tries < MAX_TRIES_PER_CONNECTION)) {
                        wokeFor = null
                        if (mine !== refused) offer(null) // paired with it: nothing left to offer
                        when (val shake = handshake(mine)) {
                            is Shake.Up -> return Outcome.Up(shake.handed)
                            Shake.Refused -> refuse(mine)
                            Shake.Failed -> return leave(Outcome.Retry)
                            Shake.Stale -> {
                                straight = true // to the pairing that replaced it, at once
                                continue
                            }
                        }
                    }
                    val shown = offer
                    if (shown == null || shown.talk !== this || shown.open != current.pairing) offer(Offer(this, current.pairing))
                    // The info again in a second; another pairing for this player stored meanwhile, at once.
                    // Only a change wakes it: one that is there already was dealt with above.
                    val woke = withTimeoutOrNull(INFO_POLL_MS) {
                        pairings.current.first { it != null && it.playerId == player && it !== stored }
                    }
                    // Waking twice for one pairing with nothing read or tried between would go round without
                    // end, never suspending: a bug, ended here (and the connection with it) rather than hang.
                    check(woke == null || woke !== wokeFor) { "woke twice for one pairing" }
                    wokeFor = woke
                    straight = woke != null
                }
            }

            /** The offer's exchange, between info reads. */
            suspend fun pair(code: String, keep: (Pairing) -> Unit): PairOutcome = turn.withLock {
                if (over) return@withLock PairOutcome.Failed
                drain()
                val outcome = pipe.pair(code, name) { made ->
                    // Before the caller keeps it: a pairing stored wakes the handshake, and the offer goes
                    // first, as the view model expects (see its Run.paired).
                    pairedHere = true
                    if (offer?.talk === this) offer(null) // nothing left to offer; the handshake follows
                    keep(made)
                }
                if (outcome is PairOutcome.Paired) log("ble: paired with $peripheral")
                outcome
            }

            private suspend fun handshake(pairing: Pairing): Shake = turn.withLock {
                // A code may have paired while this waited for its turn: a Hello with the pairing it replaced
                // would only be refused, and take the new one's "Pairing…" away.
                if (pairings.pairing !== pairing) return@withLock Shake.Stale
                tried += pairing
                tries++
                drain()
                try {
                    val session = pipe.handshake(pairing, SessionChannel.Ble)
                    over = true // from here on the pipe is the link's
                    Shake.Up(Handed(BluetoothLinkHandle(SecureLink(pipe, session), pipe.activity), pipe))
                } catch (e: NotPairedException) {
                    log("ble: $peripheral does not know this remote")
                    Shake.Refused
                } catch (e: IllegalStateException) {
                    log("ble: handshake with $peripheral: ${e.message}")
                    Shake.Failed
                }
            }

            /** Before a session the player only answers: anything unread is a late answer to a step that gave up. */
            private fun drain() {
                do {
                    val stale = pipe.incoming.tryReceive()
                } while (stale.isSuccess)
            }
        }

        /** Pairing with the player on [talk]'s connection, its pairing mode [open] as last read. */
        private inner class Offer(val talk: Talk, override val open: Boolean) : PairingOffer {
            override suspend fun pair(code: String, keep: (Pairing) -> Unit): PairOutcome = talk.pair(code, keep)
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

    /** True once the subscription is confirmed. */
    private suspend fun subscribe(connection: BleConnection): Boolean = try {
        withTimeoutOrNull(SUBSCRIBE_TIMEOUT_MS) { connection.subscribe() } != null
    } catch (e: BleException) {
        false
    }

    internal companion object {
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val READ_TIMEOUT_MS = 5_000L
        const val SUBSCRIBE_TIMEOUT_MS = 5_000L
        const val INFO_POLL_MS = 1_000L
        const val MISMATCH_POLL_MS = 5_000L

        /** How often a pairing the player said it does not know is tried again. */
        const val RETRY_REFUSED_MS = 10_000L

        /** Handshakes on one connection: the player disconnects a phone on its fifth refusal. */
        const val MAX_TRIES_PER_CONNECTION = 4

        /** How long a player is known to be another one. */
        const val OTHER_PLAYER_MS = 60_000L

        /** How long a scan that sees only other players waits for one that is not. */
        const val OTHERS_ONLY_MS = 1_000L
        const val RETRY_MS = 2_000L
    }
}
