package io.openharness.mobile.net

import io.openharness.mobile.data.Integration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Properties
import java.util.concurrent.TimeUnit
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage

/** An integration plus its decrypted credential, kept out of the UI state. */
data class IntegrationTarget(
    val integration: Integration,
    val secret: String = "",
    /** Persists a refreshed OAuth secret (already sealed by the caller). */
    val persistSecret: (String) -> Unit = {}
)

data class IntegrationTool(
    val slug: String,
    val name: String,
    val description: String,
    val example: String
)

/**
 * Real integrations the agents can call. Tools are advertised to the model as
 * `MTOOL: <slug>.<tool> | {json}` lines and executed here — GitHub and Stack
 * Overflow over REST, Gmail over IMAP/SMTP with an app password, and any MCP
 * server over HTTP JSON-RPC. Nothing is simulated: a failure is returned to
 * the agent as text.
 */
object Integrations {

    const val GITHUB = "github"
    const val STACK = "stackoverflow"
    const val GMAIL = "gmail"
    const val MCP = "mcp"
    const val GOOGLE_CALENDAR = NativeIntegrations.GOOGLE_CALENDAR
    const val GOOGLE_GMAIL = NativeIntegrations.GOOGLE_GMAIL

    val kinds = listOf(GITHUB, STACK, GMAIL, GOOGLE_CALENDAR, GOOGLE_GMAIL, MCP)

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun slug(name: String): String {
        val folded = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
        val cleaned = folded.map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }.joinToString("")
        return cleaned.trim('_').ifEmpty { "integration" }
    }

    private fun targetSlug(name: String): String = slug(name)

    // ── catalogue ───────────────────────────────────────────────────────────
    suspend fun catalogue(targets: List<IntegrationTarget>): List<IntegrationTool> = withContext(Dispatchers.IO) {
        val out = mutableListOf<IntegrationTool>()
        targets.filter { it.integration.enabled }.forEach { target ->
            val ref = targetSlug(target.integration.name)
            when (target.integration.kind) {
                GITHUB -> out += listOf(
                    IntegrationTool(ref, "notifications", "Notifications GitHub", """{"all":false}"""),
                    IntegrationTool(ref, "issues", "Issues du dépôt configuré", """{"state":"open"}"""),
                    IntegrationTool(ref, "create_issue", "Crée une issue dans le dépôt", """{"title":"…","body":"…"}"""),
                    IntegrationTool(ref, "search", "Recherche GitHub", """{"q":"is:issue is:open"}""")
                )
                STACK -> out += IntegrationTool(
                    ref, "search", "Recherche Stack Overflow", """{"q":"kotlin coroutines","limit":5}"""
                )
                GMAIL -> out += listOf(
                    IntegrationTool(ref, "inbox", "Derniers e-mails", """{"count":5}"""),
                    IntegrationTool(ref, "search", "Recherche d’e-mails", """{"q":"facture","count":5}"""),
                    IntegrationTool(ref, "send", "Envoie un e-mail", """{"to":"…","subject":"…","body":"…","confirm":true}""")
                )
                GOOGLE_CALENDAR, GOOGLE_GMAIL -> out += NativeIntegrations.tools(ref, target.integration.kind)
                MCP -> out += try {
                    mcpTools(target)
                } catch (_: Throwable) {
                    emptyList()
                }
            }
        }
        out
    }

    /** Human-readable catalogue injected into the system prompt. */
    fun promptSection(tools: List<IntegrationTool>): String {
        if (tools.isEmpty()) return ""
        val lines = tools.joinToString("\n") { tool ->
            "- ${tool.slug}.${tool.name} — ${tool.description} — arguments : ${tool.example}"
        }
        return """

Outils d’intégration disponibles (agenda Google, Gmail, GitHub, Stack Overflow, MCP…) :
$lines

Pour utiliser un outil, écris une ligne complète et rien d’autre dessus :
MTOOL: <intégration>.<outil> | {arguments JSON}
Une seule ligne MTOOL par tour. Le résultat te sera renvoyé dans le message suivant (MTOOL_RESULT), puis tu répondras à l’utilisateur.
Si aucun outil ne convient, réponds normalement sans MTOOL.

Règles pour Gmail : avant d’envoyer un e-mail (outil « send »), affiche clairement dans ta réponse le destinataire, l’objet et le corps du message, puis demande à l’utilisateur de confirmer. N’appelle jamais « send » avec "confirm": true sans son accord explicite dans le message précédent. Pour lire un e-mail précis, utilise d’abord inbox ou search pour obtenir son id, puis read.
Règles pour l’agenda : utilise des dates ISO 8601 (ex. 2026-01-15T14:00:00+01:00, ou 2026-01-15 pour une journée entière) pour create_event. Tu peux lister ou chercher les événements avant de créer.
""".trimIndent()
    }

    // ── dispatch ────────────────────────────────────────────────────────────
    suspend fun call(targets: List<IntegrationTarget>, target: String, args: JSONObject): String =
        withContext(Dispatchers.IO) {
            val separator = target.lastIndexOf('.')
            if (separator <= 0) return@withContext "Outil inconnu : $target"
            val ref = target.substring(0, separator)
            val tool = target.substring(separator + 1)
            val item = targets.firstOrNull { it.integration.enabled && targetSlug(it.integration.name) == ref }
                ?: return@withContext "Intégration inactive ou inconnue : $ref"
            try {
                when (item.integration.kind) {
                    GITHUB -> github(item, tool, args)
                    STACK -> stack(item, tool, args)
                    GMAIL -> gmail(item, tool, args)
                    GOOGLE_CALENDAR, GOOGLE_GMAIL -> NativeIntegrations.call(item, tool, args)
                    MCP -> mcpCall(item, tool, args)
                    else -> "Type d’intégration inconnu : ${item.integration.kind}"
                }
            } catch (e: Throwable) {
                "Échec de $target : ${e.message ?: e::class.java.simpleName}"
            }.take(12_000)
        }

    // ── GitHub ──────────────────────────────────────────────────────────────
    private fun github(target: IntegrationTarget, tool: String, args: JSONObject): String {
        val config = configOf(target.integration)
        val api = config.optString("api").ifBlank { "https://api.github.com" }.trimEnd('/')
        val repo = config.optString("repo").trim()
        val headers = mapOf(
            "authorization" to "Bearer ${target.secret}",
            "accept" to "application/vnd.github+json",
            "x-github-api-version" to "2022-11-28",
            "user-agent" to "OpenHarness"
        )
        return when (tool) {
            "notifications" -> {
                val all = if (args.optBoolean("all", false)) "true" else "false"
                formatNotifications(httpGet("$api/notifications?all=$all&per_page=10", headers))
            }
            "issues" -> {
                require(repo.contains("/")) { "Renseignez « dépôt » (owner/name) dans l’intégration" }
                val state = args.optString("state").ifBlank { "open" }
                val body = httpGet("$api/repos/$repo/issues?state=$state&per_page=10", headers)
                formatIssues(body)
            }
            "create_issue" -> {
                require(repo.contains("/")) { "Renseignez « dépôt » (owner/name) dans l’intégration" }
                val title = args.optString("title").trim()
                require(title.isNotEmpty()) { "Titre d’issue manquant" }
                val payload = JSONObject().put("title", title).put("body", args.optString("body")).toString()
                val body = httpPost("$api/repos/$repo/issues", headers, payload)
                val created = JSONObject(body)
                "Issue créée : #${created.optInt("number")} ${created.optString("title")} — ${created.optString("html_url")}"
            }
            "search" -> {
                val query = args.optString("q").trim()
                require(query.isNotEmpty()) { "Requête de recherche vide" }
                val body = httpGet("$api/search/issues?q=${enc(query)}&per_page=10", headers)
                formatIssues(body, key = "items")
            }
            else -> "Outil GitHub inconnu : $tool"
        }
    }

    /** GitHub /notifications answers with a bare array; tolerate a wrapped object too. */
    fun formatNotifications(body: String): String {
        val trimmed = body.trim()
        val items = try {
            if (trimmed.startsWith("[")) org.json.JSONArray(trimmed)
            else JSONObject(trimmed).optJSONArray("notifications")
        } catch (_: Throwable) {
            null
        }
        if (items == null || items.length() == 0) return "Aucune notification GitHub non lue."
        return (0 until items.length()).joinToString("\n") { index ->
            val item = items.optJSONObject(index) ?: return@joinToString ""
            val subject = item.optJSONObject("subject")
            val repository = item.optJSONObject("repository")
            "• [${subject?.optString("type") ?: "?"}] ${subject?.optString("title") ?: "(sans titre)"}" +
                " — ${repository?.optString("full_name") ?: ""} — ${item.optString("reason")}"
        }
    }

    private fun formatIssues(body: String, key: String = ""): String {
        val trimmed = body.trim()
        // /repos/{repo}/issues answers with an array, /search/issues with an object.
        val items = if (trimmed.startsWith("[")) {
            org.json.JSONArray(trimmed)
        } else {
            val root = JSONObject(trimmed)
            (if (key.isEmpty()) root.optJSONArray("issues") else root.optJSONArray(key))
                ?: root.optJSONArray("items")
        }
        if (items == null || items.length() == 0) return "Aucune issue."
        return (0 until items.length()).joinToString("\n") { index ->
            val issue = items.optJSONObject(index) ?: return@joinToString ""
            val number = issue.optInt("number")
            val title = issue.optString("title")
            val state = issue.optString("state")
            val user = issue.optJSONObject("user")?.optString("login")
            "• #$number [$state] $title — @${user ?: "?"} — ${issue.optString("html_url")}"
        }
    }

    // ── Stack Overflow ──────────────────────────────────────────────────────
    private fun stack(target: IntegrationTarget, tool: String, args: JSONObject): String {
        if (tool != "search") return "Outil Stack Overflow inconnu : $tool"
        val config = configOf(target.integration)
        val api = config.optString("api").ifBlank { "https://api.stackexchange.com/2.3" }.trimEnd('/')
        val query = args.optString("q").trim()
        require(query.isNotEmpty()) { "Requête de recherche vide" }
        val limit = args.optInt("limit", 5).coerceIn(1, 10)
        val body = httpGet(
            "$api/search/advanced?order=desc&sort=relevance&q=${enc(query)}&site=stackoverflow&pagesize=$limit",
            emptyMap()
        )
        val items = JSONObject(body).optJSONArray("items") ?: return "Aucun résultat Stack Overflow."
        if (items.length() == 0) return "Aucun résultat Stack Overflow pour « $query »."
        return (0 until items.length()).joinToString("\n") { index ->
            val item = items.optJSONObject(index) ?: return@joinToString ""
            val title = item.optString("title").replace("&quot;", "\"").replace("&#39;", "'")
            "• $title — score ${item.optInt("score")}, ${item.optInt("answer_count")} réponse(s)" +
                (if (item.optBoolean("is_answered")) " ✓" else "") + " — ${item.optString("link")}"
        }
    }

    // ── Gmail (IMAP + SMTP, app password) ───────────────────────────────────
    private fun gmail(target: IntegrationTarget, tool: String, args: JSONObject): String {
        val config = configOf(target.integration)
        val email = config.optString("email").trim()
        val password = target.secret
        require(email.contains("@")) { "Adresse Gmail manquante dans l’intégration" }
        require(password.isNotBlank()) { "Mot de passe d’application manquant" }
        return when (tool) {
            "inbox" -> gmailList(email, password, "", args.optInt("count", 5))
            "search" -> gmailList(email, password, args.optString("q"), args.optInt("count", 5))
            "send" -> gmailSend(email, password, args)
            else -> "Outil Gmail inconnu : $tool"
        }
    }

    private fun imapSession(): Session {
        val props = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.host", "imap.gmail.com")
            put("mail.imaps.port", "993")
            put("mail.imaps.ssl.enable", "true")
            put("mail.imaps.connectiontimeout", "15000")
            put("mail.imaps.timeout", "20000")
        }
        return Session.getInstance(props)
    }

    private fun gmailList(email: String, password: String, query: String, count: Int): String {
        val store = imapSession().getStore("imaps")
        store.connect("imap.gmail.com", email, password)
        try {
            val folder = store.getFolder("INBOX")
            folder.open(Folder.READ_ONLY)
            try {
                val total = folder.messageCount
                if (total == 0) return "Boîte de réception vide."
                val window = folder.getMessages(maxOf(1, total - 79), total)
                val out = mutableListOf<String>()
                val limit = count.coerceIn(1, 20)
                for (index in window.indices.reversed()) {
                    val message = window[index]
                    val subject = message.subject ?: "(sans objet)"
                    val sender = (message.from?.firstOrNull() as? InternetAddress)?.address ?: "?"
                    val sent = message.sentDate?.toString() ?: ""
                    val snippet = runCatching { extractText(message).take(400) }.getOrDefault("")
                    if (query.isNotBlank() && !"$subject $sender $snippet".lowercase().contains(query.lowercase())) continue
                    out += "• $subject — $sender — $sent\n  $snippet"
                    if (out.size >= limit) break
                }
                return if (out.isEmpty()) {
                    if (query.isBlank()) "Aucun message." else "Aucun message ne correspond à « $query »."
                } else {
                    out.joinToString("\n\n")
                }
            } finally {
                folder.close(false)
            }
        } finally {
            store.close()
        }
    }

    private fun extractText(message: Message): String {
        val plain = when {
            message.isMimeType("text/plain") -> message.content?.toString().orEmpty()
            message.isMimeType("text/html") -> message.content?.toString()?.replace(Regex("<[^>]+>"), " ").orEmpty()
            message.isMimeType("multipart/*") -> {
                val multipart = message.content as? javax.mail.Multipart
                var found = ""
                if (multipart != null) {
                    for (index in 0 until multipart.count) {
                        val part = multipart.getBodyPart(index)
                        if (part.isMimeType("text/plain")) {
                            found = part.content?.toString().orEmpty()
                            break
                        }
                        if (part.isMimeType("text/html") && found.isEmpty()) {
                            found = part.content?.toString()?.replace(Regex("<[^>]+>"), " ").orEmpty()
                        }
                    }
                }
                found
            }
            else -> ""
        }
        return plain.replace(Regex("[ \\t]+"), " ").trim()
    }

    private fun gmailSend(email: String, password: String, args: JSONObject): String {
        val to = args.optString("to").trim()
        val subject = args.optString("subject").ifBlank { "(sans objet)" }
        val body = args.optString("body")
        require(to.contains("@")) { "Destinataire invalide" }
        if (!args.optBoolean("confirm", false)) {
            return "Envoi bloqué : demande d’abord la confirmation de l’utilisateur, " +
                "puis rappelle l’outil avec \"confirm\": true."
        }
        val props = Properties().apply {
            put("mail.smtp.host", "smtp.gmail.com")
            put("mail.smtp.port", "465")
            put("mail.smtp.auth", "true")
            put("mail.smtp.ssl.enable", "true")
        }
        val session = Session.getInstance(props, object : javax.mail.Authenticator() {
            override fun getPasswordAuthentication() = javax.mail.PasswordAuthentication(email, password)
        })
        val mail = MimeMessage(session).apply {
            setFrom(InternetAddress(email))
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
            setSubject(subject, "UTF-8")
            setText(body, "UTF-8")
        }
        Transport.send(mail)
        return "E-mail envoyé à $to — objet : $subject"
    }

    // ── MCP (HTTP JSON-RPC) ─────────────────────────────────────────────────
    private fun mcpEndpoint(item: Integration): String {
        val url = configOf(item).optString("url").trim()
        require(url.startsWith("http://") || url.startsWith("https://")) {
            "URL HTTP(S) du serveur MCP requise"
        }
        return url
    }

    private fun mcpHeaders(target: IntegrationTarget): Map<String, String> {
        val headers = mutableMapOf(
            "accept" to "application/json, text/event-stream",
            "content-type" to "application/json"
        )
        if (target.secret.isNotBlank()) headers["authorization"] = "Bearer ${target.secret}"
        return headers
    }

    private fun mcpRpc(target: IntegrationTarget, payload: JSONObject): JSONObject {
        val body = httpPost(mcpEndpoint(target.integration), mcpHeaders(target), payload.toString())
        return parseMcp(body)
    }

    private fun parseMcp(body: String): JSONObject {
        val trimmed = body.trim()
        if (trimmed.startsWith("{")) return JSONObject(trimmed)
        trimmed.lineSequence()
            .filter { it.startsWith("data:") }
            .map { it.removePrefix("data:").trim() }
            .lastOrNull { it.startsWith("{") }
            ?.let { return JSONObject(it) }
        error("Réponse MCP illisible")
    }

    private fun mcpInitialize(target: IntegrationTarget): JSONObject = mcpRpc(
        target,
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 1)
            .put("method", "initialize")
            .put(
                "params", JSONObject()
                    .put("protocolVersion", "2024-11-05")
                    .put("capabilities", JSONObject())
                    .put("clientInfo", JSONObject().put("name", "OpenHarness").put("version", "0.7.0"))
            )
    )

    private fun mcpTools(target: IntegrationTarget): List<IntegrationTool> {
        mcpInitialize(target)
        val response = mcpRpc(
            target,
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 2)
                .put("method", "tools/list")
                .put("params", JSONObject())
        )
        val tools = response.optJSONObject("result")?.optJSONArray("tools") ?: return emptyList()
        val ref = targetSlug(target.integration.name)
        return (0 until tools.length()).mapNotNull { index ->
            val tool = tools.optJSONObject(index) ?: return@mapNotNull null
            val name = tool.optString("name")
            if (name.isBlank()) {
                null
            } else {
                IntegrationTool(ref, name, tool.optString("description").take(160), "{}")
            }
        }
    }

    private fun mcpCall(target: IntegrationTarget, tool: String, args: JSONObject): String {
        mcpInitialize(target)
        val response = mcpRpc(
            target,
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 3)
                .put("method", "tools/call")
                .put("params", JSONObject().put("name", tool).put("arguments", args))
        )
        response.optJSONObject("error")?.let { return "Erreur MCP : ${it.optString("message")}" }
        val result = response.optJSONObject("result") ?: return "Réponse MCP vide"
        val content = result.optJSONArray("content")
        if (content != null) {
            val text = (0 until content.length()).mapNotNull { index ->
                content.optJSONObject(index)?.optString("text")?.takeIf { it.isNotBlank() }
            }.joinToString("\n")
            if (text.isNotBlank()) return text
        }
        return result.toString()
    }

    // ── helpers ─────────────────────────────────────────────────────────────
    private fun configOf(item: Integration): JSONObject =
        runCatching { JSONObject(item.config.ifBlank { "{}" }) }.getOrElse { JSONObject() }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun httpGet(url: String, headers: Map<String, String>): String {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (key, value) -> builder.header(key, value) }
        client.newCall(builder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("HTTP ${response.code} — ${body.take(300)}")
            return body
        }
    }

    private fun httpPost(url: String, headers: Map<String, String>, payload: String): String {
        val builder = Request.Builder().url(url).post(payload.toRequestBody(jsonType))
        headers.forEach { (key, value) -> builder.header(key, value) }
        client.newCall(builder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("HTTP ${response.code} — ${body.take(300)}")
            return body
        }
    }
}

