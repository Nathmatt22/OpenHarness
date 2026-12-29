package io.openharness.mobile.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for cut-answer continuation (portfolio HTML/CSS case). */
class ContinuationTest {
    private val portfolioHead = """
        <!DOCTYPE html>
        <html lang="fr">
        <head>
          <meta charset="UTF-8">
          <title>Portfolio — Développeur</title>
          <style>
            :root { --bg: #000; --text: #fff; }
            body { margin: 0; display: flex; flex-direction: column; align-items: center; justify-content: center; min-height: 100vh; }
            .hero { font-family: 'Inter', sans-serif; color: var(--text); }
            .hero h1 { font-size: clamp(2rem, 8vw, 6rem); line-height: 0.95; }
    """.trimIndent()

    @Test
    fun cleanSuffixContinuesTheBrokenCssRule() {
        val base = portfolioHead + "\n            .hero p { color: #f"
        val next = "ff; font-size: 1rem; }\n          </style>\n        </head>\n        <body><section class=\"hero\"><h1>Portfolio</h1><p>Dev</p></section></body>\n        </html>"
        val merged = Continuation.merge(base, next)
        assertEquals(base + next, merged)
        assertEquals(1, Regex("<!DOCTYPE html>", RegexOption.IGNORE_CASE).findAll(merged).count())
        assertTrue(merged.endsWith("</html>"))
    }

    @Test
    fun repeatedOverlapIsNotDuplicated() {
        val base = portfolioHead + "\n            .hero p { color: #fff; margin: 0; }"
        val next = "            .hero p { color: #fff; margin: 0; }\n            .hero a { color: #fff; }\n          </style>\n        </html>"
        val merged = Continuation.merge(base, next)
        assertEquals(1, Regex("\\{ color: #fff; margin: 0; \\}").findAll(merged).count())
        assertTrue(merged.contains(".hero a { color: #fff; }"))
        assertTrue(merged.endsWith("</html>"))
    }

    @Test
    fun shortOverlapWithoutNewlineIsNotDuplicated() {
        assertEquals("Hello world!", Continuation.merge("Hello world", "world!"))
        assertEquals("Le chat dort.", Continuation.merge("Le chat dor", "dort."))
    }

    @Test
    fun restartedDocumentIsRejectedInsteadOfMixed() {
        val base = portfolioHead + "\n          /* CSS cut */"
        val next = "```css\n/* Continuation du CSS qui était partiellement tronqué */\n" +
            ".hero { color: #fff; }\n```\n" +
            "<!DOCTYPE html>\n<html lang=\"fr\"><head><title>Portfolio</title></head><body></body></html>"
        val merged = Continuation.merge(base, next)
        assertEquals(base, merged)
        assertFalse(merged.contains("Continuation du CSS"))
        assertEquals(1, Regex("<!DOCTYPE html>", RegexOption.IGNORE_CASE).findAll(merged).count())
    }

    @Test
    fun reopenedFenceInsideOpenBlockIsStripped() {
        val base = "```html\n<!DOCTYPE html>\n<html><body><h1>Portfolio</h1>"
        val next = "```html\n<p>Dev</p></body></html>\n```"
        val merged = Continuation.merge(base, next)
        assertEquals("```html\n<!DOCTYPE html>\n<html><body><h1>Portfolio</h1><p>Dev</p></body></html>\n```", merged)
        assertFalse(Continuation.hasOpenFence(merged))
    }

    @Test
    fun detectsCutReasonsAndOpenFences() {
        assertTrue(Continuation.wasCut("length"))
        assertTrue(Continuation.wasCut("MAX_TOKENS"))
        assertFalse(Continuation.wasCut("stop"))
        assertTrue(Continuation.hasOpenFence("```html\n<p>cut"))
        assertFalse(Continuation.hasOpenFence("```html\n<p>ok</p>\n```"))
        assertTrue(Continuation.shouldContinue("length", "texte coupé"))
        assertTrue(Continuation.shouldContinue("stop", "```html\n<p>cut"))
        assertFalse(Continuation.shouldContinue("stop", "réponse complète"))
    }
}
