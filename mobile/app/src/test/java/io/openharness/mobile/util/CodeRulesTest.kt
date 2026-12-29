package io.openharness.mobile.util

import io.openharness.mobile.data.Connection
import io.openharness.mobile.data.Prompts
import io.openharness.mobile.net.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the desktop-parity code rules ported to Android. */
class CodeRulesTest {

    @Test
    fun ignoresReadRequestsInsideCodeBlocks() {
        val answer = "```js\nREAD: secret.js\n```\nREAD: real.kt"
        assertEquals(listOf("real.kt"), Workspace.parseReadRequests(answer))
    }

    @Test
    fun masksFencedCodeOnly() {
        val masked = Workspace.maskFencedCode("a\n```html\n<b>READ: x</b>\n```\nb")
        assertTrue(masked.contains("a"))
        assertFalse(masked.contains("<b>"))
        assertTrue(masked.contains("b"))
    }

    @Test
    fun stripsReadLinesButKeepsCode() {
        val answer = "Je lis.\nREAD: main.kt\n```kotlin\nREAD: fake.kt\n```"
        val stripped = Workspace.stripReadRequests(answer)
        assertFalse(stripped.contains("READ: main.kt"))
        assertTrue(stripped.contains("READ: fake.kt"))
    }

    @Test
    fun toolCallIgnoresMarkersInsideCodeBlocks() {
        val answer = "Exemple :\n```\nMTOOL: github.search | {\"q\":\"x\"}\n```"
        assertNull(ToolCall.parse(answer))
        assertEquals(answer, ToolCall.visible(answer))
        assertEquals(answer, ToolCall.strip(answer))
    }

    @Test
    fun toolCallHidesAndStripsMarkersOutsideCode() {
        val answer = "Je cherche.\nMTOOL: github.search | {\"q\":\"x\"}"
        assertNotNull(ToolCall.parse(answer))
        assertFalse(ToolCall.visible(answer).contains("MTOOL"))
        assertFalse(ToolCall.strip(answer).contains("MTOOL"))
        assertEquals("Je cherche.", ToolCall.strip(answer))
    }

    @Test
    fun providerKeepsSeveralModelsWithDefaultFirst() {
        val connection = Connection(
            "id", "Ollama", "custom", "http://localhost:11434/v1", "llama3.2", "",
            listOf("mistral", "llama3.2", "qwen2.5")
        )
        assertEquals(listOf("llama3.2", "mistral", "qwen2.5"), connection.modelList())
        val legacy = Connection("id", "Old", "openai", "", "gpt-4o", "")
        assertEquals(listOf("gpt-4o"), legacy.modelList())
    }

    @Test
    fun codeContractIsPresentForDeveloper() {
        assertTrue(Prompts.codeGuide.contains("Contrat de code"))
        assertTrue(Prompts.codeGuide.contains("jamais #text"))
        assertTrue(Prompts.codeGuide.contains("bloc ```html autonome"))
    }

    @Test
    fun titlesAreCleanedRobustly() {
        assertEquals("Recette de crêpes", Titles.clean("Titre : « Recette de crêpes ! » 🥞"))
        assertEquals("Liste des tâches", Titles.clean("```\nListe des tâches\n```"))
        assertEquals("Corrige le bug CSS", Titles.fallback("Corrige le bug CSS ```html\ncode\n```"))
        assertEquals("", Titles.clean("   "))
    }
}
