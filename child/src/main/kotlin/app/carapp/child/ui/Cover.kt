package app.carapp.child.ui

/**
 * What covers the library and the player. Exactly one layer is on top, and only it handles Back: the
 * covered screens' own Back handling is off whenever anything covers them ([screensGetBack]), so Back
 * never falls through to them, whichever was composed last.
 */
enum class Cover { None, Sleep, Lock, Setup, Settings }

/**
 * Sleep beats everything (its black layer is over the lock); then the lock; then setup, while
 * incomplete or run again; then parent settings. [setupComplete] is null until the setup status has
 * been read.
 */
fun coverOf(sleeping: Boolean, locked: Boolean, setupComplete: Boolean?, setupAgain: Boolean, settingsOpen: Boolean): Cover = when {
    sleeping -> Cover.Sleep
    locked -> Cover.Lock
    setupComplete == null -> Cover.None
    !setupComplete || setupAgain -> Cover.Setup
    settingsOpen -> Cover.Settings
    else -> Cover.None
}

/** True when the library or player may handle Back: nothing covers it, not even the corner-hold PIN pad. */
fun screensGetBack(cover: Cover, entryPadOpen: Boolean): Boolean = cover == Cover.None && !entryPadOpen
