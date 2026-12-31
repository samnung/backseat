package app.backseat.remote

import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.secure.Pairing
import app.backseat.remote.net.Connector
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.Found
import app.backseat.remote.net.PairOutcome
import app.backseat.remote.pairing.PairingOffer
import app.backseat.remote.pairing.PairingStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Wi-Fi's side of pairing for [RemoteViewModel]: a player found on the network that this remote may
 * not open a link to (no pairing for it, or it refused the one stored) is offered for pairing, and the
 * offer follows the player's pairing mode. Runs on the view model's thread.
 */
internal class WifiOffering(
    private val connector: Connector,
    private val discovery: Discovery,
    private val hostStore: HostStore,
    private val pairings: PairingStore,
    private val name: String,
) {
    /** The player at [host], to pair with by code, as its pairing mode was last heard ([open]). */
    private inner class Offer(val host: String, override val open: Boolean) : PairingOffer {
        override suspend fun pair(code: String, keep: (Pairing) -> Unit): PairOutcome = connector.pair(host, code, name, keep)
    }

    /** Where the Wi-Fi attempt goes next: to [found] (null: search again), and whether its refused pairing is tried. */
    class Next(val found: Found?, val retry: Boolean = false)

    /**
     * Offers the player [found] for pairing, through [show] (at once, then on every change of its
     * pairing mode), until one of these:
     * - it misses [MISSED_PINGS] pings in a row (it is pinged every second for its pairing mode), or
     *   another player answers there: search again;
     * - a pairing for it is stored (a code paired): go to it at once;
     * - with a pairing for it that it refused, every [RETRY_PAIRING_MS]: try that pairing again;
     * - with a pairing for another player, every [RETRY_PAIRING_MS]: look for that one, and go to it
     *   when it answers.
     * Neither retry happens while [codeUnderWay]. Going on with the same player, [Next.found] carries
     * what it said last.
     */
    suspend fun offer(found: Found, show: (PairingOffer) -> Unit, codeUnderWay: () -> Boolean): Next = coroutineScope {
        val host = found.host
        val player = found.info.player
        val stored = pairings.pairing
        val next = CompletableDeferred<Next>()
        var latest = found // what the player last said: the attempt goes on from there
        show(Offer(host, found.info.pairing))
        launch {
            var missed = 0
            delay(PING_EVERY_MS)
            while (missed < MISSED_PINGS) {
                val tick = launch { delay(PING_EVERY_MS) }
                val info = connector.ping(host, PING_EVERY_MS)
                when {
                    info == null -> missed++
                    info.player != player || info.protocol != PROTOCOL_VERSION -> break
                    else -> {
                        missed = 0
                        if (info.pairing != latest.info.pairing) show(Offer(host, info.pairing))
                        latest = Found(host, info)
                    }
                }
                tick.join()
            }
            next.complete(Next(null))
        }
        launch {
            val now = pairings.current.first { it !== stored }
            next.complete(Next(if (now?.playerId == player) latest else null))
        }
        if (stored != null) launch {
            while (true) {
                delay(RETRY_PAIRING_MS)
                if (codeUnderWay()) continue
                if (stored.playerId == player) {
                    next.complete(Next(latest, retry = true))
                } else {
                    val mine = discovery.find(hostStore.lastHost, stored.playerId)
                    if (mine?.info?.player == stored.playerId) next.complete(Next(mine))
                }
            }
        }
        next.await().also { coroutineContext.cancelChildren() }
    }

    private companion object {
        /** An offered player is pinged this often for its pairing mode, each ping given as long. */
        const val PING_EVERY_MS = 1_000L

        /** Pings in a row an offered player may miss before it is searched for again. */
        const val MISSED_PINGS = 3

        /** How often a refused pairing is tried again, or this remote's own player looked for while another is offered. */
        const val RETRY_PAIRING_MS = 10_000L
    }
}
