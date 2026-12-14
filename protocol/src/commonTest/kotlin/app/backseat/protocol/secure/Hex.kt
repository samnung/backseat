package app.backseat.protocol.secure

/** Bytes from hex digits, so test vectors can be pasted as published; spaces are ignored. */
fun hex(s: String): ByteArray {
    val digits = s.replace(" ", "")
    require(digits.length % 2 == 0) { "odd number of hex digits" }
    return ByteArray(digits.length / 2) { digits.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}

/** Lowercase hex, two digits a byte. */
fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
