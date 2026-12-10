package app.backseat.child.camera

// Display rotations as android.view.Surface numbers them; kept here so this stays Android-free.
private const val ROTATION_90 = 1
private const val ROTATION_270 = 3

private fun isLandscape(rotation: Int) = rotation == ROTATION_90 || rotation == ROTATION_270

/**
 * The rotation the camera picture is made upright for. The display's [current] rotation while it is
 * landscape; otherwise (the screen off, the keyguard up) the last landscape rotation seen, as the phone
 * has not moved in its mount; with none seen yet, the usual landscape.
 */
fun feedRotation(current: Int, lastLandscape: Int?): Int = when {
    isLandscape(current) -> current
    lastLandscape != null -> lastLandscape
    else -> ROTATION_90
}

/** [lastLandscape] after the display reported [seen]: only landscape rotations count. */
fun rememberLandscape(lastLandscape: Int?, seen: Int): Int? = if (isLandscape(seen)) seen else lastLandscape
