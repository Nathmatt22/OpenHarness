package io.openharness.mobile.net

import io.openharness.mobile.data.Integration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeIntegrationsTest {

    @Test
    fun pkceMatchesRfc7636Example() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", OAuth.challenge(verifier))
    }

    @Test
    fun base64UrlHasNoPaddingAndIsUrlSafe() {
        val encoded = OAuth.base64Url(byteArrayOf(-1, -1, -1))
        assertEquals("____", encoded)
        assertFalse(encoded.contains('='))
        assertFalse(encoded.contains('+'))
        assertFalse(encoded.contains('/'))
    }

    @Test
    fun authUrlCarriesPkceStateAndScopes() {
        val url = OAuth.buildAuthUrl(
            "https://accounts.google.com/o/oauth2/v2/auth",
            "123-abc.apps.googleusercontent.com",
            "http://127.0.0.1:4567/oauth2redirect",
            listOf("openid", "email", "https://www.googleapis.com/auth/gmail.readonly"),
            "state-1",
            "challenge-1"
        )
        assertTrue(url.startsWith("https://accounts.google.com/o/oauth2/v2/auth?"))
        assertTrue(url.contains("client_id=123-abc.apps.googleusercontent.com"))
        assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A4567%2Foauth2redirect"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("code_challenge=challenge-1"))
        assertTrue(url.contains("state=state-1"))
        assertTrue(url.contains("scope=openid%20email%20https%3A%2F%2Fwww.googleapis.com%2Fauth%2Fgmail.readonly"))
        assertTrue(url.contains("access_type=offline"))
    }

    @Test
    fun callbackParsingDecodesCodeStateAndErrorDescription() {
        val ok = OAuth.parseCallback("/oauth2redirect?code=4%2F0AbC&state=xyz&scope=openid+email")
        assertEquals("4/0AbC", ok.code)
        assertEquals("xyz", ok.state)
        assertTrue(ok.error.isBlank())

        val denied = OAuth.parseCallback("/oauth2redirect?error=access_denied&error_description=User+denied")
        assertEquals("access_denied", denied.error)
        assertEquals("User denied", denied.errorDescription)
        assertTrue(denied.code.isBlank())
    }

    @Test
    fun tokenResponseParsesExpiryAndRefreshToken() {
        val tokens = OAuth.parseTokenResponse(
            """{"access_token":"ya29.a","expires_in":3600,"refresh_token":"1//r","scope":"openid email","token_type":"Bearer"}""",
            now = 1_000_000L
        )
        assertEquals("ya29.a", tokens.accessToken)
        assertEquals("1//r", tokens.refreshToken)
        assertEquals(1_000_000L + 3_600_000L, tokens.expiresAt)
        assertFalse(OAuth.isExpired(tokens.expiresAt, tokens.accessToken, now = 1_000_000L))
        assertTrue(OAuth.isExpired(tokens.expiresAt, tokens.accessToken, now = 4_550_000L))
    }

    @Test
    fun tokenErrorIsTurnedIntoClearMessage() {
        val error = runCatching {
            OAuth.parseTokenResponse("""{"error":"invalid_grant","error_description":"Bad Request"}""")
        }.exceptionOrNull()
        assertTrue(error is OAuthException)
        assertTrue(error!!.message!!.contains("reconnectez"))
    }

    @Test
    fun storedOAuthRoundTrips() {
        val stored = StoredOAuth("secret", "access", "refresh", 12345L, "scope", "Bearer")
        assertEquals(stored, OAuth.parseStoredOAuth(OAuth.encodeStoredOAuth(stored)))
        assertEquals("", OAuth.parseStoredOAuth("").accessToken)
    }

    @Test
    fun calendarEventsAreFormattedForTheAgent() {
        val body = JSONObject(
            """{"items":[
                {"id":"evt1","summary":"Dentiste","location":"Cabinet","htmlLink":"https://calendar.google.com/event?eid=1",
                 "start":{"dateTime":"2026-01-15T14:00:00+01:00"},"end":{"dateTime":"2026-01-15T15:00:00+01:00"}},
                {"id":"evt2","start":{"date":"2026-01-20"},"end":{"date":"2026-01-21"}}
            ]}"""
        )
        val text = NativeIntegrations.formatCalendarEvents(body)
        assertTrue(text.contains("Dentiste"))
        assertTrue(text.contains("2026-01-15T14:00:00+01:00"))
        assertTrue(text.contains("Cabinet"))
        assertTrue(text.contains("id:evt1"))
        assertTrue(text.contains("(sans titre)"))
        assertEquals("Aucun événement sur cette période.", NativeIntegrations.formatCalendarEvents(JSONObject("{}")))
        assertEquals(
            "Aucun événement ne correspond à « cinéma ».",
            NativeIntegrations.formatCalendarEvents(JSONObject("{}"), "cinéma")
        )
    }

    @Test
    fun catalogueExposesGoogleCalendarAndGmailTools() {
        val calendar = Integration("1", "Google Agenda", Integrations.GOOGLE_CALENDAR, "{}", true, "")
        val gmail = Integration("2", "Gmail Google", Integrations.GOOGLE_GMAIL, "{}", true, "")
        val tools = kotlinx.coroutines.runBlocking {
            Integrations.catalogue(listOf(IntegrationTarget(calendar), IntegrationTarget(gmail)))
        }
        val calendarTools = tools.filter { it.slug == "google_agenda" }.map { it.name }
        assertEquals(listOf("list_events", "search_events", "create_event"), calendarTools)
        val gmailTools = tools.filter { it.slug == "gmail_google" }.map { it.name }
        assertEquals(listOf("inbox", "search", "read", "send"), gmailTools)
    }

    @Test
    fun loopbackServerReceivesTheAuthorizationRedirect() {
        runBlocking {
            val server = LoopbackServer.start()
            val pending = async(Dispatchers.IO) {
                server.await(5_000L, "timeout")
            }
            delay(150)
            val connection = java.net.URL(
                "http://127.0.0.1:${server.port}/oauth2redirect?code=4%2Fabc&state=state-42"
            ).openConnection() as java.net.HttpURLConnection
            val status = connection.responseCode
            connection.inputStream.bufferedReader().use { it.readText() }
            val callback = pending.await()
            assertEquals(200, status)
            assertEquals("4/abc", callback.code)
            assertEquals("state-42", callback.state)
            assertTrue(callback.error.isBlank())
        }
    }

    @Test
    fun sendToolRefusesWithoutExplicitConfirmation() {
        val target = IntegrationTarget(
            Integration("1", "Gmail", Integrations.GOOGLE_GMAIL, """{"clientId":"id","email":"me@gmail.com"}""", true, ""),
            OAuth.encodeStoredOAuth(StoredOAuth("secret", "token", "refresh", Long.MAX_VALUE, "", "Bearer"))
        )
        // The confirmation guard runs before any network call.
        val result = kotlinx.coroutines.runBlocking {
            NativeIntegrations.call(target, "send", JSONObject().put("to", "ami@example.com").put("subject", "Test").put("body", "Salut"))
        }
        assertTrue(result.contains("Envoi bloqué"))
        assertTrue(result.contains("ami@example.com"))
        assertTrue(result.contains("confirm"))
    }
}
