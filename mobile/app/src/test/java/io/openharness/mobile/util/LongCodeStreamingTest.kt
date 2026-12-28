package io.openharness.mobile.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for long code / HTML answers during streaming. */
class LongCodeStreamingTest {

    private fun cssLines(count: Int): String =
        (1..count).joinToString("\n") { i -> ".rule-$i { color: #fff; margin: ${i % 9}px; }" }

    private fun portfolio(lines: Int = 650): String = buildString {
        append("<!DOCTYPE html>\n<html lang=\"fr\">\n<head>\n")
        append("  <meta charset=\"UTF-8\">\n  <title>Portfolio</title>\n  <style>\n")
        append(cssLines(lines))
        append("\n  </style>\n</head>\n<body><h1>Portfolio</h1></body>\n</html>")
    }

    @Test
    fun longHtmlArtifactIsKeptWholeAndInlinePreviewIsDeferred() {
        val html = portfolio()
        val parts = Artifacts.extract("```html\n$html\n```")
        val artifact = parts.filterIsInstance<MessagePart.Artifact>().single()
        assertEquals(html, artifact.code)
        assertEquals("Portfolio", artifact.title)
        assertFalse(artifact.open)
        assertTrue(artifact.code.count { it == '\n' } > Artifacts.AUTO_PREVIEW_MAX_LINES)
        assertFalse(Artifacts.shouldAutoPreview(artifact))
        // A small page keeps its inline preview.
        val small = portfolio(5).let { it.substringBefore("</html>") + "</html>" }
        val smallArtifact = Artifacts.extract("```html\n$small\n```")
            .filterIsInstance<MessagePart.Artifact>().single()
        assertTrue(Artifacts.shouldAutoPreview(smallArtifact))
    }

    @Test
    fun openLongHtmlFenceStaysOpenWithoutLosingLines() {
        val html = portfolio(600)
        val part = Artifacts.extract("```html\n$html")
            .filterIsInstance<MessagePart.Artifact>().single()
        assertTrue(part.open)
        assertEquals(html, part.code)
        assertFalse(Artifacts.shouldAutoPreview(part))
    }

    @Test
    fun longRegularCodeFenceKeepsAllLines() {
        val css = cssLines(700)
        val blocks = Markdown.blocks("```css\n$css\n```")
        assertEquals(1, blocks.size)
        val block = blocks.single()
        assertEquals("code", block.type)
        assertEquals("css", block.lines[0])
        assertEquals(700, block.lines[1].split('\n').size)
        assertEquals(".rule-700 { color: #fff; margin: 7px; }", block.lines[1].lines().last())
    }

    @Test
    fun streamThrottleCoalescesTokensAndFlushesOnWindow() {
        val throttle = StreamThrottle(intervalMs = 60)
        assertTrue(throttle.shouldEmit(0L))
        assertFalse(throttle.shouldEmit(20_000_000L))
        assertFalse(throttle.shouldEmit(59_000_000L))
        assertTrue(throttle.shouldEmit(60_000_000L))
        assertTrue(throttle.shouldEmit(130_000_000L))
        throttle.reset()
        assertTrue(throttle.shouldEmit(5_000_000L))
    }

    @Test
    fun streamingPreviewLeavesLongHtmlUntouchedWithoutToolOrReadLines() {
        val html = portfolio(620)
        val text = "```html\n$html"
        assertEquals(text, StreamPreview.visible(text))
        assertTrue(Workspace.parseReadRequests(text).isEmpty())
        val withRead = "Voici le code.\nREAD: index.html\n```html\n$html"
        assertEquals("Voici le code.\n\n```html\n$html", StreamPreview.visible(withRead))
    }
}
