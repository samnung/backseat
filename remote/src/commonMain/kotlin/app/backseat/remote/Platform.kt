package app.backseat.remote

interface HostStore {
    var lastHost: String?

    /** The Bluetooth identifier of the player this phone paired with; null for none, or once it forgot this phone. */
    var pairedPlayer: String?
}

interface Haptics {
    fun tick()
}

interface KeepAwake {
    fun set(on: Boolean)
}
