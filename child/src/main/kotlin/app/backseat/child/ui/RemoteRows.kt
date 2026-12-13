package app.backseat.child.ui

/** Minutes and seconds from [now] to [endsAt] (both ms on one clock); never negative. */
fun timeLeft(endsAt: Long, now: Long): Pair<Int, Int> {
    val seconds = (endsAt - now).coerceAtLeast(0) / 1000
    return (seconds / 60).toInt() to (seconds % 60).toInt()
}

/** A six-digit pairing code in two groups, to read it from the front seat: `000123` is `000 123`. */
fun groupedCode(code: String): String = code.chunked(3).joinToString(" ")
