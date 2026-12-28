package io.openharness.mobile.data

import org.json.JSONArray
import org.json.JSONObject

data class Agent(
    val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    val icon: String,
    val tools: String,
    val custom: Int
)

data class Connection(
    val id: String,
    val name: String,
    val type: String,
    val baseUrl: String,
    val model: String,
    val createdAt: String,
    /** Every model this provider offers (the default `model` comes first). */
    val models: List<String> = emptyList()
) {
    fun modelList(): List<String> {
        val out = models.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val fallback = model.trim()
        if (fallback.isEmpty()) return out
        return listOf(fallback) + out.filter { it != fallback }
    }
}

data class Conversation(
    val id: String,
    val title: String,
    val agentId: String,
    val connectionId: String?,
    val createdAt: String,
    /** Model picked in the composer for this thread (empty = provider default). */
    val model: String = ""
)

data class ChatMessage(
    val id: String,
    val role: String,
    val content: String,
    val attachments: List<Attachment> = emptyList()
)

/**
 * A file attached to a message: images and PDFs keep their bytes (base64),
 * text files keep an extract of their text — same shape as the desktop build.
 */
data class Attachment(
    val name: String,
    val mime: String,
    val size: Long = 0,
    /** `image`, `pdf` or `text`. */
    val kind: String = "text",
    val data: String = "",
    val text: String = ""
)

fun Attachment.toJson(): JSONObject = JSONObject()
    .put("name", name)
    .put("mime", mime)
    .put("size", size)
    .put("kind", kind)
    .put("data", data)
    .put("text", text)

fun encodeAttachments(attachments: List<Attachment>): String? =
    if (attachments.isEmpty()) null
    else JSONArray().apply { attachments.forEach { put(it.toJson()) } }.toString()

fun decodeAttachments(raw: String?): List<Attachment> {
    if (raw.isNullOrEmpty()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            Attachment(
                name = item.optString("name"),
                mime = item.optString("mime"),
                size = item.optLong("size"),
                kind = item.optString("kind", "text"),
                data = item.optString("data"),
                text = item.optString("text")
            )
        }
    }.getOrDefault(emptyList())
}

data class Team(
    val id: String,
    val name: String,
    val agentIds: String,
    val folders: String?,
    val createdAt: String
)

data class MissionEvent(
    val missionId: String,
    val agentId: String,
    val content: String
)

data class WorkspaceEntry(
    val name: String,
    val isFolder: Boolean,
    val size: Long = 0
)

data class FolderListing(
    val folder: String,
    val entries: List<WorkspaceEntry>
)

/** A code project on Android: one conversation plus an optional read-only folder. */
data class CodeProject(
    val id: String,
    val name: String,
    val folderUri: String,
    val conversationId: String,
    val createdAt: String = ""
)

/** A connected service the agents can call (GitHub, Gmail, Stack Overflow, MCP). */
data class Integration(
    val id: String,
    val name: String,
    val kind: String,
    val config: String,
    val enabled: Boolean,
    val createdAt: String
)

/** A recurring background task, executed by the 24/7 watch worker. */
data class Automation(
    val id: String,
    val name: String,
    val agentId: String,
    val prompt: String,
    val intervalMinutes: Int,
    val enabled: Boolean,
    val lastRun: String,
    val lastResult: String
)

data class AppData(
    val agents: List<Agent> = emptyList(),
    val connections: List<Connection> = emptyList(),
    val conversations: List<Conversation> = emptyList(),
    val teams: List<Team> = emptyList(),
    val settings: Map<String, String> = emptyMap(),
    val integrations: List<Integration> = emptyList(),
    val automations: List<Automation> = emptyList(),
    val encryptionAvailable: Boolean = true
)

data class ProviderInput(
    val type: String,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = ""
) {
    companion object {
        const val CLAUDE_ENDPOINT = "https://api.anthropic.com/v1/messages"
        const val OPENAI_ENDPOINT = "https://api.openai.com/v1/chat/completions"
        const val DEFAULT_TIMEOUT_MS = 120_000L
    }
}
