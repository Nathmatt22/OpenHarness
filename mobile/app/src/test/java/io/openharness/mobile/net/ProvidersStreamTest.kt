package io.openharness.mobile.net

import com.sun.net.httpserver.HttpServer
import io.openharness.mobile.data.ProviderInput
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetSocketAddress

/** JVM tests for SSE delivery: no dropped, duplicated or reordered tokens. */
class ProvidersStreamTest {

    private fun withSseServer(
        lines: List<String>,
        blankBetweenEvents: Boolean = true,
        block: (baseUrl: String) -> Unit
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { out ->
                for (line in lines) {
                    out.write((line + "\n").toByteArray(Charsets.UTF_8))
                    if (blankBetweenEvents) out.write("\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    private fun openAiChunk(text: String, finish: String? = null): String {
        val delta = JSONObject().put("content", text)
        val choice = JSONObject().put("delta", delta)
        if (finish != null) choice.put("finish_reason", finish) else choice.put("finish_reason", JSONObject.NULL)
        val payload = JSONObject().put("choices", JSONArray().put(choice))
        return "data: $payload"
    }

    @Test
    fun slowConsumerReceivesEveryChunkInOrder() {
        // More chunks than the old callbackFlow buffer (64): trySend would drop
        // tokens and cut words in the HTML/CSS answer.
        val chunks = (1..300).map { "t$it;" }
        val lines = chunks.map { openAiChunk(it) } + listOf("data: [DONE]")
        withSseServer(lines) { baseUrl ->
            val provider = ProviderInput(type = "custom", baseUrl = baseUrl, apiKey = "", model = "test-model")
            val received = StringBuilder()
            runBlocking {
                Providers.stream(
                    provider,
                    listOf(WireMessage("user", "Code un portfolio de dev moderne")),
                    maxTokens = 1024
                ).collect { delta ->
                    // Simulate a busy UI thread parsing Markdown on each token.
                    Thread.sleep(1)
                    received.append(delta)
                }
            }
            assertEquals(chunks.joinToString(""), received.toString())
        }
    }

    @Test
    fun missingBlankSeparatorStillEmitsEachJsonEvent() {
        val html = listOf("<!DOCTYPE html>\n", "<html lang=\"fr\">\n", "<style>body{color:#fff}</style>\n", "</html>")
        val lines = html.map { openAiChunk(it) } + listOf("data: [DONE]")
        withSseServer(lines, blankBetweenEvents = false) { baseUrl ->
            val provider = ProviderInput(type = "custom", baseUrl = baseUrl, apiKey = "", model = "test-model")
            val received = StringBuilder()
            runBlocking {
                Providers.stream(provider, listOf(WireMessage("user", "prompt")), maxTokens = 1024)
                    .collect { received.append(it) }
            }
            assertEquals(html.joinToString(""), received.toString())
        }
    }

    @Test
    fun finishReasonIsReportedForContinuation() {
        val lines = listOf(openAiChunk("cut text", finish = "length"), "data: [DONE]")
        withSseServer(lines) { baseUrl ->
            val provider = ProviderInput(type = "custom", baseUrl = baseUrl, apiKey = "", model = "test-model")
            var finish = ""
            runBlocking {
                Providers.stream(
                    provider,
                    listOf(WireMessage("user", "prompt")),
                    maxTokens = 1024,
                    onFinish = { finish = it }
                ).collect { }
            }
            assertEquals("length", finish)
        }
    }
}
