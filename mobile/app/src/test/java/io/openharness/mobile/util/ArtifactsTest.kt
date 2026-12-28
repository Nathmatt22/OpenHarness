package io.openharness.mobile.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactsTest {
    @Test
    fun openArtifactIsNotAutoPreviewedWhileStreaming() {
        val open = Artifacts.extract("```html\n<p>en cours").single() as MessagePart.Artifact
        assertTrue(open.open)
        assertFalse(Artifacts.shouldAutoPreview(open))
    }

    @Test
    fun closedSmallArtifactIsAutoPreviewed() {
        val closed = Artifacts.extract("```html\n<p>fini</p>\n```").single() as MessagePart.Artifact
        assertFalse(closed.open)
        assertTrue(Artifacts.shouldAutoPreview(closed))
    }
}
