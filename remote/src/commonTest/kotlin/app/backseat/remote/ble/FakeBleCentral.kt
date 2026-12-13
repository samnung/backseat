package app.backseat.remote.ble

import app.backseat.protocol.BleCodec
import app.backseat.protocol.BleFraming
import app.backseat.protocol.BleInfo
import app.backseat.protocol.BleReply
import app.backseat.protocol.BleRequest
import app.backseat.protocol.PlayerState
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile

/** A player as a central sees it: what it advertises and how it answers. */
class FakePlayer(val id: String) {
    var info: BleInfo = BleInfo(pairing = false, player = "00112233445566ff")

    /** Overrides [info] with raw bytes when set. */
    var infoBytes: ByteArray? = null
    var readFailure: BleFailure? = null

    /** How each subscription ends, in order (null: success); once empty, every subscription succeeds. */
    val subscribeOutcomes = ArrayDeque<BleFailure?>()

    /** Set to make subscriptions hang (a pairing prompt nobody answers). */
    var subscribeHangs = false

    /** How each write ends, in order (null: success); once empty, every write succeeds. */
    val writeOutcomes = ArrayDeque<BleFailure?>()
    var writeHangs = false
    var maxFragment = 20
    var reads = 0
    var subscribes = 0
}

class FakeBleCentral : BleCentral {
    override val radio = MutableStateFlow(BleRadio.On)
    var starts = 0
    val players = mutableMapOf<String, FakePlayer>()

    /** The players in reach, in the order a scan sees them. */
    val visible = MutableStateFlow<List<String>>(emptyList())
    var scans = 0
    var scanning = 0
        private set
    var connectFailure: BleFailure? = null
    var connectHangs = false
    val connects = mutableListOf<String>()
    val connections = mutableListOf<FakeBleConnection>()
    val connection: FakeBleConnection get() = connections.last()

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
            emitAll(
                combine(radio, visible) { r, v -> r to v }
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
        connectFailure?.let { throw BleException(it, "connect failed") }
        val player = players.getValue(peripheral)
        return FakeBleConnection(player).also { connections += it }
    }
}

class FakeBleConnection(val player: FakePlayer) : BleConnection {
    override val peripheral: String get() = player.id
    override val maxFragment: Int get() = player.maxFragment
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    override val notifications: ReceiveChannel<ByteArray> = incoming

    var subscribed = false
        private set
    var disconnected = false
        private set
    val written = mutableListOf<ByteArray>()
    private val assembler = BleFraming.Assembler()

    /** The requests the player put together from [written]. */
    val requests = mutableListOf<BleRequest>()

    /** True while a read, subscription or write is under way (the port allows one at a time). */
    private var busy = false

    private suspend fun <T> op(block: suspend () -> T): T {
        check(!busy) { "two operations at once on one connection" }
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
        player.readFailure?.let { throw BleException(it, "read failed") }
        player.infoBytes ?: BleCodec.encode(player.info)
    }

    override suspend fun subscribe(): Unit = op {
        player.subscribes++
        if (player.subscribeHangs) awaitCancellation()
        delay(10)
        player.subscribeOutcomes.removeFirstOrNull()?.let { throw BleException(it, "subscribe refused") }
        subscribed = true
    }

    override suspend fun write(fragment: ByteArray): Unit = op {
        check(fragment.size <= maxFragment) { "a ${fragment.size}-byte fragment over $maxFragment" }
        if (player.writeHangs) awaitCancellation()
        delay(5)
        player.writeOutcomes.removeFirstOrNull()?.let { throw BleException(it, "write refused") }
        written += fragment
        assembler.accept(fragment)?.let { requests += checkNotNull(BleCodec.decodeRequest(it)) }
    }

    override fun disconnect() {
        disconnected = true
        incoming.close()
    }

    /** The player sends [reply], fragmented at [fragmentSize]. */
    fun reply(reply: BleReply, fragmentSize: Int = 20) {
        check(subscribed) { "the player sends nothing before a subscription" }
        BleFraming.split(BleCodec.encode(reply), fragmentSize).forEach { incoming.trySend(it) }
    }

    fun state(state: PlayerState) = reply(BleReply.State(state))

    /** Raw fragments, as they come. */
    fun fragments(vararg fragments: ByteArray) = fragments.forEach { incoming.trySend(it) }

    /** The player (or the radio) ends the connection. */
    fun drop() {
        disconnected = true
        incoming.close()
    }
}
