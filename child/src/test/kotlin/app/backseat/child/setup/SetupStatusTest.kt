package app.backseat.child.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupStatusTest {

    private val all = SetupStatus(
        pinSet = true,
        videoPermission = true,
        cameraPermission = true,
        microphonePermission = true,
        overlayPermission = true,
        isHomeApp = true,
        batteryUnrestricted = true,
        bluetoothPermission = true,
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
            all.copy(microphonePermission = false),
            all.copy(overlayPermission = false),
            all.copy(isHomeApp = false),
            all.copy(batteryUnrestricted = false),
            all.copy(bluetoothPermission = false),
        )
        missingOne.forEachIndexed { i, status ->
            assertFalse(status.toString(), status.complete)
            // Exactly the one missing item is not done, and it is the i-th row.
            assertEquals(listOf(SetupItem.entries[i]), SetupItem.entries.filterNot(status::isDone))
        }
    }

    @Test fun noneDoneIsIncomplete() {
        val none = SetupStatus(false, false, false, false, false, false, false, false)
        assertFalse(none.complete)
        assertTrue(SetupItem.entries.none(none::isDone))
    }

    @Test fun missingListsTheRowsNotDoneInSetupOrder() {
        assertEquals(emptyList<SetupItem>(), all.missing)
        assertEquals(
            listOf(SetupItem.Camera, SetupItem.Battery),
            all.copy(batteryUnrestricted = false, cameraPermission = false).missing,
        )
    }

    @Test fun beforeTheFirstCompletionAnythingMissingNeedsSetup() {
        assertFalse(all.needsSetup(completedOnce = false))
        SetupItem.entries.forEach { item ->
            val missing = SetupStatus(
                pinSet = item != SetupItem.Pin,
                videoPermission = item != SetupItem.Videos,
                cameraPermission = item != SetupItem.Camera,
                microphonePermission = item != SetupItem.Microphone,
                overlayPermission = item != SetupItem.Overlay,
                isHomeApp = item != SetupItem.Home,
                batteryUnrestricted = item != SetupItem.Battery,
                bluetoothPermission = item != SetupItem.Bluetooth,
            )
            assertTrue(item.name, missing.needsSetup(completedOnce = false))
        }
    }

    @Test fun onceCompletedOnlyThePinAndTheVideoPermissionNeedSetup() {
        assertTrue(all.copy(pinSet = false).needsSetup(completedOnce = true))
        assertTrue(all.copy(videoPermission = false).needsSetup(completedOnce = true))
        val lostTheRest = all.copy(
            cameraPermission = false,
            microphonePermission = false,
            overlayPermission = false,
            isHomeApp = false,
            batteryUnrestricted = false,
            bluetoothPermission = false,
        )
        assertFalse(lostTheRest.needsSetup(completedOnce = true))
        assertFalse(all.needsSetup(completedOnce = true))
    }

    @Test fun losingBluetoothLaterLeavesTheVideos() {
        // Like the camera: a remote that cannot use Bluetooth must not take the library from the child.
        assertFalse(all.copy(bluetoothPermission = false).needsSetup(completedOnce = true))
        assertEquals(listOf(SetupItem.Bluetooth), all.copy(bluetoothPermission = false).missing)
    }

    @Test fun completedOnceIsRememberedFromTheFirstCompleteStatus() {
        assertFalse(completedOnce(stored = false, status = all.copy(isHomeApp = false)))
        assertTrue(completedOnce(stored = false, status = all))
        assertTrue(completedOnce(stored = true, status = all.copy(isHomeApp = false, pinSet = false)))
    }

    @Test fun rowsAreInSetupOrder() {
        assertEquals(
            listOf(
                SetupItem.Pin, SetupItem.Videos, SetupItem.Camera, SetupItem.Microphone, SetupItem.Overlay, SetupItem.Home,
                SetupItem.Battery, SetupItem.Bluetooth,
            ),
            SetupItem.entries,
        )
    }
}
