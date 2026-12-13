package app.backseat.remote.pairing

import app.backseat.remote.net.PairOutcome

/**
 * A player this remote could pair with, on one link: Wi-Fi's (the player found on the network) or
 * Bluetooth's (the player connected to). [open] follows the player's pairing mode as last heard.
 */
interface PairingOffer {
    val open: Boolean

    /** One pairing exchange with [code] (six digits); the caller keeps the pairing it gives. */
    suspend fun pair(code: String): PairOutcome
}
