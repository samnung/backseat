package app.carapp.child.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverTest {

    @Test fun nothingCoversAFinishedSetup() {
        assertEquals(Cover.None, coverOf(sleeping = false, locked = false, setupComplete = true, setupAgain = false, settingsOpen = false))
    }

    @Test fun nothingIsShownBeforeTheStatusIsRead() {
        assertEquals(Cover.None, coverOf(sleeping = false, locked = false, setupComplete = null, setupAgain = false, settingsOpen = false))
    }

    @Test fun incompleteSetupCovers() {
        assertEquals(Cover.Setup, coverOf(sleeping = false, locked = false, setupComplete = false, setupAgain = false, settingsOpen = false))
        assertEquals(Cover.Setup, coverOf(sleeping = false, locked = false, setupComplete = false, setupAgain = false, settingsOpen = true))
    }

    @Test fun setupRunAgainCoversAndHidesSettings() {
        assertEquals(Cover.Setup, coverOf(sleeping = false, locked = false, setupComplete = true, setupAgain = true, settingsOpen = true))
    }

    @Test fun settingsCover() {
        assertEquals(Cover.Settings, coverOf(sleeping = false, locked = false, setupComplete = true, setupAgain = false, settingsOpen = true))
    }

    @Test fun theLockBeatsEverything() {
        listOf(null, true, false).forEach { complete ->
            listOf(true, false).forEach { again ->
                listOf(true, false).forEach { settings ->
                    assertEquals(Cover.Lock, coverOf(sleeping = false, locked = true, setupComplete = complete, setupAgain = again, settingsOpen = settings))
                }
            }
        }
    }

    @Test fun sleepBeatsEverythingEvenTheLock() {
        listOf(null, true, false).forEach { complete ->
            listOf(true, false).forEach { again ->
                listOf(true, false).forEach { settings ->
                    listOf(true, false).forEach { locked ->
                        assertEquals(
                            Cover.Sleep,
                            coverOf(sleeping = true, locked = locked, setupComplete = complete, setupAgain = again, settingsOpen = settings),
                        )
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
}
