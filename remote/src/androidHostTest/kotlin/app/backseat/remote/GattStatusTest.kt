package app.backseat.remote

import app.backseat.remote.ble.BleFailure
import kotlin.test.Test
import kotlin.test.assertEquals

class GattStatusTest {

    @Test fun insufficientAuthorizationIsThePlayersRefusal() {
        assertEquals(BleFailure.NotAuthorized, operationFailure(0x08)) // BluetoothGatt.GATT_INSUFFICIENT_AUTHORIZATION
    }

    @Test fun noWorkingBondIsNotPaired() {
        assertEquals(BleFailure.NotPaired, operationFailure(0x05)) // GATT_INSUFFICIENT_AUTHENTICATION
        assertEquals(BleFailure.NotPaired, operationFailure(0x0F)) // GATT_INSUFFICIENT_ENCRYPTION
        assertEquals(BleFailure.NotPaired, operationFailure(0x0C)) // ATT: insufficient encryption key size
        assertEquals(BleFailure.NotPaired, operationFailure(0x89)) // the stack's GATT_AUTH_FAIL: pairing declined or failed
    }

    @Test fun anythingElseIsAPlainFailure() {
        listOf(0x01, 0x02, 0x03, 0x06, 0x07, 0x0D, 0x80, 0x85, 0x8F, 0x93, 0x101).forEach {
            assertEquals(BleFailure.Failed, operationFailure(it), "status $it")
        }
    }

    @Test fun aConnectionDroppedForAMissingKeyIsNotPaired() {
        // onConnectionStateChange's status is an HCI reason, where 0x08 is a timeout, never a refusal.
        assertEquals(BleFailure.NotPaired, disconnectFailure(0x05)) // HCI authentication failure
        assertEquals(BleFailure.NotPaired, disconnectFailure(0x06)) // HCI PIN or key missing (the bond is gone)
        assertEquals(BleFailure.Failed, disconnectFailure(0x08)) // HCI connection timeout
        assertEquals(BleFailure.Failed, disconnectFailure(0x13)) // remote user terminated
        assertEquals(BleFailure.Failed, disconnectFailure(0x16)) // local host terminated
        assertEquals(BleFailure.Failed, disconnectFailure(0x3D)) // MIC failure
        assertEquals(BleFailure.Failed, disconnectFailure(0x85)) // GATT_ERROR (133)
        assertEquals(BleFailure.Failed, disconnectFailure(0x93)) // GATT_CONNECTION_TIMEOUT
    }

    @Test fun theFragmentIsTheMtuLessThreeAtMost512() {
        assertEquals(20, fragmentFor(23)) // the default ATT MTU
        assertEquals(182, fragmentFor(185))
        assertEquals(512, fragmentFor(515))
        assertEquals(512, fragmentFor(517)) // Android 14+ asks for 517
        assertEquals(20, fragmentFor(0)) // nonsense: the minimum
    }
}
