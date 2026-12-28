package io.openharness.mobile.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VeilleRulesTest {
    private val now = 1_800_000_000_000L
    private val recent = java.time.Instant.ofEpochMilli(now - 60_000L).toString()
    private val old = java.time.Instant.ofEpochMilli(now - 16 * 60_000L).toString()

    @Test
    fun forceRunsAnEnabledAutomationEvenWhenNotDue() {
        assertTrue(VeilleRules.shouldRun(enabled = true, lastRun = recent, intervalMinutes = 15, now = now, force = true))
    }

    @Test
    fun disabledAutomationNeverRunsEvenWhenForced() {
        assertFalse(VeilleRules.shouldRun(enabled = false, lastRun = "", intervalMinutes = 15, now = now, force = true))
    }

    @Test
    fun regularPassHonoursTheInterval() {
        assertFalse(VeilleRules.shouldRun(enabled = true, lastRun = recent, intervalMinutes = 15, now = now, force = false))
        assertTrue(VeilleRules.shouldRun(enabled = true, lastRun = old, intervalMinutes = 15, now = now, force = false))
        assertTrue(VeilleRules.shouldRun(enabled = true, lastRun = "", intervalMinutes = 15, now = now, force = false))
    }
}
