package app.backseat.child.ui

import app.backseat.child.setup.SetupStatus

/**
 * What covers the library and the player. Exactly one layer is on top, and only it handles Back: the
 * covered screens' own Back handling is off whenever anything covers them ([screensGetBack]), so Back
 * never falls through to them, whichever was composed last.
 */
enum class Cover { None, Sleep, EpisodesOver, Lock, Setup, Settings }

/**
 * Sleep beats everything (its black layer is over the lock); then the note after the last episode
 * (which locks too); then the lock; then setup, while it
 * [SetupStatus.needsSetup] or is run again; then parent settings. [setup] is null until the setup
 * status has been read; [setupDoneOnce] is whether setup has ever been completed.
 */
fun coverOf(
    sleeping: Boolean,
    episodesOver: Boolean,
    locked: Boolean,
    setup: SetupStatus?,
    setupDoneOnce: Boolean,
    setupAgain: Boolean,
    settingsOpen: Boolean,
): Cover = when {
    sleeping -> Cover.Sleep
    episodesOver -> Cover.EpisodesOver
    locked -> Cover.Lock
    setup == null -> Cover.None
    setup.needsSetup(setupDoneOnce) || setupAgain -> Cover.Setup
    settingsOpen -> Cover.Settings
    else -> Cover.None
}

/** True when the library or player may handle Back: nothing covers it, not even the corner-hold PIN pad. */
fun screensGetBack(cover: Cover, entryPadOpen: Boolean): Boolean = cover == Cover.None && !entryPadOpen