/** Parses the single `MTOOL: <slug>.<tool> | {json}` line an agent may emit. */
object ToolCall {

    private val marker = Regex("""^[ \t]*MTOOL:[ \t]*([A-Za-z0-9_.\-]+)[ \t]*\|[ \t]*(\{.*\})[ \t]*$""")
    private val fenceLine = Regex("^\\s*```")
    private val blankRuns = Regex("\\n{3,}")

    /**
     * Blank out fenced code blocks (``` … ```). Action markers inside a code
     * block are code the user asked for, never a tool call.
     */
    fun maskFencedCode(text: String): String {
        if (!text.contains("```")) return text
        var fenced = false
        return text.split("\n").joinToString("\n") { line ->
            if (fenceLine.containsMatchIn(line)) {
                fenced = !fenced
                line
            } else if (fenced) "" else line
        }
    }

    fun parse(text: String): Pair<String, JSONObject>? {
        val masked = maskFencedCode(text)
        val line = masked.split("\n").firstNotNullOfOrNull { marker.find(it) } ?: return null
        val target = line.groupValues[1]
        val args = runCatching { JSONObject(line.groupValues[2]) }.getOrNull() ?: JSONObject()
        return target to args
    }

    /** What the user should see while tokens arrive (drops a half-written call outside code). */
    fun visible(text: String): String {
        if (!text.contains("MTOOL:")) return text
        val masked = maskFencedCode(text)
        val lines = text.split("\n")
        val maskedLines = masked.split("\n")
        var fenced = false
        for (i in lines.indices) {
            val line = maskedLines.getOrElse(i) { "" }
            if (fenceLine.containsMatchIn(lines[i])) { fenced = !fenced; continue }
            if (fenced) continue
            if (line.contains("MTOOL:")) {
                // Keep lines before the call; a partially written marker on this line is hidden.
                val prefix = lines.subList(0, i).joinToString("\n")
                val before = line.substringBefore("MTOOL:").trimEnd()
                return listOf(prefix, before).filter { it.isNotBlank() }.joinToString("\n").trimEnd()
            }
        }
        return text
    }

    fun strip(text: String): String {
        if (!text.contains("MTOOL:")) return text.trim()
        var fenced = false
        val kept = text.split("\n").filter { line ->
            if (fenceLine.containsMatchIn(line)) { fenced = !fenced; true }
            else if (fenced) true
            else !marker.containsMatchIn(line)
        }
        return kept.joinToString("\n").replace(blankRuns, "\n\n").trim()
    }
}
