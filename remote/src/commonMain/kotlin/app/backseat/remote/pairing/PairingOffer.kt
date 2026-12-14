package app.backseat.remote.pairing

import app.backseat.protocol.secure.Pairing
import app.backseat.remote.net.PairOutcome

/**
 * A player this remote could pair with, on one link: Wi-Fi's (the player found on the network) or
 * Bluetooth's (the player connected to). [open] follows the player's pairing mode as last heard.
 */
interface PairingOffer {
    val open: Boolean

    /**
     * One pairing exchange with [code] (six digits). The pairing it makes goes to [keep], on the
     * caller's thread, the moment the exchange has made it (see `MessagePipe.pair`): before
     * [PairOutcome.Paired] is returned, and also when the caller is cancelled after that moment, so a
     * remote the player has kept is never lost on the way back. [keep] stores it.
     */
    suspend fun pair(code: String, keep: (Pairing) -> Unit): PairOutcome
}
