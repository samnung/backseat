package app.carapp.remote.net

import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Finds the Android on the iPhone's hotspot (`172.20.10.2` .. `.14`). */
class Discovery(
    private val connector: Connector,
    private val hosts: List<String> = (2..14).map { "172.20.10.$it" },
) {
    /** The remembered host first (even outside the hotspot range), then all [hosts] at once. */
    suspend fun find(lastHost: String?): String? {
        if (lastHost != null && connector.ping(lastHost, LAST_HOST_TIMEOUT_MS)) return lastHost
        val candidates = hosts.filter { it != lastHost }
        if (candidates.isEmpty()) return null
        return coroutineScope {
            val answers = Channel<String?>(candidates.size)
            for (host in candidates) {
                launch { answers.send(host.takeIf { connector.ping(it, SWEEP_TIMEOUT_MS) }) }
            }
            var winner: String? = null
            for (i in candidates.indices) {
                winner = answers.receive()
                if (winner != null) {
                    coroutineContext.cancelChildren()
                    break
                }
            }
            winner
        }
    }

    private companion object {
        const val LAST_HOST_TIMEOUT_MS = 700L
        const val SWEEP_TIMEOUT_MS = 1_500L
    }
}
