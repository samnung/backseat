package app.backseat.child.core

/** Digits in a PIN. */
const val PIN_LENGTH = 4

/**
 * True for exactly four digits 0-9 that are not all the same: a child resting a finger in a corner and
 * then pressing one key four times must not hit the PIN.
 */
fun isAcceptablePin(pin: String): Boolean =
    pin.length == PIN_LENGTH && pin.all { it in '0'..'9' } && pin.toSet().size > 1

/**
 * True when [typed] is [expected]; always false while no PIN is set. Compares every character whatever
 * the result so far, so the time taken does not tell where they differ.
 */
internal fun pinMatches(expected: String?, typed: String): Boolean {
    if (expected == null) return false
    var difference = typed.length xor expected.length
    for (i in expected.indices) {
        difference = difference or (expected[i].code xor typed.getOrElse(i) { '\u0000' }.code)
    }
    return difference == 0
}
