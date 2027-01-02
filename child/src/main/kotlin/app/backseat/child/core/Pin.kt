package app.backseat.child.core

/** Digits in a PIN. */
const val PIN_LENGTH = 4

/**
 * True for exactly four digits 0-9 that are not all the same: a child resting a finger in a corner and
 * then pressing one key four times must not hit the PIN.
 */
fun isAcceptablePin(pin: String): Boolean =
    pin.length == PIN_LENGTH && pin.all { it in '0'..'9' } && pin.toSet().size > 1
