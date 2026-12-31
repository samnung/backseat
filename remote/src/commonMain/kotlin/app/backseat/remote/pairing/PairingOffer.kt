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
     * One pairing exchange with [code] (six digits). The pairing it makes goes to [keep], once, on the
     * caller's thread, before [PairOutcome.Paired] is returned, and also when the caller is cancelled
     * after the exchange made it, so a remote the player has kept is never lost on the way back. [keep]
     * stores it. Over Wi-Fi that is once the player has closed the exchange (`Connector.pair`); over
     * Bluetooth the moment the last message is out (`MessagePipe.pair`), as the player answers nothing
     * after it.
     */
    suspend fun pair(code: String, keep: (Pairing) -> Unit): PairOutcome
}
