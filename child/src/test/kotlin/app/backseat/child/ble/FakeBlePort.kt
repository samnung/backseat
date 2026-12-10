package app.backseat.child.ble

import app.backseat.protocol.BleCodec
import app.backseat.protocol.BleFraming
import app.backseat.protocol.BleInfo
import app.backseat.protocol.BleReply
import app.backseat.protocol.BleRequest

/**
 * A GATT server that records what [BleLink] asked of it and plays the phones' side. Phones are bonded
 * only when listed in [bonded]. Notifications are acknowledged at once unless [autoAck] is off; then
 * [ack] does it. Not thread-safe: the tests run on one thread.
 */
class FakeBlePort : BlePort {
    private var onEvent: ((BleEvent) -> Unit)? = null

    var started = 0
        private set
    var stopped = 0
        private set

    val bonded = mutableSetOf<String>()
    val names = mutableMapOf<String, String>()
    val sizes = mutableMapOf<String, Int>()

    /** Every answer given: device, request id, ok. */
    val answers = mutableListOf<Triple<String, Int, Boolean>>()

    /** Fragments sent, per device, in order; one that failed is taken out again. */
    val sent = mutableMapOf<String, MutableList<ByteArray>>()
    val disconnects = mutableListOf<String>()

    var info: ByteArray = ByteArray(0)
        private set

    /** Acknowledge each notification at once. */
    var autoAck = true

    /** When false, [notify] refuses (the system's queue is busy). */
    var acceptNotify = true

    /** Devices with a notification sent and not yet acknowledged. */
    private val inFlight = mutableSetOf<String>()

    /** Set when a notification was sent to a device whose last one had not been acknowledged. */
    var overlapped = false
        private set

    private var nextRequestId = 1

    override fun start(onEvent: (BleEvent) -> Unit) {
        started++
        this.onEvent = onEvent
    }

    override fun stop() {
        stopped++
        onEvent = null
    }

    override fun setInfo(value: ByteArray) {
        info = value
    }

    override fun notify(device: String, fragment: ByteArray): Boolean {
        if (!acceptNotify) return false
        if (device in inFlight) overlapped = true
        inFlight += device
        sent.getOrPut(device) { mutableListOf() } += fragment
        if (autoAck) ack(device)
        return true
    }

    override fun answer(device: String, requestId: Int, ok: Boolean) {
        answers += Triple(device, requestId, ok)
    }

    override fun isBonded(device: String) = device in bonded

    override fun fragmentSize(device: String) = sizes[device] ?: 20

    override fun nameOf(device: String): String? = names[device]

    override fun disconnect(device: String) {
        disconnects += device
    }

    // --- The phones' side ---

    fun emit(event: BleEvent) {
        checkNotNull(onEvent) { "not started" }(event)
    }

    /** The notification under way to [device] went out, or failed. */
    fun ack(device: String, ok: Boolean = true) {
        check(inFlight.remove(device)) { "nothing under way to $device" }
        if (!ok) sent.getValue(device).removeAt(sent.getValue(device).lastIndex) // it never reached the phone
        emit(BleEvent.NotificationSent(device, ok))
    }

    fun inFlight(device: String) = device in inFlight

    /** Writes [request] from [device], one fragment per write; returns the request ids used. */
    fun write(device: String, request: BleRequest, size: Int = fragmentSize(device)): List<Int> =
        writeBytes(device, BleCodec.encode(request), size)

    fun writeBytes(device: String, message: ByteArray, size: Int = fragmentSize(device)): List<Int> =
        BleFraming.split(message, size).map { writeFragment(device, it) }

    fun writeFragment(device: String, fragment: ByteArray): Int {
        val id = nextRequestId++
        emit(BleEvent.Written(device, id, fragment))
        return id
    }

    fun subscribe(device: String, on: Boolean = true): Int {
        val id = nextRequestId++
        emit(BleEvent.Subscribed(device, id, on))
        return id
    }

    /** The answer to request [id], or null if none was given. */
    fun answerTo(id: Int): Boolean? = answers.singleOrNull { it.second == id }?.third

    /** Every complete message sent to [device], decoded; checks that one message's fragments were never mixed with another's. */
    fun replies(device: String): List<BleReply> {
        val assembler = BleFraming.Assembler()
        var expected = 0
        val out = mutableListOf<BleReply>()
        sent[device].orEmpty().forEachIndexed { i, fragment ->
            val header = fragment[0].toInt() and 0xFF
            check(header and 0x7F == expected) { "fragment $i of $device has index ${header and 0x7F}, expected $expected" }
            expected = if (header and 0x80 != 0) 0 else (expected + 1) and 0x7F
            val message = assembler.accept(fragment)
            if (message != null) out += checkNotNull(BleCodec.decodeReply(message)) { "undecodable: ${message.decodeToString()}" }
        }
        return out
    }

    fun states(device: String) = replies(device).filterIsInstance<BleReply.State>().map { it.state }

    fun pairingInfo(): Boolean = checkNotNull(BleCodec.decodeInfo(info)).let { info -> info.pairing }

    fun infoValue(): BleInfo? = BleCodec.decodeInfo(info)
}
