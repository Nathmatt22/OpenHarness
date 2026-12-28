package io.openharness.mobile.util

import io.openharness.mobile.data.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    private val connections = listOf(
        Connection(
            id = "c1", name = "Claude API", type = "claude", baseUrl = "",
            model = "claude-sonnet", createdAt = "2026-01-01",
            models = listOf("claude-sonnet", "claude-opus")
        ),
        Connection(
            id = "c2", name = "Ollama local", type = "custom", baseUrl = "http://localhost:11434/v1",
            model = "qwen3", createdAt = "2026-01-01", models = listOf("qwen3")
        )
    )

    @Test
    fun choicesMergeConfiguredAndLiveModelsForActiveProvider() {
        val choices = ModelCatalog.choices(connections, "c1", listOf("claude-haiku", "claude-opus"))
        assertEquals(
            listOf("claude-sonnet", "claude-opus", "claude-haiku"),
            choices.filter { it.connectionId == "c1" }.map { it.model }
        )
        assertEquals(listOf("qwen3"), choices.filter { it.connectionId == "c2" }.map { it.model })
        val sonnet = choices.first { it.model == "claude-sonnet" }
        assertTrue(sonnet.isDefault)
        assertTrue(sonnet.configured)
        val haiku = choices.first { it.model == "claude-haiku" }
        assertFalse(haiku.isDefault)
        assertFalse(haiku.configured)
    }

    @Test
    fun searchMatchesModelProviderTypeAndBaseUrl() {
        val choices = ModelCatalog.choices(connections, "c1", emptyList())
        val qwen = choices.first { it.connectionId == "c2" }
        val label = "API personnalisée"
        assertTrue(ModelCatalog.matches(qwen, "", label))
        assertTrue(ModelCatalog.matches(qwen, "qwen", label))
        assertTrue(ModelCatalog.matches(qwen, "ollama", label))
        assertTrue(ModelCatalog.matches(qwen, "custom", label))
        assertTrue(ModelCatalog.matches(qwen, "personnalisée", label))
        assertTrue(ModelCatalog.matches(qwen, "localhost 11434", label))
        assertFalse(ModelCatalog.matches(qwen, "claude", label))
        val all = choices.filter { ModelCatalog.matches(it, "claude API", "Claude") }
        assertEquals(2, all.size)
        assertTrue(all.all { it.connectionId == "c1" })
    }
}
