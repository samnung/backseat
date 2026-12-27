package app.backseat.child.ui

import app.backseat.child.setup.SetupStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverTest {

    private val done = SetupStatus(
        pinSet = true,
        videoPermission = true,
        cameraPermission = true,
        microphonePermission = true,
        overlayPermission = true,
        isHomeApp = true,
        batteryUnrestricted = true,
        bluetoothPermission = true,
    )
    private val incomplete = done.copy(cameraPermission = false)

    /** Every status the tests below care about: not read yet, complete, and each one row missing. */
    private val statuses: List<SetupStatus?> = listOf(
        null,
        done,
        done.copy(pinSet = false),
        done.copy(videoPermission = false),
        done.copy(cameraPermission = false),
        done.copy(overlayPermission = false),
        done.copy(isHomeApp = false),
        done.copy(batteryUnrestricted = false),
        done.copy(bluetoothPermission = false),
    )

    private fun cover(
        sleeping: Boolean = false,
        locked: Boolean = false,
        setup: SetupStatus?,
        doneOnce: Boolean = false,
        setupAgain: Boolean = false,
        settingsOpen: Boolean = false,
    ) = coverOf(sleeping, episodesOver = false, locked, setup, doneOnce, setupAgain, settingsOpen)

    @Test fun nothingCoversAFinishedSetup() {
        assertEquals(Cover.None, cover(setup = done))
        assertEquals(Cover.None, cover(setup = done, doneOnce = true))
    }

    @Test fun nothingIsShownBeforeTheStatusIsRead() {
        assertEquals(Cover.None, cover(setup = null))
        assertEquals(Cover.None, cover(setup = null, doneOnce = true))
    }

    @Test fun incompleteSetupCovers() {
        assertEquals(Cover.Setup, cover(setup = incomplete))
        assertEquals(Cover.Setup, cover(setup = incomplete, settingsOpen = true))
    }

    @Test fun beforeTheFirstCompletionAnyMissingRowCovers() {
        statuses.filterNotNull().filter { !it.complete }.forEach {
            assertEquals(it.toString(), Cover.Setup, cover(setup = it, doneOnce = false))
        }
    }

    @Test fun onceCompletedOnlyAMissingPinOrVideoPermissionCovers() {
        assertEquals(Cover.Setup, cover(setup = done.copy(pinSet = false), doneOnce = true))
        assertEquals(Cover.Setup, cover(setup = done.copy(videoPermission = false), doneOnce = true))
        // The child keeps the videos; parent settings says what is missing.
        for (lost in listOf(
            done.copy(cameraPermission = false),
            done.copy(overlayPermission = false),
            done.copy(isHomeApp = false),
            done.copy(batteryUnrestricted = false),
            done.copy(cameraPermission = false, overlayPermission = false, isHomeApp = false, batteryUnrestricted = false),
        )) {
            assertEquals(lost.toString(), Cover.None, cover(setup = lost, doneOnce = true))
            assertEquals(lost.toString(), Cover.Settings, cover(setup = lost, doneOnce = true, settingsOpen = true))
            assertEquals(lost.toString(), Cover.Setup, cover(setup = lost, doneOnce = true, setupAgain = true))
        }
    }

    @Test fun setupRunAgainCoversAndHidesSettings() {
        assertEquals(Cover.Setup, cover(setup = done, setupAgain = true, settingsOpen = true))
        assertEquals(Cover.Setup, cover(setup = done, doneOnce = true, setupAgain = true, settingsOpen = true))
    }

    @Test fun settingsCover() {
        assertEquals(Cover.Settings, cover(setup = done, settingsOpen = true))
    }

    @Test fun theLockBeatsEverything() {
        statuses.forEach { setup ->
            listOf(true, false).forEach { doneOnce ->
                listOf(true, false).forEach { again ->
                    listOf(true, false).forEach { settings ->
                        assertEquals(Cover.Lock, coverOf(false, episodesOver = false, locked = true, setup, doneOnce, again, settings))
                    }
                }
            }
        }
    }

    @Test fun sleepBeatsEverythingEvenTheLock() {
        statuses.forEach { setup ->
            listOf(true, false).forEach { doneOnce ->
                listOf(true, false).forEach { again ->
                    listOf(true, false).forEach { settings ->
                        listOf(true, false).forEach { locked ->
                            assertEquals(Cover.Sleep, coverOf(sleeping = true, episodesOver = locked, locked, setup, doneOnce, again, settings))
                        }
                    }
                }
            }
        }
    }

    @Test fun theCoveredScreensGetBackOnlyWhenNothingCoversThem() {
        assertTrue(screensGetBack(Cover.None, entryPadOpen = false))
        assertFalse(screensGetBack(Cover.None, entryPadOpen = true))
        Cover.entries.filter { it != Cover.None }.forEach {
            assertFalse(it.name, screensGetBack(it, entryPadOpen = false))
            assertFalse(it.name, screensGetBack(it, entryPadOpen = true))
        }
    }

    @Test fun theNoteAfterTheLastEpisodeCoversAllButSleep() {
        for (settings in listOf(false, true)) for (again in listOf(false, true)) {
            assertEquals(Cover.EpisodesOver, coverOf(sleeping = false, episodesOver = true, locked = true, null, true, again, settings))
        }
        assertFalse(screensGetBack(Cover.EpisodesOver, entryPadOpen = false))
    }
}
