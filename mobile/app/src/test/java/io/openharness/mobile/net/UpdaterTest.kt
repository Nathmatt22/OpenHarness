package io.openharness.mobile.net

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdaterTest {
    @Test
    fun updaterTargetsTheCanonicalRepository() {
        assertEquals("lucas76-max/OpenHarness", Updater.REPO)
    }
}
