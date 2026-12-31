package app.backseat.child.ui

import app.backseat.child.pairing.PairedRemote

/** Minutes and seconds from [now] to [endsAt] (both ms on one clock), rounded up, so 0:00 means over; never negative. */
fun timeLeft(endsAt: Long, now: Long): Pair<Int, Int> {
    val seconds = ((endsAt - now).coerceAtLeast(0) + 999) / 1000
    return (seconds / 60).toInt() to (seconds % 60).toInt()
}

/** A six-digit pairing code in two groups, to read it from the front seat: `000123` is `000 123`. */
fun groupedCode(code: String): String = code.chunked(3).joinToString(" ")

/** Whether [now] holds a remote that was not among the ids [before]: one was paired meanwhile. */
fun wasAdded(before: Set<String>, now: List<PairedRemote>): Boolean = now.any { it.id !in before }
