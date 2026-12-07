package app.carapp.child.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupStatusTest {

    private val all = SetupStatus(
        pinSet = true,
        videoPermission = true,
        cameraPermission = true,
        overlayPermission = true,
        isHomeApp = true,
        batteryUnrestricted = true,
    )

    @Test fun completeWhenAllAreDone() {
        assertTrue(all.complete)
        SetupItem.entries.forEach { assertTrue(it.name, all.isDone(it)) }
    }

    @Test fun anyOneMissingIsIncomplete() {
        val missingOne = listOf(
            all.copy(pinSet = false),
            all.copy(videoPermission = false),
            all.copy(cameraPermission = false),
            all.copy(overlayPermission = false),
            all.copy(isHomeApp = false),
            all.copy(batteryUnrestricted = false),
        )
        missingOne.forEachIndexed { i, status ->
            assertFalse(status.toString(), status.complete)
            // Exactly the one missing item is not done, and it is the i-th row.
            assertEquals(listOf(SetupItem.entries[i]), SetupItem.entries.filterNot(status::isDone))
        }
    }

    @Test fun noneDoneIsIncomplete() {
        val none = SetupStatus(false, false, false, false, false, false)
        assertFalse(none.complete)
        assertTrue(SetupItem.entries.none(none::isDone))
    }

    @Test fun rowsAreInSetupOrder() {
        assertEquals(
            listOf(SetupItem.Pin, SetupItem.Videos, SetupItem.Camera, SetupItem.Overlay, SetupItem.Home, SetupItem.Battery),
            SetupItem.entries,
        )
    }
}
