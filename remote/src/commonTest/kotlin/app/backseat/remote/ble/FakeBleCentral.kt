package app.backseat.remote.ble

import app.backseat.protocol.BleCodec
import app.backseat.protocol.BleFraming
import app.backseat.protocol.BleInfo
import app.backseat.protocol.Codec
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.HandshakeWire
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.PlayerHandshake
import app.backseat.protocol.secure.PlayerPairing
import app.backseat.protocol.secure.SecureSession
import app.backseat.remote.PLAYER_ID
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.channels.Channel as Queue

/**
 * A player as a central sees it: what it advertises, and how it answers, as the real player's link
 * does (see `app.backseat.protocol.Ble.kt`): the protocol's own [PlayerPairing] and [PlayerHandshake]
 * over the framing, writes before the subscription dropped, the message after Welcome taken as Ready.
 * [id] is its Bluetooth identifier; [playerId] the id its info tells.
 */
class FakePlayer(val id: String, val playerId: String = PLAYER_ID) {
    var info: BleInfo = BleInfo(pairing = false, player = playerId)

    /** Overrides [info] with raw bytes when set. */
    var infoBytes: ByteArray? = null
    var readFails = false
    var subscribeFails = false
    var subscribeHangs = false

    /** Writes still to fail, from the next one on. */
    var writeFailures = 0
    var writeHangs = false
    var maxFragment = 20

    /** The code shown while [info] says pairing mode is open. */
    var code = "123456"

    /** The state sent at once when a session begins; null sends none (the test sends one itself). */
    var firstState: PlayerState? = PlayerState()

    /** False: a pairing finishes on the remote's side, but the player does not keep it (its closing message was lost, say). */
    var keepsPairings = true

    /** Set to leave every Hello unanswered. */
    var silentToHello = false

    /** RemoteKeys still to leave unanswered, from the next one on: the player's answers no longer reach this phone. */
    var silentToRemoteKeys = 0

    /** Set to answer every write with an error, as the real player does on a connection it has let go. */
    var refusesWrites = false

    /** Set to never answer the write that made it keep a pairing (until it is cancelled): the answer is late, say. */
    var hangsAfterKeepingAPairing = false

    /** The remotes it knows: id to key. A pairing adds to it, [forget] removes. */
    val remotes = mutableMapOf<String, ByteArray>()
    val names = mutableMapOf<String, String>()

    var reads = 0
    var subscribes = 0

    /** The remote id of every Hello it got, on any connection. */
    val hellos = mutableListOf<String>()

    /** Fragments written before the subscription: the real player drops them, and a remote should not make any. */
    var writesBeforeSubscription = 0

    /** Every connection made to it, in order. */
    val connections = mutableListOf<FakeBleConnection>()
    val connection: FakeBleConnection get() = connections.last()

    fun knows(pairing: Pairing) {
        remotes[pairing.remoteId] = pairing.key
    }

    /** A parent removes [remoteId] on the player: a session of it ends at once, as the real link does. */
    fun forget(remoteId: String) {
        remotes.remove(remoteId)
        connections.filter { it.sessionOf == remoteId }.forEach { it.drop() }
    }
}

class FakeBleCentral : BleCentral {
    override val radio = MutableStateFlow(BleRadio.On)
    var starts = 0
    val players = mutableMapOf<String, FakePlayer>()

    /** The players in reach, by Bluetooth identifier, in the order a scan sees them. */
    val visible = MutableStateFlow<List<String>>(emptyList())

    /** Set to have a scan report every player in reach again this often, as Android's does; otherwise only on a change. */
    var reportAgainMs: Long? = null
    var scans = 0
    var scanning = 0
        private set
    var connectFails = false
    var connectHangs = false
    val connects = mutableListOf<String>()
    val connections = mutableListOf<FakeBleConnection>()
    val connection: FakeBleConnection get() = connections.last()

    /** True once two GATT operations ran at once on one connection (which the platforms do not allow). */
    val overlapped: Boolean get() = connections.any { it.overlapped }

    fun add(player: FakePlayer, inReach: Boolean = true): FakePlayer {
        players[player.id] = player
        if (inReach) visible.value = visible.value + player.id
        return player
    }

    override fun start() {
        starts++
    }

    override fun scan(): Flow<String> = flow {
        scans++
        scanning++
        try {
            val again = reportAgainMs
            val ticks = if (again == null) {
                flowOf(Unit)
            } else {
                flow {
                    while (true) {
                        emit(Unit)
                        delay(again)
                    }
                }
            }
            emitAll(
                combine(radio, visible, ticks) { r, v, _ -> r to v }
                    .transformWhile { (r, v) ->
                        if (r == BleRadio.On) v.forEach { emit(it) }
                        r == BleRadio.On
                    },
            )
        } finally {
            scanning--
        }
    }

    override suspend fun connect(peripheral: String): BleConnection {
        connects += peripheral
        if (connectHangs) awaitCancellation()
        if (connectFails) throw BleException(BleFailure.Failed, "connect failed")
        val player = players.getValue(peripheral)
        return FakeBleConnection(player).also {
            connections += it
            player.connections += it
        }
    }
}

/** One connection to a [FakePlayer]; the player's side of it runs inside [write]. */
class FakeBleConnection(val player: FakePlayer) : BleConnection {
    override val peripheral: String get() = player.id
    override val maxFragment: Int get() = player.maxFragment
    private val toRemote = Queue<ByteArray>(Queue.UNLIMITED)
    override val notifications: ReceiveChannel<ByteArray> = toRemote

