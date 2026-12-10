package app.backseat.remote.net

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Hosts of players announced on the local network, as they are found. Android-free and iOS-free.
 *
 * Each item is a host [KtorConnector] can use (an IPv4 address or a `.local` name). Browsing runs
 * only while the flow is collected; cancelling the collector stops it.
 */
fun interface ServiceBrowser {
    fun browse(): Flow<String>
}

/** Finds nothing: the desktop development app, and the iOS development host override. */
val NoServiceBrowser = ServiceBrowser { emptyFlow() }
