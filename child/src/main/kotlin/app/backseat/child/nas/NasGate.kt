package app.backseat.child.nas

import app.backseat.protocol.NasWait
import app.backseat.protocol.PlayerState

/** Not below this while the player is not charging: the phone must not be empty in the morning. */
const val NAS_BATTERY_PERCENT = 50

/** Why nothing may be fetched now; null when it may. Fetching must never make a video stutter or delay a picture. */
fun nasGate(player: PlayerState, listenedTo: Boolean, freeWifi: Boolean): NasWait? = when {
    !freeWifi -> NasWait.NoWifi
    player.playing || player.sleeping || player.cameraOn || listenedTo -> NasWait.Busy
    !player.charging && (player.batteryPercent ?: 100) <= NAS_BATTERY_PERCENT -> NasWait.Battery
    else -> null
}
