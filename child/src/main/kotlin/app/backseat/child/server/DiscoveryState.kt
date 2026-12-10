package app.backseat.child.server

/**
 * The bookkeeping behind Bonjour advertising, free of Android so it can be tested: which Wi-Fi
 * networks are up, whether we want to be registered, and the one-step-at-a-time register/unregister
 * sequence. Main thread only.
 *
 * A registration is identified by an id and is kept until [released] is called for it; a new one is
 * made only after that.
 */
class DiscoveryState(private val actions: Actions) {

    interface Actions {
        /** Starts registering [id]. May throw; the state then retries later. */
        fun register(id: Int)

        /** Starts unregistering [id]. Throws [IllegalArgumentException] if it was never registered. */
        fun unregister(id: Int)

        /** Asks for [sync] to be called again after a pause. */
        fun retryLater()
    }

    private val wifi = mutableSetOf<Any>()
    private var stopped = true
    private var current: Int? = null
    private var unregistering = false
    private var nextId = 0

    fun start() {
        stopped = false
        sync()
    }

    fun stop() {
        stopped = true
        wifi.clear()
        sync()
    }

    /** A Wi-Fi network came up; Wi-Fi counts as up while any is. */
    fun wifiAvailable(network: Any) {
        wifi += network
        sync()
    }

    fun wifiLost(network: Any) {
        wifi -= network
        sync()
    }

    /** Registration [id] failed instead of completing. */
    fun failed(id: Int) {
        if (current != id) return
        current = null
        unregistering = false // a pending unregistration will not be answered now
        actions.retryLater()
    }

    /** Registration [id] is gone (unregistered, or unregistration failed). */
    fun released(id: Int) {
        if (current != id) return
        current = null
        unregistering = false
        sync() // the wish may have changed meanwhile
    }

    /** Brings the registration in line with what is wanted, one step at a time. */
    fun sync() {
        val wanted = wifi.isNotEmpty() && !stopped
        val id = current
        if (id != null) {
            if (wanted || unregistering) return
            unregistering = true
            try {
                actions.unregister(id)
            } catch (e: IllegalArgumentException) {
                current = null
                unregistering = false
                sync()
            }
            return
        }
        if (!wanted) return
        val next = nextId++
        current = next
        try {
            actions.register(next)
        } catch (e: RuntimeException) {
            current = null
            actions.retryLater()
        }
    }
}
