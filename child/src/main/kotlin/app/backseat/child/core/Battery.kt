package app.backseat.child.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** The phone's battery: [percent] from 0 to 100, null when unknown; [charging] while power is connected. */
data class BatteryStatus(val percent: Int?, val charging: Boolean) {
    companion object {
        /**
         * From Android's battery broadcast: [level] of [scale] (a negative level or a scale below 1 is
         * unknown), and [plugged], the power source (0 on battery). Charging means plugged in, whatever
         * the charger is doing (a full battery on a cable still counts). Rounded down, as Android's own
         * status bar does.
         */
        fun of(level: Int, scale: Int, plugged: Int): BatteryStatus {
            val percent = if (level < 0 || scale < 1) null else (level * 100 / scale).coerceIn(0, 100)
            return BatteryStatus(percent, charging = plugged > 0)
        }
    }
}

/** The phone's battery, as it changes. */
interface Battery {
    /** The status now, then each change. */
    val status: Flow<BatteryStatus>

    companion object {
        /** A battery nothing is known about: the state keeps its unknown level. */
        val Unknown: Battery = object : Battery {
            override val status: Flow<BatteryStatus> = emptyFlow()
        }
    }
}
