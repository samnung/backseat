package app.backseat.remote.net

import app.backseat.protocol.PingInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A player that answered: where, and what it said. */
class Found(val host: String, val info: PingInfo)

/**
 * Finds the Android: by sweeping the hosts [sweep] lists (the iPhone's hotspot, `172.20.10.2` ..
 * `.14`, and on Android also the phone's own networks, see [sweepHosts]), and on any network through
 * [browser] (Bonjour). [sweep] is read once per search, when the sweep starts.
 */
class Discovery(
    private val connector: Connector,
    private val sweep: () -> List<String>,
    private val browser: ServiceBrowser = NoServiceBrowser,
) {
    /** A fixed sweep list. */
    constructor(
        connector: Connector,
        hosts: List<String> = HOTSPOT_HOSTS,
        browser: ServiceBrowser = NoServiceBrowser,
    ) : this(connector, { hosts }, browser)

    private sealed interface Event {
        class Answer(val host: String, val info: PingInfo?) : Event
        data class Browsed(val host: String) : Event
        data object BrowseEnded : Event
    }

    /**
     * The remembered host first (even outside the hotspot range), with a 150 ms head start, so a
     * right one connects without any other traffic; if it has not answered by then, all [sweep] hosts are
     * pinged at once and [browser] is collected, each host it finds pinged too, while the remembered
     * host's own ping keeps running up to 1 500 ms, so a slow Android is not starved. Every host is
     * pinged once. Over by the overall bound whatever the connector or the browser does; sooner when
     * every ping has answered and the browser has finished.
     *
     * Without [player], the first answer wins and ends the rest, the browse included. With it, the
     * first answer from that player wins; another player's answer is returned only when the search
     * ends without one from it (the first such answer), so with two players in reach this remote's own
     * wins even when the other answers first.
     */
    suspend fun find(lastHost: String?, player: String?): Found? {
        var fallback: Found? = null
        // True for the player looked for; any other answer is kept, the first one, in case it is the only one.
        fun wins(host: String, info: PingInfo?): Boolean {
            if (info == null) return false
            if (player == null || info.player == player) return true
            if (fallback == null) fallback = Found(host, info)
            return false
        }
        val winner = withTimeoutOrNull(OVERALL_BOUND_MS) {
            coroutineScope {
                val events = Channel<Event>(Channel.UNLIMITED)
                val tried = mutableSetOf<String>()
                var pending = 0
                if (lastHost != null) {
                    tried += lastHost
                    val last = async { connector.ping(lastHost, SWEEP_TIMEOUT_MS) }
                    // The timeout may cancel the wait at the very moment the ping completes, so the
                    // result is read from the deferred afterwards, never from the wait itself.
                    withTimeoutOrNull(LAST_HOST_HEAD_START_MS) { last.await() }
                    if (last.isCompleted) {
                        val info = last.await()
                        if (wins(lastHost, info)) {
                            coroutineContext.cancelChildren()
                            return@coroutineScope Found(lastHost, info!!)
                        }
                    } else {
                        pending++
                        launch { events.send(Event.Answer(lastHost, last.await())) }
                    }
                }
                fun ping(host: String) {
                    if (!tried.add(host)) return
                    pending++
                    launch { events.send(Event.Answer(host, connector.ping(host, SWEEP_TIMEOUT_MS))) }
                }
                sweep().forEach(::ping)
                var browsing = true
                launch {
                    try {
                        browser.browse().collect { events.send(Event.Browsed(it)) }
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        // A browser that fails finds nothing; the sweep goes on.
                    }
                    events.send(Event.BrowseEnded)
                }
                var winner: Found? = null
                while ((pending > 0 || browsing) && winner == null) {
                    when (val event = events.receive()) {
                        is Event.Answer -> {
                            pending--
                            if (wins(event.host, event.info)) winner = Found(event.host, event.info!!)
                        }
                        is Event.Browsed -> ping(event.host)
                        Event.BrowseEnded -> browsing = false
                    }
                }
                coroutineContext.cancelChildren()
                winner
            }
        }
        return winner ?: fallback
    }

    private companion object {
        const val LAST_HOST_HEAD_START_MS = 150L
        const val SWEEP_TIMEOUT_MS = 1_500L

        /**
         * Whatever a connector or browser does, `find` is over by then. Beyond the sweep window
         * (head start plus 1 500 ms) it leaves a Bonjour answer about two seconds to arrive and be
         * pinged; a later one is found by the next attempt.
         */
        const val OVERALL_BOUND_MS = 2_200L
    }
}
