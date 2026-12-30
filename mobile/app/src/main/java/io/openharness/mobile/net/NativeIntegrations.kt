package io.openharness.mobile.net

import android.util.Base64
import io.openharness.mobile.data.Integration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Properties
import java.util.concurrent.TimeUnit
import javax.mail.Message
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage

/** A native (non-MCP) integration provider: OAuth endpoints, scopes and agent tools. */
data class NativeProvider(
    val kind: String,
    val titleFr: String,
    val titleEn: String,
    val authorizeEndpoint: String,
    val tokenEndpoint: String,
    val userInfoEndpoint: String,
    val scopes: List<String>,
    val requiresClientSecret: Boolean,
    val tools: List<IntegrationTool>
)

/**
 * Registry of direct mobile integrations. Adding a service means adding one
 * NativeProvider to [providers] and one branch in [call]. Credentials and tokens
 * are handled by the generic OAuth engine; nothing here talks to MCP.
 */
object NativeIntegrations {

    const val GOOGLE_CALENDAR = "google_calendar"
    const val GOOGLE_GMAIL = "google_gmail"

    private const val GOOGLE_AUTH = "https://accounts.google.com/o/oauth2/v2/auth"
    private const val GOOGLE_TOKEN = "https://oauth2.googleapis.com/token"
    private const val GOOGLE_USERINFO = "https://openidconnect.googleapis.com/v1/userinfo"
    private const val CALENDAR_API = "https://www.googleapis.com/calendar/v3"
    private const val GMAIL_API = "https://gmail.googleapis.com/gmail/v1"

    val providers: List<NativeProvider> = listOf(
        NativeProvider(
            kind = GOOGLE_CALENDAR,
            titleFr = "Google Agenda",
            titleEn = "Google Calendar",
            authorizeEndpoint = GOOGLE_AUTH,
            tokenEndpoint = GOOGLE_TOKEN,
            userInfoEndpoint = GOOGLE_USERINFO,
            scopes = listOf(
                "openid",
                "email",
                "https://www.googleapis.com/auth/calendar.events"
            ),
            requiresClientSecret = true,
            tools = listOf(
                IntegrationTool(
                    "", "list_events",
                    "Liste les événements à venir de l’agenda Google Calendar",
                    """{"days":7,"count":10}"""
                ),
                IntegrationTool(
                    "", "search_events",
                    "Cherche des événements dans l’agenda Google Calendar par mots-clés",
                    """{"q":"dentiste","days":60,"count":10}"""
                ),
                IntegrationTool(
                    "", "create_event",
                    "Crée un événement dans l’agenda Google Calendar (dates ISO 8601)",
                    """{"summary":"Dentiste","start":"2026-01-15T14:00:00+01:00","end":"2026-01-15T15:00:00+01:00","location":"Cabinet","description":"Contrôle"}"""
                )
            )
        ),
        NativeProvider(
            kind = GOOGLE_GMAIL,
            titleFr = "Gmail (Google)",
            titleEn = "Gmail (Google)",
            authorizeEndpoint = GOOGLE_AUTH,
            tokenEndpoint = GOOGLE_TOKEN,
            userInfoEndpoint = GOOGLE_USERINFO,
            scopes = listOf(
                "openid",
                "email",
                "https://www.googleapis.com/auth/gmail.readonly",
                "https://www.googleapis.com/auth/gmail.send"
            ),
            requiresClientSecret = true,
            tools = listOf(
                IntegrationTool(
                    "", "inbox",
                    "Derniers e-mails de la boîte de réception Gmail",
                    """{"count":5}"""
                ),
                IntegrationTool(
                    "", "search",
                    "Recherche des e-mails Gmail (syntaxe Gmail : from:, is:unread, facture…)",
                    """{"q":"facture","count":5}"""
                ),
                IntegrationTool(
                    "", "read",
                    "Lit le contenu complet d’un e-mail Gmail par son identifiant",
                    """{"id":"18c0abc123"}"""
                ),
                IntegrationTool(
                    "", "send",
                    "Envoie un e-mail Gmail après confirmation explicite de l’utilisateur (confirm:true)",
                    """{"to":"ami@exemple.com","subject":"Bonjour","body":"Texte du message","confirm":true}"""
                )
            )
        )
    )

