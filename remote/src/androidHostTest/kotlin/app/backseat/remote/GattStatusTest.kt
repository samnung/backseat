package app.backseat.remote

import kotlin.test.Test
import kotlin.test.assertEquals

class GattStatusTest {

    @Test fun theFragmentIsTheMtuLessThreeAtMost512() {
        assertEquals(20, fragmentFor(23)) // the default ATT MTU
        assertEquals(182, fragmentFor(185))
        assertEquals(512, fragmentFor(515))
        assertEquals(512, fragmentFor(517)) // Android 14+ asks for 517
        assertEquals(20, fragmentFor(0)) // nonsense: the minimum
    }
}
