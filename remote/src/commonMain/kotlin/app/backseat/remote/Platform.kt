package app.backseat.remote

interface HostStore {
    var lastHost: String?

    /**
     * The Bluetooth identifier of the player this phone paired with; null for none, or once it forgot
     * this phone. By default nothing is kept (a store without Bluetooth, such as the player's end-to-end
     * test's), so a store written before Bluetooth still compiles.
     */
    var pairedPlayer: String?
        get() = null
        set(@Suppress("UNUSED_PARAMETER") value) = Unit
}

interface Haptics {
    fun tick()
}

interface KeepAwake {
    fun set(on: Boolean)
}
