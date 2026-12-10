package app.backseat.child.ble

/**
 * The GATT server and advertiser, as [BleLink] sees them: phones are their Bluetooth addresses.
 * [AndroidBlePort] is the real one; tests use a fake. Every method may be called from any thread and
 * must never throw.
 *
 * The service (see `app.backseat.protocol.BLE_SERVICE_UUID`) has the info characteristic, which the
 * port answers by itself with the value last given to [setInfo], and the two data characteristics,
 * whose requests come in as [BleEvent]s. Writes the link does not take (prepared writes, an offset,
 * writes to anything else) are answered by the port and never reach [BleLink].
 */
interface BlePort {
    /**
     * Starts serving and advertising, now or as soon as Bluetooth can be used, for as long as it can,
     * until [stop]. [onEvent] receives every event from then on, from any thread.
     */
    fun start(onEvent: (BleEvent) -> Unit)

    /** Stops advertising and closes the server; no event follows. */
    fun stop()

    /** The value of the info characteristic from now on. */
    fun setInfo(value: ByteArray)

    /**
     * Sends [fragment] to [device] as one notification of the "from player" characteristic. True when
     * the system took it: then one [BleEvent.NotificationSent] for [device] follows, unless it disconnects.
     * Only one may be under way per device.
     */
    fun notify(device: String, fragment: ByteArray): Boolean

    /** Answers write request [requestId] of [device]: success, or "insufficient authorization". */
    fun answer(device: String, requestId: Int, ok: Boolean)

    /** [device] is bonded with this phone. */
    fun isBonded(device: String): Boolean

    /** The largest fragment [device] can be sent now, in bytes: its ATT MTU less 3, at most 512, at least 20. */
    fun fragmentSize(device: String): Int

    /** [device]'s Bluetooth name, if known. */
    fun nameOf(device: String): String?

    /** Drops the connection to [device]. */
    fun disconnect(device: String)
}

/** What happens on the GATT server. [device] is always the phone's Bluetooth address. */
sealed interface BleEvent {
    data class Connected(val device: String) : BleEvent

    data class Disconnected(val device: String) : BleEvent

    /**
     * One fragment written to the "to player" characteristic. [requestId] is null when the phone wants
     * no answer; otherwise it must be answered with [BlePort.answer].
     */
    class Written(val device: String, val requestId: Int?, val fragment: ByteArray) : BleEvent {
        override fun toString() = "Written($device, $requestId, ${fragment.size} bytes)"
    }

    /**
     * The phone switched notifications of the "from player" characteristic [on] or off (a write to its
     * client configuration descriptor). [requestId] as for [Written].
     */
    data class Subscribed(val device: String, val requestId: Int?, val on: Boolean) : BleEvent

    /** The notification last handed to [BlePort.notify] for [device] went out ([ok]) or failed. */
    data class NotificationSent(val device: String, val ok: Boolean) : BleEvent

    /** [device]'s fragment size changed (an MTU exchange); [BlePort.fragmentSize] already tells the new one. */
    data class FragmentSizeChanged(val device: String, val size: Int) : BleEvent

    /** The server is gone (Bluetooth off, or the permission taken away): every connection with it. */
    data object Stopped : BleEvent
}
