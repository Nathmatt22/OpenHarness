package io.openharness.mobile.net

import io.openharness.mobile.data.Attachment
import io.openharness.mobile.data.ProviderInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.util.concurrent.TimeUnit

data class WireMessage(
    val role: String,
    val content: String,
    val attachments: List<Attachment> = emptyList()
)

/** Claude content blocks: images and PDFs natively, text files inline. */
private fun claudeContent(message: WireMessage): Any {
    if (message.attachments.isEmpty()) return message.content
    val parts = JSONArray()
    parts.put(JSONObject().put("type", "text").put("text", message.content))
    for (file in message.attachments) {
        when {
            file.kind == "image" && file.data.isNotEmpty() -> parts.put(
                JSONObject().put("type", "image").put(
                    "source",
                    JSONObject().put("type", "base64").put("media_type", file.mime).put("data", file.data)
                )
            )
            file.kind == "pdf" && file.data.isNotEmpty() -> parts.put(
                JSONObject().put("type", "document").put(
                    "source",
                    JSONObject().put("type", "base64").put("media_type", "application/pdf").put("data", file.data)
                )
            )
            file.text.isNotEmpty() -> parts.put(
                JSONObject().put("type", "text").put("text", "Fichier joint « ${file.name} » :\n${file.text}")
            )
        }
    }
    return parts
}

/** OpenAI content parts: images natively, text files inline (PDFs are flagged). */
private fun openAiContent(message: WireMessage): Any {
    if (message.attachments.isEmpty()) return message.content
    val parts = JSONArray()
    parts.put(JSONObject().put("type", "text").put("text", message.content))
    for (file in message.attachments) {
        when {
            file.kind == "image" && file.data.isNotEmpty() -> parts.put(
                JSONObject().put("type", "image_url").put(
                    "image_url", JSONObject().put("url", "data:${file.mime};base64,${file.data}")
                )
            )
            file.text.isNotEmpty() -> parts.put(
                JSONObject().put("type", "text").put("text", "Fichier joint « ${file.name} » :\n${file.text}")
            )
            file.kind == "pdf" -> parts.put(
                JSONObject().put("type", "text").put(
                    "text",
                    "(PDF joint « ${file.name} » : ce fournisseur ne lit pas les PDF. Demande à l’utilisateur de coller le texte si nécessaire.)"
                )
            )
        }
    }
    return parts
}

class ProviderError(message: String) : Exception(message)

private fun fail(message: String): Nothing = throw ProviderError(message)

object Providers {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(ProviderInput.DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val json = "application/json; charset=utf-8".toMediaType()

    fun endpointFor(provider: ProviderInput): String = when (provider.type) {
        "claude" -> ProviderInput.CLAUDE_ENDPOINT
        "openai" -> ProviderInput.OPENAI_ENDPOINT
        else -> {
            val base = provider.baseUrl.trim().trimEnd('/')
            if (base.isEmpty()) fail("Base URL manquante pour l’API personnalisée.")
            if (!base.startsWith("http://") && !base.startsWith("https://")) {
                fail("Base URL HTTP(S) requise pour une API personnalisée.")
            }
            "$base/chat/completions"
        }
    }

    private fun headers(provider: ProviderInput, stream: Boolean): Map<String, String> {
        val out = mutableMapOf("content-type" to "application/json")
        when (provider.type) {
            "claude" -> {
                out["x-api-key"] = provider.apiKey
                out["anthropic-version"] = "2023-06-01"
                if (stream) out["accept"] = "text/event-stream"
            }
            else -> if (provider.apiKey.isNotEmpty()) out["authorization"] = "Bearer ${provider.apiKey}"
        }
        return out
    }

    private fun body(
        provider: ProviderInput,
        messages: List<WireMessage>,
        stream: Boolean,
        maxTokens: Int = 4096
    ): String {
        val root = JSONObject()
        root.put("model", provider.model)
        root.put("stream", stream)
        if (provider.type == "claude") {
            root.put("max_tokens", maxTokens)
            messages.firstOrNull { it.role == "system" }?.let { root.put("system", it.content) }
            val arr = JSONArray()
            messages.filter { it.role != "system" }.forEach {
                arr.put(JSONObject().put("role", it.role).put("content", claudeContent(it)))
            }
            root.put("messages", arr)
        } else {
            val arr = JSONArray()
            messages.forEach {
                arr.put(
                    JSONObject().put("role", it.role).put(
                        "content", if (it.role == "system") it.content else openAiContent(it)
                    )
                )
            }
            root.put("messages", arr)
        }
        return root.toString()
    }

    private fun build(
        provider: ProviderInput,
        messages: List<WireMessage>,
        stream: Boolean,
        maxTokens: Int = 4096
    ): Request {
        if (provider.model.isBlank()) fail("Model ID requis.")
        val builder = Request.Builder()
            .url(endpointFor(provider))
            .post(body(provider, messages, stream, maxTokens).toRequestBody(json))
        headers(provider, stream).forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    suspend fun test(provider: ProviderInput): Boolean = withContext(Dispatchers.IO) {
        val request = build(provider, listOf(WireMessage("user", "Reply with the single word OK")), false)
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                fail("${response.code} — ${response.body?.string()?.take(400) ?: "réponse illisible"}")
            }
            true
        }
    }