    val kinds: List<String> = providers.map { it.kind }

    fun provider(kind: String): NativeProvider? = providers.firstOrNull { it.kind == kind }

    fun isNative(kind: String): Boolean = provider(kind) != null

    fun tools(ref: String, kind: String): List<IntegrationTool> =
        provider(kind)?.tools?.map { it.copy(slug = ref) } ?: emptyList()

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun call(target: IntegrationTarget, tool: String, args: JSONObject): String =
        withContext(Dispatchers.IO) {
            val item = target.integration
            val provider = provider(item.kind)
                ?: error("Type d’intégration natif inconnu : ${item.kind}")
            val config = runCatching { JSONObject(item.config.ifBlank { "{}" }) }.getOrElse { JSONObject() }
            val clientId = config.optString("clientId").trim()
            val email = config.optString("email").trim()
            val token = accessToken(target, provider, clientId)
            when (item.kind) {
                GOOGLE_CALENDAR -> calendarCall(token, tool, args)
                GOOGLE_GMAIL -> gmailCall(token, email, tool, args)
                else -> "Type d’intégration natif inconnu : ${item.kind}"
            }
        }

    // ── token lifecycle ─────────────────────────────────────────────────────
    private suspend fun accessToken(target: IntegrationTarget, provider: NativeProvider, clientId: String): String {
        val stored = OAuth.parseStoredOAuth(target.secret)
        if (!OAuth.isExpired(stored.expiresAt, stored.accessToken)) return stored.accessToken
        if (stored.refreshToken.isBlank()) {
            error("Jeton Google expiré et aucun jeton de rafraîchissement : reconnectez l’intégration.")
        }
        if (clientId.isBlank()) error("Client ID Google manquant : reconnectez l’intégration.")
        val fresh = OAuth.refreshToken(
            provider.tokenEndpoint,
            clientId,
            stored.clientSecret,
            stored.refreshToken
        )
        val next = stored.copy(
            accessToken = fresh.accessToken,
            refreshToken = fresh.refreshToken.ifBlank { stored.refreshToken },
            expiresAt = fresh.expiresAt,
            scope = fresh.scope.ifBlank { stored.scope },
            tokenType = fresh.tokenType.ifBlank { stored.tokenType }
        )
        target.persistSecret(OAuth.encodeStoredOAuth(next))
        return next.accessToken
    }

    // ── HTTP helpers ────────────────────────────────────────────────────────
    private fun googleError(response: okhttp3.Response, body: String): String {
        val json = runCatching { JSONObject(body) }.getOrNull()
        val message = json?.optJSONObject("error")?.optString("message")
            ?: json?.optString("error_description")
            ?: json?.optString("error")
            ?: ""
        val detail = message.ifBlank { body.take(220) }
        return when (response.code) {
            401 -> "Accès Google refusé (401) : reconnectez l’intégration. $detail"
            403 -> "Accès Google refusé (403) : vérifiez les autorisations accordées. $detail"
            404 -> "Ressource Google introuvable (404). $detail"
            429 -> "Quota Google atteint (429) : réessayez plus tard. $detail"
            else -> "Google API HTTP ${response.code} — $detail"
        }
    }

    private fun getJson(url: String, token: String): JSONObject {
        val request = Request.Builder().url(url)
            .header("authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) error(googleError(response, body))
            if (body.isBlank()) return JSONObject()
            return JSONObject(body)
        }
    }

