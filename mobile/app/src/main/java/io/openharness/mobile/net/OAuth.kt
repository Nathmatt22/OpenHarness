package io.openharness.mobile.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** OAuth failure with a message that can be shown to the user as-is. */
class OAuthException(message: String) : Exception(message)

data class OAuthTokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val scope: String,
    val tokenType: String
)

/** Decrypted OAuth secrets stored inside the integration's encrypted secret column. */
data class StoredOAuth(
    val clientSecret: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val scope: String,
    val tokenType: String
)

data class OAuthCallback(
    val code: String,
    val error: String,
    val errorDescription: String,
    val state: String
)

/**
 * Provider-agnostic OAuth 2.0 authorization-code + PKCE engine for native mobile
 * integrations. The browser is redirected to http://127.0.0.1:<port>/oauth2redirect
 * and a short-lived loopback server on the phone receives the code. No MCP server,
 * no terminal and no deep-link scheme tied to a build-time client ID.
 */
object OAuth {

    private val random = SecureRandom()
    private val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    /** URL-safe base64 without padding, implementation-independent (API 24 safe, testable on the JVM). */
    fun base64Url(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size * 4 + 2) / 3)
        var index = 0
        while (index < bytes.size) {
            val b0 = bytes[index].toInt() and 0xff
            val has1 = index + 1 < bytes.size
            val has2 = index + 2 < bytes.size
            val b1 = if (has1) bytes[index + 1].toInt() and 0xff else 0
            val b2 = if (has2) bytes[index + 2].toInt() and 0xff else 0
            out.append(alphabet[(b0 shr 2) and 0x3f])
            out.append(alphabet[((b0 shl 4) or (b1 shr 4)) and 0x3f])
            if (has1) out.append(alphabet[((b1 shl 2) or (b2 shr 6)) and 0x3f])
            if (has2) out.append(alphabet[b2 and 0x3f])
            index += 3
        }
        return out.toString()
    }

    fun newVerifier(): String {
        val bytes = ByteArray(48)
        random.nextBytes(bytes)
        return base64Url(bytes)
    }

    fun newState(): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        return base64Url(bytes)
    }

    fun challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return base64Url(digest)
    }

    fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    fun redirectUri(port: Int): String = "http://127.0.0.1:$port/oauth2redirect"

    fun buildAuthUrl(
        authorizeEndpoint: String,
        clientId: String,
        redirectUri: String,
        scopes: List<String>,
        state: String,
        codeChallenge: String,
        extra: Map<String, String> = emptyMap()
    ): String {
        val params = linkedMapOf(
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to scopes.joinToString(" "),
            "state" to state,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "access_type" to "offline",
            "prompt" to "consent"
        )
        extra.forEach { (key, value) -> if (value.isNotBlank()) params[key] = value }
        val separator = if (authorizeEndpoint.contains("?")) "&" else "?"
        return authorizeEndpoint + separator + params.entries.joinToString("&") {
            "${encode(it.key)}=${encode(it.value)}"
        }
    }

    fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val out = linkedMapOf<String, String>()
        raw.split("&").forEach { pair ->
            if (pair.isBlank()) return@forEach
            val key = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
            val value = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
            if (key.isNotBlank()) out[key] = value
        }
        return out
    }

    /** Parses the target of the loopback callback (`/oauth2redirect?code=…&state=…`). */
    fun parseCallback(target: String): OAuthCallback {
        val query = target.substringAfter('?', "").substringBefore('#')
        val params = parseQuery(query)
        return OAuthCallback(
            code = params["code"].orEmpty(),
            error = params["error"].orEmpty(),
            errorDescription = params["error_description"].orEmpty(),
            state = params["state"].orEmpty()
        )
    }

    fun isExpired(expiresAt: Long, accessToken: String, now: Long = System.currentTimeMillis()): Boolean =
        accessToken.isBlank() || (expiresAt > 0 && now >= expiresAt - 60_000L)

    fun describeOAuthError(error: String, description: String = ""): String {
        val base = when (error) {
            "access_denied" -> "Autorisation refusée par l’utilisateur."
            "invalid_client" -> "Client OAuth invalide : vérifiez le Client ID et le Client secret."
            "redirect_uri_mismatch" ->
                "Redirect URI refusé : créez un client OAuth Google de type « Application de bureau » (Desktop app)."
            "invalid_grant" -> "Autorisation expirée ou révoquée : reconnectez l’intégration."
            "invalid_scope", "invalid_request" -> "Autorisation demandée invalide ou refusée."
            "unauthorized_client" -> "Client OAuth non autorisé pour ce type de connexion."
            "server_error", "temporarily_unavailable" -> "Service Google temporairement indisponible : réessayez."
            else -> "Erreur d’autorisation OAuth : $error"
        }
        return if (description.isBlank()) base else "$base ($description)"
    }

    fun parseTokenResponse(body: String, now: Long = System.currentTimeMillis()): OAuthTokenResponse {
        val json = try {
            JSONObject(body)
        } catch (_: Throwable) {
            throw OAuthException("Réponse OAuth illisible.")
        }
        val error = json.optString("error")
        if (error.isNotBlank()) {
            throw OAuthException(describeOAuthError(error, json.optString("error_description")))
        }
        val access = json.optString("access_token")
        if (access.isBlank()) throw OAuthException("Jeton d’accès absent de la réponse OAuth.")
        val expiresIn = json.optLong("expires_in", 3600L).coerceAtLeast(0L)
        return OAuthTokenResponse(
            accessToken = access,
            refreshToken = json.optString("refresh_token"),
            expiresAt = now + expiresIn * 1000L,
            scope = json.optString("scope"),
            tokenType = json.optString("token_type").ifBlank { "Bearer" }
        )
    }

    fun encodeStoredOAuth(stored: StoredOAuth): String = JSONObject()
        .put("clientSecret", stored.clientSecret)
        .put("accessToken", stored.accessToken)
        .put("refreshToken", stored.refreshToken)
        .put("expiresAt", stored.expiresAt)
        .put("scope", stored.scope)
        .put("tokenType", stored.tokenType)
        .toString()

    fun parseStoredOAuth(raw: String): StoredOAuth {
        val json = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrElse { JSONObject() }
        return StoredOAuth(
            clientSecret = json.optString("clientSecret"),
            accessToken = json.optString("accessToken"),
            refreshToken = json.optString("refreshToken"),
            expiresAt = json.optLong("expiresAt", 0L),
            scope = json.optString("scope"),
            tokenType = json.optString("tokenType").ifBlank { "Bearer" }
        )
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val formType = "application/x-www-form-urlencoded".toMediaType()

    private fun postForm(endpoint: String, form: Map<String, String>): OAuthTokenResponse {
        val payload = form.entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
            .toRequestBody(formType)
        http.newCall(Request.Builder().url(endpoint).post(payload).build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val json = runCatching { JSONObject(text) }.getOrNull()
                val error = json?.optString("error").orEmpty()
                val description = json?.optString("error_description").orEmpty()
                if (error.isNotBlank()) throw OAuthException(describeOAuthError(error, description))
                throw OAuthException("Serveur OAuth : HTTP ${response.code} — ${text.take(200)}")
            }
            return parseTokenResponse(text)
        }
    }

    suspend fun exchangeCode(
        tokenEndpoint: String,
        clientId: String,
        clientSecret: String,
        code: String,
        redirectUri: String,
        codeVerifier: String
    ): OAuthTokenResponse = withContext(Dispatchers.IO) {
        val form = linkedMapOf(
            "client_id" to clientId,
            "code" to code,
            "code_verifier" to codeVerifier,
            "grant_type" to "authorization_code",
            "redirect_uri" to redirectUri
        )
        if (clientSecret.isNotBlank()) form["client_secret"] = clientSecret
        postForm(tokenEndpoint, form)
    }

    suspend fun refreshToken(
        tokenEndpoint: String,
        clientId: String,
        clientSecret: String,
        refreshToken: String
    ): OAuthTokenResponse = withContext(Dispatchers.IO) {
        val form = linkedMapOf(
            "client_id" to clientId,
            "refresh_token" to refreshToken,
            "grant_type" to "refresh_token"
        )
        if (clientSecret.isNotBlank()) form["client_secret"] = clientSecret
        postForm(tokenEndpoint, form)
    }

    /** Reads the signed-in account e-mail from the OpenID userinfo endpoint (best effort). */
    suspend fun fetchEmail(accessToken: String, endpoint: String): String = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(endpoint)
                .header("authorization", "Bearer $accessToken")
                .get()
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching ""
                JSONObject(response.body?.string().orEmpty()).optString("email")
            }
        }.getOrDefault("")
    }

    /** Best-effort token revocation when the user disconnects an integration. */
    suspend fun revoke(token: String, endpoint: String = "https://oauth2.googleapis.com/revoke"): Unit =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = "token=${encode(token)}".toRequestBody(formType)
                http.newCall(Request.Builder().url(endpoint).post(payload).build()).execute().close()
            }
        }
}

