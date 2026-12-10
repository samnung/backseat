package app.backseat.remote

import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PlayerState
import app.backseat.protocol.ServerMessage
import app.backseat.remote.net.Connector
import app.backseat.remote.net.Discovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class ConnectionStatus { Searching, Connected, NotConnected, VersionMismatch }

data class RemoteUiState(
    val status: ConnectionStatus = ConnectionStatus.Searching,
    val player: PlayerState? = null,
    val library: LibraryResponse? = null,
)

/**
 * Finds the Android, keeps one socket to it, and shows only what it reports: [send] never changes
 * [ui].
 *
 * [scope] must be confined to one thread (the UI thread) and [start], [stop] and [send] must be
 * called on that thread: the state below is plain fields, safe only because nothing runs in
 * parallel. All work runs on [scope]; nothing blocks.
 *
 * A link that sends nothing at all (no state, no error frame) for [silenceTimeoutMs] is treated as
 * closed: the Android sends its state at least every couple of seconds, and a dead Android sends
 * no FIN.
 *
 * The camera picture ([cameraFrame]) comes over a second socket of its own ([CameraLink]), in a job
 * beside the control loop; nothing it does changes [ui] or touches the control socket.
 */
class RemoteViewModel(
    private val connector: Connector,
    private val discovery: Discovery,
    private val hostStore: HostStore,
    private val scope: CoroutineScope,
    private val silenceTimeoutMs: Long = 6_000,
) {
    private val _ui = MutableStateFlow(RemoteUiState())
    val ui: StateFlow<RemoteUiState> = _ui.asStateFlow()

    private val _host = MutableStateFlow<String?>(null)

    /** The connected Android, for thumbnails; `null` unless [ConnectionStatus.Connected]. */
    val host: String? get() = _host.value

    private val camera = CameraLink(connector)

    /**
     * The newest camera frame (raw JPEG) while [ConnectionStatus.Connected] and the Android reports the
     * camera on; `null` otherwise, before the first frame, and when frames stopped coming. See [CameraLink].
     */
    val cameraFrame: StateFlow<ByteArray?> = camera.frame

    private var job: Job? = null
    private var cameraJob: Job? = null
    private var outbox: Channel<Command>? = null

    fun start() {
        if (job != null) return
        _ui.update { RemoteUiState(library = it.library) }
        job = scope.launch { run() }
        // A job of its own, beside the control loop: nothing on the camera's path can end or delay that.
        cameraJob = scope.launch { camera.follow(cameraHost()) }
    }

    fun stop() {
        val running = job ?: return
        job = null
        outbox = null
        running.cancel()
        cameraJob?.cancel()
        cameraJob = null
        camera.clear()
        _host.value = null
        _ui.update { RemoteUiState(library = it.library) }
    }

    /** Does nothing unless [ConnectionStatus.Connected]. */
    fun send(command: Command) {
        if (_ui.value.status != ConnectionStatus.Connected) return
        outbox?.trySend(command)
    }

    /** The host whose camera to show: only while connected and the Android reports the camera on. */
    private fun cameraHost(): Flow<String?> = combine(_ui, _host) { ui, host ->
        host.takeIf { ui.status == ConnectionStatus.Connected && ui.player?.cameraOn == true }
    }

    suspend fun thumb(videoId: String): ByteArray? {
        val h = host ?: return null
        return connector.thumb(h, videoId)
    }

    /**
     * One attempt after another: find, open, serve until the link ends. An attempt that does not
     * reach a first `State` counts as failed; three failed in a row mean [ConnectionStatus.NotConnected],
     * and retrying goes on. A first `State` resets the count.
     */
    private suspend fun run() {
        var failed = 0
        var waits = 0 // the ladder: 1 s, 2 s, then 5 s; a first State starts it over
        while (true) {
            val gotState = try {
                val host = discovery.find(hostStore.lastHost)
                host != null && connectAndServe(host)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false // whatever went wrong, it is one more failed attempt, never the end of retrying
            }
            if (gotState) {
                failed = 0
                waits = 0
            } else {
                failed++
            }
            outbox = null
            _host.value = null
            _ui.update {
                it.copy(
                    status = if (failed >= MAX_FAILED_ATTEMPTS) ConnectionStatus.NotConnected else ConnectionStatus.Searching,
                    player = null,
                )
            }
            delay(retryDelayMs(waits++))
        }
    }

    /** One socket's life. Returns true when the Android sent a matching state. */
    @OptIn(DelicateCoroutinesApi::class) // CoroutineStart.ATOMIC, see below
    private suspend fun connectAndServe(host: String): Boolean {
        val link = withTimeoutOrNull(OPEN_TIMEOUT_MS) {
            try {
                connector.open(host)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        } ?: return false
        val commands = Channel<Command>(Channel.UNLIMITED)
        var gotState = false
        try {
            coroutineScope {
                /** The revision whose library is shown; set only once its fetch succeeded. */
                var fetchedRevision: Int? = null
                /** The revision being fetched (and retried until it succeeds); null when none is. */
                var fetchingRevision: Int? = null
                var libraryJob: Job? = null
                var watchdog: Job? = null
                lateinit var reader: Job
                fun arm() {
                    watchdog?.cancel()
                    watchdog = launch {
                        delay(silenceTimeoutMs)
                        reader.cancel() // closes the socket
                    }
                }
                // First, and ATOMIC: a link that is open must be collected (which is what closes it)
                // even when this is cancelled before the reader ever got to run.
                reader = launch(start = CoroutineStart.ATOMIC) {
                    link.messages.collect { message ->
                        arm()
                        if (message !is ServerMessage.State) return@collect
                        val state = message.state
                        if (state.protocolVersion != PROTOCOL_VERSION) {
                            outbox = null
                            _host.value = null
                            _ui.update { it.copy(status = ConnectionStatus.VersionMismatch, player = null) }
                            return@collect
                        }
                        gotState = true
                        if (outbox == null) {
                            outbox = commands
                            _host.value = host
                            if (hostStore.lastHost != host) hostStore.lastHost = host
                        }
                        _ui.update { it.copy(status = ConnectionStatus.Connected, player = state) }
                        val revision = state.libraryRevision
                        if (revision != fetchedRevision && revision != fetchingRevision) {
                            fetchingRevision = revision
                            libraryJob?.cancel()
                            // A child of this socket's scope: retrying ends with the socket, and with stop().
                            libraryJob = this@coroutineScope.launch {
                                var attempt = 0
                                while (true) {
                                    val library = connector.library(host)
                                    if (library != null) {
                                        fetchedRevision = revision
                                        fetchingRevision = null
                                        _ui.update { it.copy(library = library) }
                                        return@launch
                                    }
                                    delay(libraryRetryDelayMs(attempt++))
                                }
                            }
                        }
                    }
                }
                val sender = launch {
                    for (command in commands) link.send(command)
                }
                arm() // a link that never sends anything is silent too
                reader.join()
                // The socket is closed: stop the watchdog, the sender and any library fetch still running.
                sender.cancel()
                coroutineContext.cancelChildren()
            }
        } finally {
            commands.close()
        }
        return gotState
    }

    /** Between tries of a failed `/library` fetch while connected: 1 s, 2 s, then every 5 s. */
    private fun libraryRetryDelayMs(attempt: Int): Long = when (attempt) {
        0 -> 1_000L
        1 -> 2_000L
        else -> 5_000L
    }

    private fun retryDelayMs(step: Int): Long = when (step) {
        0 -> 1_000L
        1 -> 2_000L
        else -> 5_000L
    }

    private companion object {
        const val MAX_FAILED_ATTEMPTS = 3
        const val OPEN_TIMEOUT_MS = 3_000L
    }
}
