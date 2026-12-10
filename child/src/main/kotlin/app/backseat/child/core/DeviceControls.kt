package app.backseat.child.core

import kotlinx.coroutines.flow.Flow

/** The device's media volume. */
interface DeviceControls {
    val volume: Int
    val volumeMax: Int
    fun setVolume(v: Int)

    /** Volume changes made outside the app, e.g. with the hardware buttons. */
    val volumeChanges: Flow<Int>
}
