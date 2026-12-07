package app.carapp.remote

import app.carapp.protocol.Command
import app.carapp.protocol.LibraryResponse
import app.carapp.protocol.PROTOCOL_VERSION
import app.carapp.protocol.PlayerState
import app.carapp.protocol.ServerMessage
import app.carapp.remote.net.Connector
import app.carapp.remote.net.Discovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ConnectionStatus { Searching, Connected, NotConnected, VersionMismatch }

data class RemoteUiState(
    val status: ConnectionStatus = ConnectionStatus.Searching,
    val player: PlayerState? = null,
    val library: LibraryResponse? = null,
)

/**
 * Finds the Android, keeps one socket to it, and shows only what it reports: [send] never changes
 * [ui]. Call [start], [stop] and [send] from one thread (the UI thread); the work runs on [scope].
 */
class RemoteViewModel(
    private val connector: Connector,
    private val discovery: Discovery,
    private val hostStore: HostStore,
    private val scope: CoroutineScope,
) {
    private val _ui = MutableStateFlow(RemoteUiState())
    val ui: StateFlow<RemoteUiState> = _ui.asStateFlow()

    private val _host = MutableStateFlow<String?>(null)

    /** The connected Android, for thumbnails; `null` unless [ConnectionStatus.Connected]. */
    val host: String? get() = _host.value

    private var job: Job? = null
    private var outbox: Channel<Command>? = null

    // Bumped by every start and stop, so a run that is being cancelled can never write state.
    private var generation = 0

    fun start() {
        if (job != null) return
        val gen = ++generation
        _ui.update { RemoteUiState(library = it.library) }
        job = scope.launch { run(gen) }
    }

    fun stop() {
        val running = job ?: return
        generation++
        job = null
        outbox = null
        running.cancel()
        _host.value = null
        _ui.update { RemoteUiState(library = it.library) }
    }

    /** Does nothing unless [ConnectionStatus.Connected]. */
    fun send(command: Command) {
        if (_ui.value.status != ConnectionStatus.Connected) return
        outbox?.trySend(command)
    }

    suspend fun thumb(videoId: String): ByteArray? {
        val h = host ?: return null
        return connector.thumb(h, videoId)
    }

    private fun alive(gen: Int) = gen == generation

    private fun mutate(gen: Int, change: (RemoteUiState) -> RemoteUiState) {
        if (alive(gen)) _ui.update(change)
    }

    private suspend fun run(gen: Int) {
        var failedFinds = 0
        var retries = 0
        while (true) {
            val found = discovery.find(hostStore.lastHost)
            if (found == null) {
                failedFinds++
            } else {
                failedFinds = 0
                mutate(gen) { it.copy(status = ConnectionStatus.Searching) }
                if (connectAndServe(gen, found)) retries = 0
            }
            if (!alive(gen)) return
            leaveConnection(gen, keepNotConnected = found == null && failedFinds >= MAX_FAILED_FINDS)
            delay(retryDelayMs(retries++))
        }
    }

    private fun leaveConnection(gen: Int, keepNotConnected: Boolean) {
        if (!alive(gen)) return
        outbox = null
        _host.value = null
        mutate(gen) {
            it.copy(
                status = if (keepNotConnected) ConnectionStatus.NotConnected else ConnectionStatus.Searching,
                player = null,
            )
        }
    }

    /** One socket's life. Returns true when the Android sent a matching state. */
    private suspend fun connectAndServe(gen: Int, host: String): Boolean {
        val link = try {
            connector.open(host)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            return false
        }
        val commands = Channel<Command>(Channel.UNLIMITED)
        var gotState = false
        try {
            coroutineScope {
                launch {
                    for (command in commands) link.send(command)
                }
                var fetchedRevision: Int? = null
                var libraryJob: Job? = null
                link.messages.collect { message ->
                    if (!alive(gen) || message !is ServerMessage.State) return@collect
                    val state = message.state
                    if (state.protocolVersion != PROTOCOL_VERSION) {
                        outbox = null
                        _host.value = null
                        mutate(gen) { it.copy(status = ConnectionStatus.VersionMismatch, player = null) }
                        return@collect
                    }
                    gotState = true
                    if (outbox == null) {
                        outbox = commands
                        _host.value = host
                        if (hostStore.lastHost != host) hostStore.lastHost = host
                    }
                    mutate(gen) { it.copy(status = ConnectionStatus.Connected, player = state) }
                    if (state.libraryRevision != fetchedRevision) {
                        fetchedRevision = state.libraryRevision
                        libraryJob?.cancel()
                        libraryJob = launch {
                            val library = connector.library(host) ?: return@launch
                            mutate(gen) { it.copy(library = library) }
                        }
                    }
                }
                // The socket is closed: stop the sender and any library fetch still running.
                coroutineContext.cancelChildren()
            }
        } finally {
            commands.close()
        }
        return gotState
    }

    private fun retryDelayMs(retries: Int): Long = when (retries) {
        0 -> 1_000L
        1 -> 2_000L
        else -> 5_000L
    }

    private companion object {
        const val MAX_FAILED_FINDS = 3
    }
}