/**
 * One-shot HTTP server bound to 127.0.0.1 that receives the OAuth redirect from
 * the phone's browser and answers with a small "you can go back" page.
 */
class LoopbackServer private constructor(private val server: ServerSocket) {

    val port: Int get() = server.localPort

    fun close() {
        runCatching { server.close() }
    }

    suspend fun await(timeoutMs: Long, timeoutMessage: String): OAuthCallback = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutMs
        try {
            server.soTimeout = 1000
            while (System.currentTimeMillis() < deadline) {
                val socket = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Throwable) {
                    break
                }
                socket.use { client ->
                    client.soTimeout = 5000
                    val reader = client.getInputStream().bufferedReader(Charsets.UTF_8)
                    val requestLine = reader.readLine().orEmpty()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val target = requestLine.split(" ").getOrNull(1).orEmpty()
                    val callback = OAuth.parseCallback(target)
                    val finished = target.startsWith("/oauth2redirect") &&
                        (callback.code.isNotBlank() || callback.error.isNotBlank())
                    val ok = callback.error.isBlank() && callback.code.isNotBlank()
                    val html = if (ok) successPage() else errorPage()
                    val bytes = html.toByteArray(Charsets.UTF_8)
                    val output = client.getOutputStream()
                    output.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                    )
                    output.write(bytes)
                    output.flush()
                    if (finished) return@withContext callback
                }
            }
            throw OAuthException(timeoutMessage)
        } finally {
            close()
        }
    }

    private fun successPage(): String = """
        <!doctype html><html lang="fr"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>OpenHarness</title>
        <style>body{font-family:system-ui,sans-serif;background:#111;color:#eee;display:flex;
        align-items:center;justify-content:center;min-height:100vh;margin:0;text-align:center;padding:24px}
        .card{max-width:420px}h1{font-size:22px;margin:0 0 12px}p{color:#bbb;line-height:1.5}</style></head>
        <body><div class="card"><h1>✓ Connexion autorisée</h1>
        <p>Vous pouvez revenir dans OpenHarness. Cette page peut être fermée.</p></div></body></html>
    """.trimIndent()

    private fun errorPage(): String = """
        <!doctype html><html lang="fr"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>OpenHarness</title>
        <style>body{font-family:system-ui,sans-serif;background:#111;color:#eee;display:flex;
        align-items:center;justify-content:center;min-height:100vh;margin:0;text-align:center;padding:24px}
        .card{max-width:420px}h1{font-size:22px;margin:0 0 12px}p{color:#bbb;line-height:1.5}</style></head>
        <body><div class="card"><h1>Autorisation refusée</h1>
        <p>Revenez dans OpenHarness pour voir le détail et réessayer.</p></div></body></html>
    """.trimIndent()

    companion object {
        fun start(): LoopbackServer = LoopbackServer(
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        )
    }
}
