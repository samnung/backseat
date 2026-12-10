package app.backseat.protocol

/**
 * Cuts a message into fragments small enough for one Bluetooth write or notification, and puts them
 * back together.
 *
 * A fragment is one header byte, then payload; the message is the concatenation of the payloads.
 * Header bit 7 (0x80) is set on the last fragment of a message; bits 0-6 are the fragment's index
 * within the message, counting from 0 and wrapping modulo 128. A message that fits is one fragment
 * with header 0x80; an empty message is the single byte 0x80.
 */
object BleFraming {
    private const val LAST = 0x80
    private const val INDEX_MASK = 0x7F

    /**
     * Splits [message] into fragments of at most [maxFragment] bytes each, header included, so each
     * carries up to `maxFragment - 1` bytes of payload. Every fragment but the last is full.
     *
     * @throws IllegalArgumentException if [maxFragment] is below 2.
     */
    fun split(message: ByteArray, maxFragment: Int): List<ByteArray> {
        require(maxFragment >= 2) { "maxFragment must be at least 2, was $maxFragment" }
        val payload = maxFragment - 1
        val count = maxOf(1, (message.size + payload - 1) / payload)
        return List(count) { i ->
            val from = i * payload
            val to = minOf(from + payload, message.size)
            val header = (i and INDEX_MASK) or (if (i == count - 1) LAST else 0)
            ByteArray(1 + to - from).also {
                it[0] = header.toByte()
                message.copyInto(it, destinationOffset = 1, startIndex = from, endIndex = to)
            }
        }
    }

    /**
     * Puts the fragments of one sender back into messages, one fragment at a time. Not thread-safe:
     * one per sender, fed in arrival order.
     *
     * - A fragment with index 0 starts a new message, dropping any unfinished one. The one exception is
     *   the wrap: when the message under way is at index 127 (or 255, ...), its next fragment has index
     *   0 and continues it. So a sender must never give up on a message part-way and go on with the
     *   next one on the same connection: it finishes it, or disconnects.
     * - A fragment whose index is not the expected next one drops the unfinished message and is itself
     *   ignored (unless its index is 0). With no message under way, only index 0 is expected, so the
     *   rest of a dropped message is ignored up to the next index 0.
     * - A message growing beyond [maxBytes] is dropped; [droppedTooLarge] tells.
     * - An empty fragment (no header) is ignored.
     */
    class Assembler(private val maxBytes: Int = BLE_MAX_MESSAGE_BYTES) {
        private var buffer: ByteArray? = null
        private var size = 0
        private var expected = 0

        /** True when the last [accept] dropped the message under way because it grew beyond the limit. */
        var droppedTooLarge: Boolean = false
            private set

        /** Takes one fragment; returns the whole message when [fragment] was its last, otherwise null. */
        fun accept(fragment: ByteArray): ByteArray? {
            droppedTooLarge = false
            if (fragment.isEmpty()) return null
            val header = fragment[0].toInt() and 0xFF
            val index = header and INDEX_MASK
            val last = header and LAST != 0
            when {
                // First: after index 127 the next fragment of the same message has index 0 again.
                buffer != null && index == expected -> Unit
                index == 0 -> start()
                else -> {
                    reset() // out of order, or a continuation of nothing
                    return null
                }
            }
            val payload = fragment.size - 1
            if (size + payload > maxBytes) {
                reset()
                droppedTooLarge = true
                return null
            }
            append(fragment, payload)
            if (!last) {
                expected = (index + 1) and INDEX_MASK
                return null
            }
            val message = checkNotNull(buffer).copyOf(size)
            reset()
            return message
        }

        private fun start() {
            buffer = ByteArray(INITIAL_CAPACITY)
            size = 0
        }

        private fun append(fragment: ByteArray, payload: Int) {
            var current = checkNotNull(buffer)
            if (size + payload > current.size) {
                current = current.copyOf(maxOf(size + payload, minOf(current.size * 2, maxBytes)))
                buffer = current
            }
            fragment.copyInto(current, destinationOffset = size, startIndex = 1, endIndex = fragment.size)
            size += payload
        }

        private fun reset() {
            buffer = null
            size = 0
            expected = 0
        }

        private companion object {
            const val INITIAL_CAPACITY = 512
        }
    }
}