    private fun postJson(url: String, token: String, payload: JSONObject): JSONObject {
        val request = Request.Builder().url(url)
            .header("authorization", "Bearer $token")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) error(googleError(response, body))
            if (body.isBlank()) return JSONObject()
            return JSONObject(body)
        }
    }

    private fun enc(value: String): String = OAuth.encode(value)

    // ── Google Calendar ─────────────────────────────────────────────────────
    private fun calendarCall(token: String, tool: String, args: JSONObject): String = when (tool) {
        "list_events" -> calendarList(token, args, search = false)
        "search_events" -> calendarList(token, args, search = true)
        "create_event" -> calendarCreate(token, args)
        else -> "Outil Google Agenda inconnu : $tool"
    }

    private fun calendarList(token: String, args: JSONObject, search: Boolean): String {
        val defaultDays = if (search) 30 else 7
        val days = args.optInt("days", defaultDays).coerceIn(1, 90)
        val count = args.optInt("count", 10).coerceIn(1, 25)
        val fromText = args.optString("from").trim()
        val toText = args.optString("to").trim()
        val from = if (fromText.isBlank()) Instant.now() else parseCalendarInstant(fromText)
        val to = if (toText.isNotBlank()) {
            parseCalendarInstant(toText)
        } else {
            from.plusSeconds(days.toLong() * 86_400L)
        }
        val query = args.optString("q").trim()
        if (search && query.isBlank()) return "Recherche vide : indiquez « q » (mots-clés)."
        val url = buildString {
            append("$CALENDAR_API/calendars/primary/events?singleEvents=true&orderBy=startTime")
            append("&maxResults=$count")
            append("&timeMin=${enc(from.toString())}")
            append("&timeMax=${enc(to.toString())}")
            if (query.isNotBlank()) append("&q=${enc(query)}")
        }
        val body = getJson(url, token)
        return formatCalendarEvents(body, query)
    }

    /** Parses ISO 8601 date-times with offset/Z, or a bare yyyy-MM-dd date. */
    private fun parseCalendarInstant(value: String): Instant {
        val clean = value.trim()
        if (Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(clean)) {
            return LocalDate.parse(clean).atStartOfDay().toInstant(ZoneOffset.UTC)
        }
        return try {
            OffsetDateTime.parse(clean).toInstant()
        } catch (_: DateTimeParseException) {
            try {
                Instant.parse(clean)
            } catch (_: DateTimeParseException) {
                throw IllegalArgumentException(
                    "Date ISO 8601 invalide : « $clean » (ex. 2026-01-15T14:00:00+01:00 ou 2026-01-15)."
                )
            }
        }
    }

    fun formatCalendarEvents(body: JSONObject, query: String = ""): String {
        val items = body.optJSONArray("items") ?: JSONArray()
        if (items.length() == 0) {
            return if (query.isBlank()) "Aucun événement sur cette période."
            else "Aucun événement ne correspond à « $query »."
        }
        return (0 until items.length()).joinToString("\n") { index ->
            val event = items.optJSONObject(index) ?: return@joinToString ""
            val start = event.optJSONObject("start")
            val end = event.optJSONObject("end")
            val startText = start?.optString("dateTime")?.ifBlank { start.optString("date") } ?: "?"
            val endText = end?.optString("dateTime")?.ifBlank { end.optString("date") } ?: "?"
            val summary = event.optString("summary").ifBlank { "(sans titre)" }
            val location = event.optString("location").trim()
            val id = event.optString("id")
            val link = event.optString("htmlLink")
            buildString {
                append("• $startText → $endText — $summary")
                if (location.isNotBlank()) append(" — lieu : $location")
                if (id.isNotBlank()) append(" — id:$id")
                if (link.isNotBlank()) append("\n  $link")
            }
        }.trim()
    }

    private fun calendarCreate(token: String, args: JSONObject): String {
        val summary = args.optString("summary").trim()
        require(summary.isNotEmpty()) { "Titre de l’événement manquant (summary)." }
        val start = args.optString("start").trim()
        val end = args.optString("end").trim()
        require(start.isNotEmpty()) { "Date de début manquante (start, ISO 8601)." }
        require(end.isNotEmpty()) { "Date de fin manquante (end, ISO 8601)." }
        val timeZone = args.optString("timeZone").trim()
        val payload = JSONObject()
            .put("summary", summary)
            .put("start", eventTime(start, timeZone))
            .put("end", eventTime(end, timeZone))
        val description = args.optString("description").trim()
        if (description.isNotEmpty()) payload.put("description", description)
        val location = args.optString("location").trim()
        if (location.isNotEmpty()) payload.put("location", location)
        val attendees = parseAttendees(args)
        if (attendees.length() > 0) payload.put("attendees", attendees)
        val created = postJson("$CALENDAR_API/calendars/primary/events", token, payload)
        val link = created.optString("htmlLink")
        return "Événement créé : $summary — $start → $end" + if (link.isNotBlank()) " — $link" else ""
    }

    private fun eventTime(value: String, timeZone: String): JSONObject {
        if (Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(value)) {
            return JSONObject().put("date", value)
        }
        require(value.contains("T")) {
            "Date ISO 8601 invalide : « $value » (ex. 2026-01-15T14:00:00+01:00)."
        }
        val time = JSONObject().put("dateTime", value)
        if (timeZone.isNotBlank()) time.put("timeZone", timeZone)
        return time
    }

    private fun parseAttendees(args: JSONObject): JSONArray {
        val out = JSONArray()
        val array = args.optJSONArray("attendees")
        if (array != null) {
            for (i in 0 until array.length()) {
                val email = array.optString(i).trim()
                if (email.contains("@")) out.put(JSONObject().put("email", email))
            }
        } else {
            args.optString("attendees").split(",").map { it.trim() }.filter { it.contains("@") }
                .forEach { out.put(JSONObject().put("email", it)) }
        }
        return out
    }

    // ── Gmail (REST API) ────────────────────────────────────────────────────
    private fun gmailCall(token: String, ownerEmail: String, tool: String, args: JSONObject): String = when (tool) {
        "inbox" -> gmailList(token, "", args.optInt("count", 5), inboxOnly = true)
        "search" -> {
            val query = args.optString("q").trim()
            if (query.isBlank()) "Recherche vide : indiquez « q » (ex. facture, from:ami@…)."
            else gmailList(token, query, args.optInt("count", 5), inboxOnly = false)
        }
        "read" -> gmailRead(token, args.optString("id").trim())
        "send" -> gmailSend(token, ownerEmail, args)
        else -> "Outil Gmail inconnu : $tool"
    }

    private fun gmailList(token: String, query: String, count: Int, inboxOnly: Boolean): String {
        val limit = count.coerceIn(1, 15)
        val url = buildString {
            append("$GMAIL_API/users/me/messages?maxResults=$limit")
            if (query.isNotBlank()) append("&q=${enc(query)}")
            if (inboxOnly && query.isBlank()) append("&labelIds=INBOX")
        }
        val body = getJson(url, token)
        val messages = body.optJSONArray("messages") ?: JSONArray()
        if (messages.length() == 0) {
            return when {
                query.isNotBlank() -> "Aucun e-mail ne correspond à « $query »."
                else -> "Boîte de réception vide."
            }
        }
        val lines = mutableListOf<String>()
        for (i in 0 until messages.length()) {
            val id = messages.optJSONObject(i)?.optString("id").orEmpty()
            if (id.isBlank()) continue
            val detail = runCatching {
                getJson(
                    "$GMAIL_API/users/me/messages/${enc(id)}?format=metadata" +
                        "&metadataHeaders=Subject&metadataHeaders=From&metadataHeaders=Date",
                    token
                )
            }.getOrNull() ?: continue
            val headers = headerMap(detail)
            val subject = headers["subject"]?.ifBlank { "(sans objet)" } ?: "(sans objet)"
            val from = headers["from"]?.ifBlank { "?" } ?: "?"
            val date = headers["date"].orEmpty()
            val snippet = detail.optString("snippet")
            val datePart = if (date.isNotBlank()) " — $date" else ""
            val snippetPart = if (snippet.isNotBlank()) "\n  $snippet" else ""
            lines += "• [id:$id] $subject — $from$datePart$snippetPart"
        }
        return if (lines.isEmpty()) "Aucun message." else lines.joinToString("\n\n")
    }

    private fun headerMap(message: JSONObject): Map<String, String> {
        val out = mutableMapOf<String, String>()
        val payload = message.optJSONObject("payload") ?: return out
        val headers = payload.optJSONArray("headers") ?: return out
        for (i in 0 until headers.length()) {
            val header = headers.optJSONObject(i) ?: continue
            val name = header.optString("name").lowercase()
            if (name.isNotBlank()) out[name] = header.optString("value")
        }
        return out
    }

    private fun gmailRead(token: String, id: String): String {
        if (id.isBlank()) return "Identifiant d’e-mail manquant (id)."
        val message = getJson("$GMAIL_API/users/me/messages/${enc(id)}?format=full", token)
        val headers = headerMap(message)
        val body = extractGmailBody(message.optJSONObject("payload")).trim()
        return buildString {
            append("De : ${headers["from"].orEmpty()}\n")
            append("À : ${headers["to"].orEmpty()}\n")
            append("Date : ${headers["date"].orEmpty()}\n")
            append("Objet : ${headers["subject"].orEmpty().ifBlank { "(sans objet)" }}\n\n")
            append(body.ifBlank { "(corps vide)" }.take(6_000))
        }
    }

    private fun extractGmailBody(payload: JSONObject?): String {
        if (payload == null) return ""
        val mime = payload.optString("mimeType").lowercase()
        val data = payload.optJSONObject("body")?.optString("data").orEmpty()
        if (data.isNotBlank()) {
            val text = decodeBase64Url(data)
            if (mime == "text/html") return stripHtml(text)
            if (mime == "text/plain" || mime.isEmpty()) return text
        }
        val parts = payload.optJSONArray("parts")
        if (parts != null) {
            var htmlFallback = ""
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val text = extractGmailBody(part)
                if (text.isBlank()) continue
                if (part.optString("mimeType").equals("text/plain", true)) return text
                if (htmlFallback.isBlank()) htmlFallback = text
            }
            return htmlFallback
        }
        return if (data.isNotBlank()) stripHtml(decodeBase64Url(data)) else ""
    }

    private fun decodeBase64Url(data: String): String = runCatching {
        val clean = data.trim().replace('+', '-').replace('/', '_')
        val bytes = Base64.decode(
            clean,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        String(bytes, Charsets.UTF_8)
    }.getOrDefault("")

    private fun stripHtml(html: String): String = html
        .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</p>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()

    private fun gmailSend(token: String, ownerEmail: String, args: JSONObject): String {
        val to = args.optString("to").trim()
        val subject = args.optString("subject").trim().ifBlank { "(sans objet)" }
        val body = args.optString("body")
        require(to.contains("@")) { "Destinataire invalide (to)." }
        if (!args.optBoolean("confirm", false)) {
            return "Envoi bloqué : affiche d’abord clairement à l’utilisateur le destinataire ($to), " +
                "l’objet (« $subject ») et le corps du message, demande-lui de confirmer, " +
                "puis rappelle l’outil avec \"confirm\": true."
        }
        require(ownerEmail.contains("@")) {
            "Adresse du compte Gmail inconnue : déconnectez puis reconnectez l’intégration."
        }
        val raw = buildRawMessage(ownerEmail, to, subject, body)
        val payload = JSONObject().put("raw", raw)
        postJson("$GMAIL_API/users/me/messages/send", token, payload)
        return "E-mail envoyé à $to — objet : $subject"
    }

    private fun buildRawMessage(from: String, to: String, subject: String, body: String): String {
        val session = Session.getInstance(Properties())
        val message = MimeMessage(session).apply {
            setFrom(InternetAddress(from))
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
            setSubject(subject, "UTF-8")
            setText(body, "UTF-8")
        }
        val out = ByteArrayOutputStream()
        message.writeTo(out)
        return Base64.encodeToString(
            out.toByteArray(),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }
}
