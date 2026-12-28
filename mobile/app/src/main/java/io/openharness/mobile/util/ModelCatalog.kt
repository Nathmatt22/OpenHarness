package io.openharness.mobile.util

import io.openharness.mobile.data.Connection

/** One selectable model in the chat picker sheet, with its provider context. */
data class ModelChoice(
    val connectionId: String,
    val connectionName: String,
    val providerType: String,
    val baseUrl: String,
    val model: String,
    val isDefault: Boolean,
    /** True when configured on the connection; false when listed live by the API. */
    val configured: Boolean
)

/** Builds and filters the model list shown in the chat bottom sheet. */
object ModelCatalog {
    fun choices(
        connections: List<Connection>,
        chosenConnectionId: String,
        fetchedModels: List<String>
    ): List<ModelChoice> {
        val active = chosenConnectionId.ifEmpty { connections.firstOrNull()?.id.orEmpty() }
        return connections.flatMap { connection ->
            val configured = connection.modelList()
            val extra = if (connection.id == active) {
                fetchedModels.map { it.trim() }.filter { it.isNotEmpty() && it !in configured }
            } else {
                emptyList()
            }
            (configured + extra).distinct().map { id ->
                ModelChoice(
                    connectionId = connection.id,
                    connectionName = connection.name,
                    providerType = connection.type,
                    baseUrl = connection.baseUrl,
                    model = id,
                    isDefault = id == connection.model,
                    configured = id in configured
                )
            }
        }
    }

    /** All query words must appear in the model, provider name, type or URL. */
    fun matches(choice: ModelChoice, query: String, providerLabel: String): Boolean {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val haystack = buildString {
            append(choice.model).append(' ')
            append(choice.connectionName).append(' ')
            append(choice.providerType).append(' ')
            append(providerLabel).append(' ')
            append(choice.baseUrl)
        }.lowercase()
        return words.all { haystack.contains(it) }
    }
}
