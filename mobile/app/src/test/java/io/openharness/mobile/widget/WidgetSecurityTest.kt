package io.openharness.mobile.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WidgetSecurityTest {
    private fun manifestFile(): File {
        val candidates = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
        return candidates.first { it.exists() }
    }

    @Test
    fun widgetProviderIsNotExportedToOtherApps() {
        val manifest = manifestFile().readText()
        val receiver = Regex("""<receiver[^>]*HarnessWidgetProvider[^>]*>""").find(manifest)?.value ?: ""
        assertTrue(receiver.isNotEmpty())
        assertTrue(receiver.contains("android:exported=\"false\""))
    }

    @Test
    fun emptyLinesBlockTakesNoHeight() {
        assertEquals(0f, WidgetRenderer.linesHeightDp(emptyList()), 0.001f)
    }

    @Test
    fun frameCountStaysWithinTheBitmapBudget() {
        val count = WidgetRenderer.frameCount(420, 3000, 24)
        assertTrue(count in 1..24)
        assertTrue(count.toLong() * 420L * 3000L * 4L <= WidgetRenderer.MAX_FRAME_BYTES)
        assertEquals(24, WidgetRenderer.frameCount(120, 80, 24))
    }
}
