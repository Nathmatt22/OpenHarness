package io.openharness.mobile.net

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/** What the device we drive says about its conversation. */
data class PeerSnapshot(
    val agent: String = "",
    val connection: String = "",
    val model: String = "",
    val auto: Boolean = false,
    val busy: Boolean = false,
    val streaming: String = "",
    val conversationId: String = "",
    val conversations: List<RemoteConversation> = emptyList(),
    val messages: List<RemoteMessage> = emptyList(),
    val error: String = ""
) {
    companion object {
        fun from(json: JSONObject): PeerSnapshot {
            fun list(key: String): JSONArray = json.optJSONArray(key) ?: JSONArray()
            val conversations = list("conversations")
            val messages = list("messages")
            return PeerSnapshot(
                agent = json.optString("agent"),
                connection = json.optString("connection"),
                model = json.optString("model"),
                auto = json.optBoolean("auto"),
                busy = json.optBoolean("busy"),
                streaming = json.optString("streaming"),
                conversationId = json.optString("conversationId"),
                conversations = (0 until conversations.length()).mapNotNull { index ->
                    conversations.optJSONObject(index)?.let {
                        RemoteConversation(it.optString("id"), it.optString("title"))
                    }
                },
                messages = (0 until messages.length()).mapNotNull { index ->
                    messages.optJSONObject(index)?.let {
                        RemoteMessage(it.optString("role"), it.optString("content"))
                    }
                },
                error = json.optString("error")
            )
        }
    }
}

/**
 * The client half of the remote mode: this device drives the conversation
 * running on another phone, from inside the app.
 *
 * It speaks the exact `/api/` endpoints [RemoteServer] exposes, over a plain
 * socket. Using a socket rather than OkHttp keeps the pairing usable on
 * Android 7 and sidesteps the platform's cleartext-HTTP policy, which would
 * otherwise block `http://192.168.x.x` — the whole reason a browser was needed
 * before. The pairing code travels in `x-remote-code`; nothing else does.
 */
class RemoteClient(val host: String, val port: Int, val code: String) {

    @Throws(
        java.io.IOException::class,
        IllegalStateException::class,
        org.json.JSONException::class
    )
    fun state(): PeerSnapshot = PeerSnapshot.from(call("/api/state"))

    @Throws(java.io.IOException::class, IllegalStateException::class, org.json.JSONException::class)
    fun send(message: String): PeerSnapshot =
        result(call("/api/send", JSONObject().put("message", message).toString()))

    fun stop(): PeerSnapshot = result(call("/api/stop", "{}"))

    fun newChat(): PeerSnapshot = result(call("/api/new", "{}"))

    fun open(id: String): PeerSnapshot =
        result(call("/api/open", JSONObject().put("id", id).toString()))

    /** Mutating endpoints answer `{ok, error, state}`. */
    private fun result(json: JSONObject): PeerSnapshot {
        val snapshot = PeerSnapshot.from(json.optJSONObject("state") ?: json)
        val error = json.optString("error")
        return if (error.isBlank()) snapshot else snapshot.copy(error = error)
    }

    fun call(path: String, body: String? = null): JSONObject {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), TIMEOUT_MS)
            socket.soTimeout = TIMEOUT_MS
            val payload = (body ?: "").toByteArray(Charsets.UTF_8)
            val head = buildString {
                append(if (body == null) "GET" else "POST").append(' ').append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append(':').append(port).append("\r\n")
                append("x-remote-code: ").append(code).append("\r\n")
                append("Accept: application/json\r\n")
                if (body != null) {
                    append("Content-Type: application/json; charset=utf-8\r\n")
                    append("Content-Length: ").append(payload.size).append("\r\n")
                }
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.UTF_8)
            val out = socket.getOutputStream()
            out.write(head)
            if (payload.isNotEmpty()) out.write(payload)
            out.flush()

            val raw = readAll(socket.getInputStream())
            val split = headerEnd(raw)
            if (split < 0) throw IllegalStateException("Réponse illisible.")
            val headPart = String(raw, 0, split, Charsets.ISO_8859_1)
            val status = headPart.substringBefore("\r\n").split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            var body = raw.copyOfRange(split + 4, raw.size)
            if (headPart.lowercase().contains("transfer-encoding: chunked")) body = dechunk(body)
            val text = String(body, Charsets.UTF_8)
            if (status !in 200..299) {
                val reason = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw IllegalStateException(reason?.takeIf { it.isNotBlank() } ?: "HTTP $status")
            }
            return JSONObject(text)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun readAll(input: InputStream): ByteArray {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        while (buffer.size() < MAX_RESPONSE) {
            val read = input.read(chunk)
            if (read < 0) break
            buffer.write(chunk, 0, read)
        }
        return buffer.toByteArray()
    }

    private fun headerEnd(raw: ByteArray): Int {
        for (i in 0 until raw.size - 3) {
            if (raw[i] == 13.toByte() && raw[i + 1] == 10.toByte() && raw[i + 2] == 13.toByte() && raw[i + 3] == 10.toByte()) return i
        }
        return -1
    }

    companion object {
        private const val TIMEOUT_MS = 6_000
        private const val MAX_RESPONSE = 4 * 1024 * 1024

        /** Our server answers with Content-Length, but a proxy may re-chunk. Sizes are bytes. */
        fun dechunk(raw: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            var index = 0
            while (index < raw.size) {
                var lineEnd = index
                while (lineEnd + 1 < raw.size && !(raw[lineEnd] == 13.toByte() && raw[lineEnd + 1] == 10.toByte())) lineEnd += 1
                if (lineEnd + 1 >= raw.size) break
                val size = String(raw, index, lineEnd - index, Charsets.ISO_8859_1).substringBefore(';').trim().toIntOrNull(16) ?: break
                if (size <= 0) break
                val start = lineEnd + 2
                if (start + size > raw.size) break
                out.write(raw, start, size)
                index = start + size + 2
            }
            return out.toByteArray()
        }

        /** "192.168.1.24", "192.168.1.24:8787" and full URLs all work. */
        fun parseTarget(raw: String): Pair<String, Int>? {
            var text = raw.trim()
            if (text.isEmpty()) return null
            for (prefix in listOf("http://", "https://")) {
                if (text.startsWith(prefix, ignoreCase = true)) text = text.substring(prefix.length)
            }
            text = text.substringBefore('/').substringBefore('?').trim()
            if (text.isEmpty()) return null
            val colon = text.lastIndexOf(':')
            if (colon > 0) {
                val port = text.substring(colon + 1).trim().toIntOrNull() ?: return null
                if (port !in 1..65535) return null
                val host = text.substring(0, colon).trim()
                return if (host.isEmpty()) null else host to port
            }
            return text to RemoteServer.DEFAULT_PORT
        }
    }
}
