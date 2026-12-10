package app.backseat.child.lock

/** Wrong PINs in a row after which the pad closes. */
const val PIN_MAX_WRONG = 5

/** How long corner holds are ignored after [PIN_MAX_WRONG] wrong PINs. */
const val PIN_COOL_DOWN_MS = 30_000L

/**
 * Counts wrong PINs in a row. After [PIN_MAX_WRONG] the pad must close and stays closed for
 * [PIN_COOL_DOWN_MS]; then the count starts again. [clock] is monotonic, in ms.
 */
class PinAttempts(private val clock: () -> Long) {
    private var wrongInARow = 0
    private var coolDownEndsAt: Long? = null

    /** False during the cool-down. */
    fun canOpen(): Boolean {
        val endsAt = coolDownEndsAt ?: return true
        if (clock() < endsAt) return false
        coolDownEndsAt = null
        return true
    }

    /** Records a wrong PIN; true when it was the last one allowed, and the pad must close. */
    fun wrong(): Boolean {
        wrongInARow++
        if (wrongInARow < PIN_MAX_WRONG) return false
        wrongInARow = 0
        coolDownEndsAt = clock() + PIN_COOL_DOWN_MS
        return true
    }

    fun right() {
        wrongInARow = 0
    }
}
