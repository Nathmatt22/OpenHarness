package io.openharness.mobile.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnGateTest {
    @Test
    fun secondSendIsRejectedUntilTheFirstTurnReleasesTheGate() {
        val gate = TurnGate()
        assertTrue(gate.tryEnter())
        assertFalse(gate.tryEnter())
        gate.leave()
        assertTrue(gate.tryEnter())
    }
}
