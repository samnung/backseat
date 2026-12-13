package app.backseat.child.pairing

import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.PlayerPairing
import app.backseat.protocol.secure.SystemCrypto
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the pairing screen shows. */
sealed interface PairingMode {
    data object Closed : PairingMode

    /** [code] pairs until [endsAt] (on the desk's clock); [lastFailed] when the code before it was spent on a failed attempt. */
    data class Open(val code: String, val endsAt: Long, val lastFailed: Boolean) : PairingMode
}

/**
 * Pairing mode, shared by both links: the code, its window, the failed attempts, and one exchange at a
 * time. Safe from any thread.
 *
 * A code is good for one attempt. Once the player has revealed anything of it, an exchange that does
 * not end paired costs the code: a new one is shown, and after [maxFailures] pairing mode closes.
 * [clock] is monotonic ms, the one the screen compares [PairingMode.Open.endsAt] with; the timers run
 * in [scope]. [random] draws the codes.
 *
 * Locks are taken in one order only: desk, registry, store, vault; none of them calls back up. So
 * `registry.add` runs under the desk's lock on purpose: the remote is kept, and pairing mode closed,
 * in one step that no other exchange or button can come between.
 */
class PairingDesk(
    private val registry: RemoteRegistry,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val random: (Int) -> ByteArray = SystemCrypto::random,
    private val window: Duration = 2.minutes,
    private val idle: Duration = 5.seconds,
    private val maxFailures: Int = 3,
) {
    /** One pairing exchange, fed the remote's messages by its link. */
    interface Exchange {
        /** The messages to send back, in order (there may be none). Once [over], the Failed(Closed) message. */
        fun receive(message: ByteArray): List<ByteArray>

        /** True once it paired, failed, was ended, or pairing mode closed or changed code under it. */
        val over: Boolean

        /** The link gave up on it (the remote went away). Counts as a failed attempt if the player had revealed. */
        fun end()
    }

    private val lock = Any()

    private val _mode = MutableStateFlow<PairingMode>(PairingMode.Closed)
    val mode: StateFlow<PairingMode> = _mode.asStateFlow()

    private val _added = MutableSharedFlow<PairedRemote>(extraBufferCapacity = 8)

    /** Each remote as it pairs. */
    val added: SharedFlow<PairedRemote> = _added.asSharedFlow()

    // Guarded by lock. A code's number changes with every new code and on closing: an exchange holds
    // the number it began under, and is over once it differs.
    private var codeNumber = 0L
    private var windowNumber = 0L
    private var failures = 0
    private var windowJob: Job? = null
    private var current: Running? = null

    /** Opens pairing mode, or opens it anew: a new code, no failures, a whole window. */
    fun open() = synchronized(lock) {
        failures = 0
        codeNumber++
        _mode.value = PairingMode.Open(newCode(), clock() + window.inWholeMilliseconds, lastFailed = false)
        windowJob?.cancel()
        val number = ++windowNumber
        windowJob = scope.launch {
            delay(window)
            // A window opened again while this one was ending is not this one's to close.
            synchronized(lock) { if (windowNumber == number) closeLocked() }
        }
    }

    fun close() = synchronized(lock) { closeLocked() }

    /** A new exchange, or null while pairing mode is closed or another exchange is not over. */
    fun begin(): Exchange? {
        synchronized(lock) {
            closeIfTimeIsUpLocked()
            val mode = _mode.value as? PairingMode.Open ?: return null
            if (current?.overLocked() == false) return null
            val exchange = Running(codeNumber, PlayerPairing(mode.code, registry.playerId, PairingWire.newId()))
            current = exchange
            exchange.heard()
            return exchange
        }
    }

    // The window's timer may run late (a busy or paused scope); the clock decides whether a code still pairs.
    private fun closeIfTimeIsUpLocked() {
        val mode = _mode.value as? PairingMode.Open ?: return
        if (clock() >= mode.endsAt) closeLocked()
    }

    private fun closeLocked() {
        windowJob?.cancel()
        windowJob = null
        windowNumber++
        codeNumber++
        _mode.value = PairingMode.Closed
    }

    // A failed attempt spends the code; the time left stays as it was.
    private fun failedLocked() {
        failures++
        if (failures >= maxFailures) return closeLocked()
        val mode = _mode.value as? PairingMode.Open ?: return
        codeNumber++
        _mode.value = PairingMode.Open(newCode(), mode.endsAt, lastFailed = true)
    }

    // Uniform over 000000..999999: a 32-bit draw at or past the last whole million is drawn again,
    // since a plain modulo would make the codes below 967296 a little likelier.
    private fun newCode(): String {
        while (true) {
            val bytes = random(4)
            check(bytes.size == 4) { "the random source gave ${bytes.size} bytes, not 4" }
            val value = bytes.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
            if (value < CODE_DRAW_LIMIT) return (value % CODES).toString().padStart(6, '0')
        }
    }

    private inner class Running(private val number: Long, private val pairing: PlayerPairing) : Exchange {
        // Guarded by lock, as all the desk's state.
        private var finished = false
        private var heardNumber = 0L
        private var idleJob: Job? = null

        override val over: Boolean get() = synchronized(lock) { overLocked() }

        fun overLocked(): Boolean = finished || number != codeNumber

        override fun receive(message: ByteArray): List<ByteArray> {
            synchronized(lock) {
                closeIfTimeIsUpLocked()
                if (overLocked()) {
                    finish()
                    return listOf(PairingWire.failed(PairingFailure.Closed))
                }
                heard()
                return when (val step = pairing.receive(message)) {
                    is PlayerPairing.Step.Send -> step.messages
                    is PlayerPairing.Step.Paired -> {
                        finish()
                        // The registry and the store never call back into the desk, and tryEmit does not wait.
                        _added.tryEmit(registry.add(step.remoteId, step.name, step.key))
                        closeLocked()
                        emptyList()
                    }
                    is PlayerPairing.Step.Failed -> {
                        finish()
                        if (pairing.revealed) failedLocked()
                        step.messages
                    }
                }
            }
        }

        override fun end() {
            synchronized(lock) {
                closeIfTimeIsUpLocked()
                // One that is already over (paired, failed, or its code gone) has nothing left to cost.
                val costsTheCode = !overLocked() && pairing.revealed
                finish()
                if (costsTheCode) failedLocked()
            }
        }

        // Restarts the idle limit; a timer a later message replaced does nothing when it fires.
        fun heard() {
            idleJob?.cancel()
            val heard = ++heardNumber
            idleJob = scope.launch {
                delay(idle)
                synchronized(lock) { if (heardNumber == heard) end() }
            }
        }

        private fun finish() {
            finished = true
            idleJob?.cancel()
            idleJob = null
        }
    }

    private companion object {
        const val CODES = 1_000_000L

        /** The largest multiple of [CODES] that fits in 32 bits. */
        const val CODE_DRAW_LIMIT = 4_294_000_000L
    }
}
