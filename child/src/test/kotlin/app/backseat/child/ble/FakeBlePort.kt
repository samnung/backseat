package app.backseat.child.ble

import app.backseat.protocol.BleCodec
import app.backseat.protocol.BleFraming
import app.backseat.protocol.BleInfo

/**
 * A GATT server that records what [BleLink] asked of it and plays the phones' side. Notifications are
 * acknowledged at once unless [autoAck] is off; then [ack] does it. Not thread-safe: the tests run on
 * one thread.
 */
class FakeBlePort : BlePort {
    private var onEvent: ((BleEvent) -> Unit)? = null

    var started = 0
        private set
    var stopped = 0
        private set

    val sizes = mutableMapOf<String, Int>()

    /** Every answer given: device, request id, success. */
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

    /** Hears every fragment sent, as it goes out: the phone's side of a bridge to a real central's code. */
    var onNotify: (device: String, fragment: ByteArray) -> Unit = { _, _ -> }

    /** Hears every [disconnect] the link asks for. */
    var onDisconnect: (device: String) -> Unit = {}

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
        onNotify(device, fragment)
        if (autoAck) ack(device)
        return true
    }

    override fun answer(device: String, requestId: Int, ok: Boolean) {
        answers += Triple(device, requestId, ok)
    }

    override fun fragmentSize(device: String) = sizes[device] ?: 20

    override fun disconnect(device: String) {
        disconnects += device
        onDisconnect(device)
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

    /** Writes [message] from [device], one fragment per write; returns the request ids used. */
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

    /** Request [id] was answered once, with success. */
    fun answered(id: Int): Boolean = answers.singleOrNull { it.second == id }?.third == true

    /** Request [id] was answered once, with an error. */
    fun refused(id: Int): Boolean = answers.singleOrNull { it.second == id }?.third == false

    /** The answer to request [id]: true for success, false for an error, null while there is none. */
    fun answerTo(id: Int): Boolean? = answers.lastOrNull { it.second == id }?.third

    /** Every complete message sent to [device], as sent; checks that one message's fragments were never mixed with another's. */
    fun messages(device: String): List<ByteArray> {
        val assembler = BleFraming.Assembler()
        var expected = 0
        val out = mutableListOf<ByteArray>()
        sent[device].orEmpty().forEachIndexed { i, fragment ->
            val header = fragment[0].toInt() and 0xFF
            check(header and 0x7F == expected) { "fragment $i of $device has index ${header and 0x7F}, expected $expected" }
            expected = if (header and 0x80 != 0) 0 else (expected + 1) and 0x7F
            assembler.accept(fragment)?.let { out += it }
        }
        return out
    }

    fun infoValue(): BleInfo? = BleCodec.decodeInfo(info)
}