    // ── automatic model selection ───────────────────────────────────────────

    /** Where the configured API publishes its catalogue. */
    fun modelsEndpoint(provider: ProviderInput): String = when (provider.type) {
        "claude" -> "https://api.anthropic.com/v1/models"
        "openai" -> "https://api.openai.com/v1/models"
        else -> {
            val base = provider.baseUrl.trim().trimEnd('/')
            if (base.isEmpty()) fail("Base URL manquante pour l’API personnalisée.")
            if (!base.startsWith("http://") && !base.startsWith("https://")) {
                fail("Base URL HTTP(S) requise pour une API personnalisée.")
            }
            "$base/models"
        }
    }

    /** Model ids exposed by the configured API (GET /models, both wire formats). */
    suspend fun listModels(provider: ProviderInput): List<String> = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(modelsEndpoint(provider)).get()
        headers(provider, false)
            .filterKeys { it != "content-type" }
            .forEach { (key, value) -> builder.header(key, value) }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                fail("${response.code} — ${response.body?.string()?.take(200) ?: "liste des modèles indisponible"}")
            }
            val payload = response.body?.string().orEmpty()
            val root = runCatching { JSONObject(payload) }.getOrNull()
            val data = root?.optJSONArray("data") ?: root?.optJSONArray("models")
            if (data == null) {
                emptyList()
            } else {
                (0 until data.length()).mapNotNull { index ->
                    val item = data.optJSONObject(index) ?: return@mapNotNull null
                    val id = item.optString("id").ifEmpty { item.optString("name") }
                    id.takeIf { it.isNotBlank() }
                }
            }
        }
    }

    /**
     * Deterministic ranking, so “automatic” always lands on the strongest
     * general-purpose chat model the API exposes: premium families first,
     * small / embedding / speech variants penalised, unknown ids kept usable.
     * Returns [fallback] (the configured Model ID) when nothing scores well.
     */
    fun pickModel(candidates: List<String>, fallback: String): String? {
        val best = candidates.distinct()
            .map { it to scoreModel(it) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
            .firstOrNull()
        return best?.first ?: fallback.takeIf { it.isNotBlank() }
    }

    private val modelFamilies = listOf(
        "claude-opus" to 120, "opus" to 115,
        "claude-sonnet" to 108, "sonnet" to 104,
        "gemini-2.5-pro" to 102, "gemini-2.5" to 96, "gemini-2.0" to 78, "gemini" to 72,
        "gpt-5" to 100, "o4" to 98, "o3" to 94,
        "gpt-4.1" to 92, "gpt-4o" to 88, "chatgpt-4o" to 86, "gpt-4" to 82,
        "deepseek-reasoner" to 90, "deepseek-chat" to 84, "deepseek" to 76,
        "command-r-plus" to 74, "mistral-large" to 74, "qwen" to 72,
        "kimi" to 70, "glm" to 68, "llama" to 66, "mistral" to 62, "command" to 58
    )

    private val modelPenalties = listOf(
        "mini" to 22, "nano" to 32, "small" to 18, "tiny" to 28, "lite" to 16,
        "haiku" to 20, "flash" to 10, "preview" to 4, "experimental" to 30,
        "vision" to 2, "code" to 6, "search" to 20, "guard" to 40,
        "legacy" to 40, "deprecated" to 200, "realtime" to 200, "audio" to 200,
        "tts" to 200, "transcribe" to 200, "whisper" to 200, "embed" to 200,
        "moderation" to 200, "dall" to 200, "image" to 200,
        "davinci" to 40, "babbage" to 60, "curie" to 60, "ada" to 60
    )

    private fun scoreModel(id: String): Int {
        val name = id.lowercase()
        if (name.contains("embed") || name.contains("whisper") || name.contains("moderation")) return -1
        var score = 24
        for ((family, weight) in modelFamilies) {
            if (name.contains(family)) score = maxOf(score, weight)
        }
        for ((marker, penalty) in modelPenalties) {
            if (name.contains(marker)) score -= penalty
        }
        if (name.endsWith(":latest") || name.endsWith("-latest")) score += 2
        return score
    }

    /** Non-streaming completion, used by the 24/7 watch worker and the study workspace. */
    suspend fun complete(provider: ProviderInput, messages: List<WireMessage>, maxTokens: Int = 4096): String =
        withContext(Dispatchers.IO) {
            val request = build(provider, messages, false, maxTokens)
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    fail("${response.code} — ${response.body?.string()?.take(400) ?: "réponse illisible"}")
                }
                val payload = response.body?.string().orEmpty()
                val root = JSONObject(payload)
                val text = if (provider.type == "claude") {
                    root.optJSONArray("content")?.optJSONObject(0)?.optString("text")
                } else {
                    root.optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")?.optString("content")
                }
                text?.takeIf { it.isNotBlank() } ?: fail("Réponse vide du fournisseur.")
            }
        }

    /**
     * Streams assistant text deltas as they arrive. Cancelling the collecting
     * coroutine aborts the HTTP call, which is how Stop is implemented.
     */
    fun stream(
        provider: ProviderInput,
        messages: List<WireMessage>,
        maxTokens: Int = 8192,
        onFinish: ((String) -> Unit)? = null,
        /** Real reasoning deltas when the provider streams some (else never called). */
        onReasoning: ((String) -> Unit)? = null
    ): Flow<String> = callbackFlow {
        val call = client.newCall(build(provider, messages, true, maxTokens))
        val isClaude = provider.type == "claude"
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val detail = response.body?.string()?.take(400) ?: "réponse illisible"
                    close(ProviderError("${response.code} — $detail"))
                    return@callbackFlow
                }
                val stream = response.body?.byteStream()
                if (stream == null) {
                    close(ProviderError("Le fournisseur n’a pas retourné de flux."))
                    return@callbackFlow
                }
                val reader: BufferedReader = stream.bufferedReader()
                val pending = StringBuilder()
                var done = false
                // Never use trySend here: its bounded buffer drops tokens when the
                // UI is busy and cuts words/lines. send() applies backpressure so
                // every delta is delivered in order and exactly once.
                suspend fun emit(payload: String): Boolean {
                    val clean = payload.trim()
                    if (clean.isEmpty()) return true
                    if (clean == "[DONE]") return false
                    reasoningOf(clean, isClaude)?.let { chunk -> onReasoning?.invoke(chunk) }
                    finishOf(clean, isClaude)?.let { reason -> onFinish?.invoke(reason) }
                    textOf(clean, isClaude)?.let { delta -> send(delta) }
                    return true
                }
                fun isJsonObject(raw: String): Boolean = runCatching { JSONObject(raw) }.isSuccess
                while (!call.isCanceled() && !done) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) {
                        if (pending.isNotEmpty()) {
                            val payload = pending.toString()
                            pending.setLength(0)
                            if (!emit(payload)) done = true
                        }
                        continue
                    }
                    if (line.startsWith("data:")) {
                        val chunk = line.substring(5).trim()
                        if (chunk.isEmpty()) continue
                        // Most providers send one JSON object per `data:` line;
                        // emit it even when the blank event separator is missing.
                        if (pending.isEmpty() && (chunk == "[DONE]" || isJsonObject(chunk))) {
                            if (!emit(chunk)) done = true
                        } else {
                            if (pending.isNotEmpty()) pending.append('\n')
                            pending.append(chunk)
                            val joined = pending.toString()
                            if (joined == "[DONE]" || isJsonObject(joined)) {
                                pending.setLength(0)
                                if (!emit(joined)) done = true
                            }
                        }
                    }
                }
                if (!done && pending.isNotEmpty()) emit(pending.toString())
            }
            close()
        } catch (e: Throwable) {
            if (call.isCanceled()) close() else close(e)
        }
        awaitClose { call.cancel() }
    }.flowOn(Dispatchers.IO)

    /** Provider stop reason (`length` / `max_tokens` = the answer was cut). */
    private fun finishOf(payload: String, isClaude: Boolean): String? = try {
        val parsed = JSONObject(payload)
        val reason = if (isClaude) {
            if (parsed.optString("type") == "message_delta") parsed.optJSONObject("delta")?.optString("stop_reason") else null
        } else {
            parsed.optJSONArray("choices")?.optJSONObject(0)?.optString("finish_reason")
        }
        reason?.takeIf { it.isNotBlank() && it != "null" }
    } catch (_: Exception) {
        null
    }

    /** Reasoning delta only when the provider really emits one (never invented). */
    private fun reasoningOf(payload: String, isClaude: Boolean): String? = try {
        val parsed = JSONObject(payload)
        if (isClaude) {
            if (parsed.optString("type") == "content_block_delta") {
                val delta = parsed.optJSONObject("delta")
                if (delta?.optString("type") == "thinking_delta") delta.optString("thinking") else null
            } else null
        } else {
            val delta = parsed.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
            val reasoning = delta?.optString("reasoning_content").orEmpty()
            if (reasoning.isNotEmpty()) reasoning else delta?.optString("reasoning").orEmpty()
        }
    }?.takeIf { it.isNotEmpty() } catch (_: Exception) {
        null
    }

    private fun textOf(payload: String, isClaude: Boolean): String? = try {
        val parsed = JSONObject(payload)
        parsed.optJSONObject("error")?.let {
            fail(it.optString("message").ifEmpty { "Erreur du fournisseur." })
        }
        val text = if (isClaude) {
            if (parsed.optString("type") == "content_block_delta") {
                parsed.optJSONObject("delta")?.optString("text")
            } else null
        } else {
            parsed.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.optString("content")
        }
        text?.takeIf { it.isNotEmpty() }
    } catch (e: ProviderError) {
        throw e
    } catch (_: Exception) {
        null
    }
}
