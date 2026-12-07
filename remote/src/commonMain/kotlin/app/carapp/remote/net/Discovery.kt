package app.carapp.remote.net

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Finds the Android on the iPhone's hotspot (`172.20.10.2` .. `.14`). */
class Discovery(
    private val connector: Connector,
    private val hosts: List<String> = (2..14).map { "172.20.10.$it" },
) {
    /**
     * The remembered host first (even outside the hotspot range), with a 700 ms head start; if it
     * has not answered by then, all [hosts] are pinged at once while its own ping keeps running up
     * to 1 500 ms, so a slow Android is not starved. The first answer wins and ends the rest.
     */
    suspend fun find(lastHost: String?): String? = withTimeoutOrNull(OVERALL_BOUND_MS) {
        coroutineScope {
            val answers = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)
            var pending = 0
            if (lastHost != null) {
                val last = async { connector.ping(lastHost, SWEEP_TIMEOUT_MS) }
                // The timeout may cancel the wait at the very moment the ping completes, so the
                // result is read from the deferred afterwards, never from the wait itself.
                withTimeoutOrNull(LAST_HOST_HEAD_START_MS) { last.await() }
                if (last.isCompleted) {
                    if (last.await()) {
                        coroutineContext.cancelChildren()
                        return@coroutineScope lastHost
                    }
                } else {
                    pending++
                    launch { answers.send(lastHost to last.await()) }
                }
            }
            for (host in hosts.filter { it != lastHost }) {
                pending++
                launch { answers.send(host to connector.ping(host, SWEEP_TIMEOUT_MS)) }
            }
            var winner: String? = null
            while (pending > 0 && winner == null) {
                val (host, ok) = answers.receive()
                pending--
                if (ok) winner = host
            }
            coroutineContext.cancelChildren()
            winner
        }
    }

    private companion object {
        const val LAST_HOST_HEAD_START_MS = 700L
        const val SWEEP_TIMEOUT_MS = 1_500L

        /** Head start plus sweep window: whatever a connector does, `find` is over by then. */
        const val OVERALL_BOUND_MS = LAST_HOST_HEAD_START_MS + SWEEP_TIMEOUT_MS
    }
}