    var subscribed = false
        private set
    var disconnected = false
        private set
    var overlapped = false
        private set
    val written = mutableListOf<ByteArray>()

    /** Every whole message the player put together from [written]. */
    val received = mutableListOf<ByteArray>()

    /** The requests that came in the session. */
    val requests = mutableListOf<Request>()

    /** The remote id of each Hello on this connection. */
    val hellos = mutableListOf<String>()

    private val assembler = BleFraming.Assembler()
    private var exchange: PlayerPairing? = null
    private var handshake: PlayerHandshake? = null
    private var session: SecureSession? = null

    /** The remote whose session runs here; null without one. */
    var sessionOf: String? = null
        private set
    val inSession: Boolean get() = session != null

    /** True while a read, subscription or write is under way: a second one at once is a bug in the remote. */
    private var busy = false

    private suspend fun <T> op(block: suspend () -> T): T {
        if (busy) {
            overlapped = true
            throw AssertionError("two GATT operations at once on one connection")
        }
        if (disconnected) throw BleException(BleFailure.Failed, "not connected")
        busy = true
        try {
            return block()
        } finally {
            busy = false
        }
    }

    override suspend fun readInfo(): ByteArray = op {
        player.reads++
        delay(10)
        if (player.readFails) throw BleException(BleFailure.Failed, "read failed")
        player.infoBytes ?: BleCodec.encode(player.info)
    }

    override suspend fun subscribe(): Unit = op {
        player.subscribes++
        if (player.subscribeHangs) awaitCancellation()
        delay(10)
        if (player.subscribeFails) throw BleException(BleFailure.Failed, "subscribe failed")
        subscribed = true
    }

    override suspend fun write(fragment: ByteArray): Unit = op {
        check(fragment.size <= maxFragment) { "a ${fragment.size}-byte fragment over $maxFragment" }
        if (player.writeHangs) awaitCancellation()
        delay(5)
        if (player.writeFailures > 0) {
            player.writeFailures--
            throw BleException(BleFailure.Failed, "write failed")
        }
        if (player.refusesWrites) throw BleException(BleFailure.Failed, "write not permitted")
        written += fragment
        if (!subscribed) {
            player.writesBeforeSubscription++
            return@op
        }
        val message = assembler.accept(fragment) ?: return@op
        received += message
        val known = player.remotes.size
        take(message)
        if (player.hangsAfterKeepingAPairing && player.remotes.size > known) awaitCancellation()
    }

    override fun disconnect() {
        disconnected = true
        toRemote.close()
    }

    /** The player's side, as its real link has it. */
    private fun take(message: ByteArray) {
        val session = session
        val handshake = handshake
        when {
            session != null -> {
                val plain = session.open(message) ?: return drop()
                Codec.decodeRequest(plain)?.let { requests += it }
            }
            handshake != null -> {
                this.handshake = null
                this.session = handshake.receiveReady(message) ?: return drop()
                sessionOf = handshake.remoteId
                player.firstState?.let { state(it) }
            }
            HandshakeWire.isHandshake(message) -> {
                if (message.size > 1 + 16) message.copyOfRange(1, 17).decodeToString().let { hellos += it; player.hellos += it }
                if (player.silentToHello) return
                val machine = PlayerHandshake(Channel.Ble, keyOf = { player.remotes[it] })
                when (val answer = machine.receiveHello(message)) {
                    is PlayerHandshake.Answer.Welcome -> {
                        this.handshake = machine
                        send(answer.message)
                    }
                    is PlayerHandshake.Answer.NotPaired -> send(answer.message)
                    PlayerHandshake.Answer.Bad -> Unit
                }
            }
            PairingWire.isPairing(message) -> pairing(message)
            else -> Unit
        }
    }

    private fun pairing(message: ByteArray) {
        if (message[0].toInt() == PairingWire.REMOTE_KEY) {
            if (player.silentToRemoteKeys > 0) {
                player.silentToRemoteKeys--
                exchange = null
                return
            }
            if (!player.info.pairing) {
                exchange = null
                send(PairingWire.failed(PairingFailure.Closed))
                return
            }
            exchange = PlayerPairing(player.code, player.playerId, PairingWire.newId())
        }
        val exchange = exchange ?: return
        when (val step = exchange.receive(message)) {
            is PlayerPairing.Step.Send -> step.messages.forEach { send(it) }
            is PlayerPairing.Step.Paired -> {
                if (player.keepsPairings) player.remotes[step.remoteId] = step.key
                player.names[step.remoteId] = step.name
                this.exchange = null
            }
            is PlayerPairing.Step.Failed -> {
                step.messages.forEach { send(it) }
                this.exchange = null
            }
        }
    }

    /** The player sends [message] whole, in fragments as large as the link takes. */
    private fun send(message: ByteArray) {
        check(subscribed) { "the player sends nothing before a subscription" }
        BleFraming.split(message, player.maxFragment).forEach { toRemote.trySend(it) }
    }

    /** The player sends [reply] in the session. */
    fun reply(reply: Reply) {
        val session = checkNotNull(session) { "no session" }
        send(session.seal(Codec.encode(reply)))
    }

    fun state(state: PlayerState) = reply(Reply.State(state))

    /** Raw fragments, as they come. */
    fun fragments(vararg fragments: ByteArray) = fragments.forEach { toRemote.trySend(it) }

    /** The player (or the radio) ends the connection. */
    fun drop() {
        disconnected = true
        toRemote.close()
    }
}
