package app.backseat.remote

interface HostStore {
    var lastHost: String?
}

interface Haptics {
    fun tick()
}

interface KeepAwake {
    fun set(on: Boolean)
}
