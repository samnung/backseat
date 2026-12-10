package app.backseat.child.ble

import org.junit.Assert.assertEquals
import org.junit.Test

class BluetoothRemotesTest {

    @Test fun roundTrips() {
        val remotes = listOf(
            BluetoothRemote("AA:BB:CC:DD:EE:01", "Dad's iPhone \"2\"", 1_700_000_000_000),
            BluetoothRemote("AA:BB:CC:DD:EE:02", null, 5),
        )
        assertEquals(remotes, BluetoothRemotes.decode(BluetoothRemotes.encode(remotes)))
    }

    @Test fun emptyRoundTrips() {
        assertEquals("[]", BluetoothRemotes.encode(emptyList()))
        assertEquals(emptyList<BluetoothRemote>(), BluetoothRemotes.decode("[]"))
    }

    @Test fun nothingStoredIsEmpty() {
        assertEquals(emptyList<BluetoothRemote>(), BluetoothRemotes.decode(null))
        assertEquals(emptyList<BluetoothRemote>(), BluetoothRemotes.decode(""))
    }

    @Test fun garbageIsEmpty() {
        listOf("not json", "{", "{}", "42", "null", "\"x\"").forEach {
            assertEquals(it, emptyList<BluetoothRemote>(), BluetoothRemotes.decode(it))
        }
    }

    @Test fun unreadableEntriesAreLeftOut() {
        val text = """[{"address":"A","name":null,"addedAtMs":1},{"address":2,"addedAtMs":1},{"name":"x"},""" +
            """{"address":"B","addedAtMs":"x"},7,{"address":"C","addedAtMs":3,"name":4}]"""
        assertEquals(
            listOf(BluetoothRemote("A", null, 1), BluetoothRemote("C", null, 3)),
            BluetoothRemotes.decode(text),
        )
    }

    @Test fun anAddressIsListedOnce() {
        val text = """[{"address":"A","name":"first","addedAtMs":1},{"address":"A","name":"second","addedAtMs":2}]"""
        assertEquals(listOf(BluetoothRemote("A", "first", 1)), BluetoothRemotes.decode(text))
    }
}
