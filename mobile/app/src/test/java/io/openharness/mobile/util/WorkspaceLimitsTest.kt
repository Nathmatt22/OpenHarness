package io.openharness.mobile.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream

class WorkspaceLimitsTest {
    @Test
    fun readsAFileAtTheLimit() {
        val bytes = ByteArray(Workspace.MAX_FILE_BYTES.toInt()) { 'a'.code.toByte() }
        assertArrayEquals(bytes, readAtMost(ByteArrayInputStream(bytes), Workspace.MAX_FILE_BYTES))
    }

    @Test
    fun rejectsAFileThatGrowsPastTheLimitWhileReading() {
        val bytes = ByteArray((Workspace.MAX_FILE_BYTES + 1).toInt()) { 'a'.code.toByte() }
        assertThrows(Workspace.PolicyError::class.java) {
            readAtMost(ByteArrayInputStream(bytes), Workspace.MAX_FILE_BYTES)
        }
    }
}
