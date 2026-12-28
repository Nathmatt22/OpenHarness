package io.openharness.mobile.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Point-in-time view of the conversation the remote client drives. */
data class RemoteSnapshot(
    val agent: String = "",
    val connection: String = "",
    val model: String = "",
    val autoModel: Boolean = false,
    val busy: Boolean = false,
    val streaming: String = "",
    val conversationId: String = "",
    val conversations: List<RemoteConversation> = emptyList(),
    val messages: List<RemoteMessage> = emptyList(),
    val error: String = ""
)

data class RemoteConversation(val id: String, val title: String)

data class RemoteMessage(val role: String, val content: String)

/**
 * Tiny LAN web server so another device (laptop, tablet, second phone) can
 * drive the conversation running on the phone. It is deliberately dependency
 * free — a plain [ServerSocket] speaking just enough HTTP/1.1 — so it works on
 * Android 7 without pulling a server framework into the APK.
 *
 * Every API call must carry the 6-digit pairing code shown in the app; the
 * phone stays the only place secrets live, the browser never sees an API key.
 */
class RemoteServer(
    private val port: Int,
    private val code: String,
    private val lang: String,
    private val snapshot: () -> RemoteSnapshot,
    private val onSend: (String) -> String?,
    private val onStop: () -> Unit,
    private val onNew: () -> String?,
    private val onOpen: (String) -> String?,
    private val onTouch: (clients: Int, turns: Int, activity: String) -> Unit
) {

    private var server: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private val seen = ConcurrentHashMap<String, Long>()
    private val turnCount = AtomicInteger(0)

    /** Binds the port and starts accepting. Returns null on success, a message otherwise. */
    fun start(scope: CoroutineScope): String? {
        if (server != null) return null
        this.scope = scope
        return try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(port))
            server = socket
            scope.launch(Dispatchers.IO) { acceptLoop(socket) }
            null
        } catch (e: Throwable) {
            server = null
            e.message ?: "Impossible d’ouvrir le port $port."
        }
    }

    fun stop() {
        val socket = server
        server = null
        try {
            socket?.close()
        } catch (_: Throwable) {
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: Throwable) {
                break
            }
            val host = client.inetAddress?.hostAddress ?: "client"
            scope?.launch(Dispatchers.IO) { handle(client, host) }
        }
    }

    private fun handle(client: Socket, host: String) {
        try {
            client.soTimeout = 20_000
            val request = readRequest(client.getInputStream()) ?: return
            val out = client.getOutputStream()
            route(request, out, host)
            out.flush()
        } catch (_: Throwable) {
            // A dropped client must never take the server down.
        } finally {
            try {
                client.close()
            } catch (_: Throwable) {
            }
        }
    }

    // ── routing ─────────────────────────────────────────────────────────────
    private fun route(request: HttpRequest, out: OutputStream, host: String) {
        when {
            request.method == "GET" && (request.path == "/" || request.path == "/index.html") -> {
                respond(out, 200, "text/html; charset=utf-8", page().toByteArray(Charsets.UTF_8))
            }
            request.method == "GET" && request.path == "/favicon.ico" -> {
                respond(out, 204, "text/plain; charset=utf-8", ByteArray(0))
            }
            request.path.startsWith("/api/") -> api(request, out, host)
            else -> json(out, 404, JSONObject().put("ok", false).put("error", "Not found"))
        }
    }

    private fun api(request: HttpRequest, out: OutputStream, host: String) {
        if (!authorized(request)) {
            Thread.sleep(250)
            json(
                out, 401,
                JSONObject().put("ok", false).put("error", labels["badCode"] ?: "Code incorrect")
            )
            return
        }
        seen[host] = System.currentTimeMillis()
        prune()
        val body = if (request.body.isBlank()) {
            JSONObject()
        } else {
            runCatching { JSONObject(request.body) }.getOrNull() ?: JSONObject()
        }

        when (request.path) {
            "/api/state" -> {
                touch(host, labels["activityState"] ?: "consultation")
                json(out, 200, stateJson())
            }
            "/api/send" -> {
                val message = body.optString("message").trim()
                val error = when {
                    message.isEmpty() -> labels["emptyMessage"]
                    message.length > MAX_MESSAGE -> labels["tooLong"]
                    else -> onSend(message)
                }
                if (error == null) turnCount.incrementAndGet()
                touch(host, labels["activitySend"] ?: "message envoyé")
                json(
                    out, 200,
                    JSONObject().put("ok", error == null).put("error", error ?: "").put("state", stateJson())
                )
            }
            "/api/stop" -> {
                onStop()
                touch(host, labels["activityStop"] ?: "génération arrêtée")
                json(out, 200, JSONObject().put("ok", true).put("state", stateJson()))
            }
            "/api/new" -> {
                val error = onNew()
                touch(host, labels["activityNew"] ?: "nouvelle conversation")
                json(
                    out, 200,
                    JSONObject().put("ok", error == null).put("error", error ?: "").put("state", stateJson())
                )
            }
            "/api/open" -> {
                val error = onOpen(body.optString("id"))
                touch(host, labels["activityOpen"] ?: "conversation ouverte")
                json(
                    out, 200,
                    JSONObject().put("ok", error == null).put("error", error ?: "").put("state", stateJson())
                )
            }
            else -> json(out, 404, JSONObject().put("ok", false).put("error", "Not found"))
        }
    }

    private fun stateJson(): JSONObject {
        val snap = snapshot()
        val conversations = JSONArray()
        snap.conversations.forEach { conversations.put(JSONObject().put("id", it.id).put("title", it.title)) }
        val messages = JSONArray()
        snap.messages.forEach { messages.put(JSONObject().put("role", it.role).put("content", it.content)) }
        return JSONObject()
            .put("ok", true)
            .put("agent", snap.agent)
            .put("connection", snap.connection)
            .put("model", snap.model)
            .put("auto", snap.autoModel)
            .put("busy", snap.busy)
            .put("streaming", snap.streaming)
            .put("conversationId", snap.conversationId)
            .put("conversations", conversations)
            .put("messages", messages)
            .put("error", snap.error)
            .put("clients", clientCount())
            .put("turns", turnCount.get())
            .put("lang", lang)
    }

    private fun touch(host: String, activity: String) {
        onTouch(clientCount(), turnCount.get(), "$host · $activity")
    }

    private fun clientCount(): Int = seen.size

    private fun prune() {
        val cutoff = System.currentTimeMillis() - CLIENT_TTL_MS
        seen.entries.removeAll { it.value < cutoff }
    }

    private fun authorized(request: HttpRequest): Boolean {
        val fromQuery = request.query["token"]
        val fromHeader = request.headers["x-remote-code"]
        return constantTimeEquals(fromQuery ?: fromHeader ?: "", code)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (index in a.indices) diff = diff or (a[index].code xor b[index].code)
        return diff == 0
    }

    // ── HTTP plumbing ───────────────────────────────────────────────────────
    private data class HttpRequest(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: String
    )

    private fun readRequest(input: InputStream): HttpRequest? {
        val head = readHead(input) ?: return null
        val lines = head.split("\r\n").filter { it.isNotEmpty() }
        val first = lines.firstOrNull()?.split(" ") ?: return null
        if (first.size < 2) return null
        val method = first[0].uppercase()
        val target = first[1]
        val mark = target.indexOf('?')
        val path = if (mark >= 0) target.substring(0, mark) else target
        val query = if (mark >= 0) parseQuery(target.substring(mark + 1)) else emptyMap()
        val headers = lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) null else line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
        }.toMap()
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (length in 1..MAX_BODY) String(readExactly(input, length), Charsets.UTF_8) else ""
        return HttpRequest(method, path, query, headers, body)
    }

    private fun readHead(input: InputStream): String? {
        val buffer = ByteArrayOutputStream()
        var tail = 0
        while (buffer.size() < MAX_HEAD) {
            val byte = input.read()
            if (byte < 0) return null
            buffer.write(byte)
            tail = (tail shl 8) or (byte and 0xFF)
            if (tail == 0x0D0A0D0A) return buffer.toString("UTF-8")
        }
        return null
    }

    private fun readExactly(input: InputStream, length: Int): ByteArray {
        val data = ByteArray(length)
        var read = 0
        while (read < length) {
            val count = input.read(data, read, length - read)
            if (count < 0) break
            read += count
        }
        return if (read == length) data else data.copyOf(read)
    }

    private fun parseQuery(raw: String): Map<String, String> = raw.split("&").mapNotNull { pair ->
        val eq = pair.indexOf('=')
        if (eq <= 0) return@mapNotNull null
        val key = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
        val value = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
        key to value
    }.toMap()

    private fun json(out: OutputStream, status: Int, body: JSONObject) =
        respond(out, status, "application/json; charset=utf-8", body.toString().toByteArray(Charsets.UTF_8))

    private fun respond(out: OutputStream, status: Int, type: String, body: ByteArray) {
        val head = "HTTP/1.1 $status ${reason(status)}\r\n" +
            "Content-Type: $type\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Referrer-Policy: no-referrer\r\n" +
            "X-Content-Type-Options: nosniff\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(body)
        out.flush()
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        204 -> "No Content"
        401 -> "Unauthorized"
        404 -> "Not Found"
        else -> "OK"
    }

    private fun labelsJson(): String {
        val json = JSONObject()
        labels.forEach { (key, value) -> json.put(key, value) }
        return json.toString()
    }

    private fun page(): String {
        var html = TEMPLATE.replace("__LANG__", if (lang == "fr") "fr" else "en")
        labels.forEach { (key, value) ->
            html = html.replace("__${key.uppercase()}__", escapeHtml(value))
        }
        return html.replace("__LABELS__", labelsJson())
    }

    private fun escapeHtml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    companion object {
        const val DEFAULT_PORT = 8787
        private const val MAX_BODY = 64 * 1024
        private const val MAX_HEAD = 16 * 1024
        private const val MAX_MESSAGE = 8_000
        private const val CLIENT_TTL_MS = 120_000L

        /** Every non-loopback IPv4 address the phone answers on. */
        fun localUrls(port: Int): List<String> {
            val urls = mutableListOf<String>()
            try {
                for (iface in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (address in Collections.list(iface.inetAddresses)) {
                        if (address is Inet4Address && !address.isLoopbackAddress && address.isSiteLocalAddress) {
                            urls.add("http://${address.hostAddress}:$port")
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            return urls.distinct()
        }
    }

    private val FRENCH = mapOf(
        "pairTitle" to "Appairer cet appareil",
        "pairText" to "Saisissez le code à 6 chiffres affiché sur le téléphone : « Mode distant ».",
        "connect" to "Se connecter",
        "placeholder" to "Message…",
        "connecting" to "Connexion au téléphone…",
        "empty" to "Aucun message. Écrivez le premier.",
        "you" to "Vous",
        "assistant" to "Agent",
        "auto" to "Automatique",
        "badCode" to "Code incorrect.",
        "offline" to "Téléphone injoignable — vérifiez le même Wi-Fi.",
        "failed" to "Échec.",
        "none" to "Conversations",
        "newChat" to "Nouvelle conversation",
        "stop" to "Arrêter",
        "tooLong" to "Message trop long (8000 caractères maximum).",
        "emptyMessage" to "Message vide.",
        "activityState" to "consulte la conversation",
        "activitySend" to "message envoyé",
        "activityStop" to "génération arrêtée",
        "activityNew" to "nouvelle conversation",
        "activityOpen" to "conversation ouverte"
    )

    private val ENGLISH = mapOf(
        "pairTitle" to "Pair this device",
        "pairText" to "Enter the 6-digit code shown on the phone under “Remote mode”.",
        "connect" to "Connect",
        "placeholder" to "Message…",
        "connecting" to "Connecting to the phone…",
        "empty" to "No messages yet. Send the first one.",
        "you" to "You",
        "assistant" to "Agent",
        "auto" to "Automatic",
        "badCode" to "Wrong code.",
        "offline" to "Phone unreachable — same Wi-Fi network?",
        "failed" to "Failed.",
        "none" to "Conversations",
        "newChat" to "New conversation",
        "stop" to "Stop",
        "tooLong" to "Message too long (8000 characters max).",
        "emptyMessage" to "Empty message.",
        "activityState" to "reading the conversation",
        "activitySend" to "message sent",
        "activityStop" to "generation stopped",
        "activityNew" to "new conversation",
        "activityOpen" to "conversation opened"
    )

    private val TEMPLATE = """
<!doctype html>
<html lang="__LANG__">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="theme-color" content="#0e0f13">
<title>OpenHarness</title>
<style>
:root{color-scheme:dark}
*{box-sizing:border-box}
html,body{height:100%}
body{margin:0;background:#0e0f13;color:#e8eaf0;font:15px/1.45 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;display:flex;flex-direction:column;height:100vh;height:100dvh}
header{display:flex;align-items:center;gap:10px;padding:12px 14px;background:#171a21;border-bottom:1px solid #2b303b}
.logo{width:34px;height:34px;flex:none;display:block}
.who{min-width:0}
.who b{display:block;font-size:18px;font-weight:400;font-family:"Iowan Old Style","Palatino Linotype",Palatino,Georgia,serif}
.who b i{font-weight:400;background:linear-gradient(102deg,#9A8BFF,#FF8298);-webkit-background-clip:text;background-clip:text;color:transparent}
.who small{display:block;font-size:11px;color:#6f7688;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:52vw}
.grow{flex:1}
button{font:inherit;border:0;border-radius:10px;padding:9px 12px;background:#20242e;color:#e8eaf0;cursor:pointer}
button:disabled{opacity:.45}
button.primary{background:#8b7bf7;color:#fff;font-weight:600}
button.danger{background:#3a2226;color:#ef6a6a}
.bar{display:flex;gap:8px;padding:8px 14px;background:#12141a;border-bottom:1px solid #2b303b;align-items:center}
select{flex:1;min-width:0;background:#20242e;color:#e8eaf0;border:1px solid #2b303b;border-radius:9px;padding:8px;font:inherit;font-size:12.5px}
.mode{font-size:11px;color:#6f7688;white-space:nowrap}
main{flex:1;overflow-y:auto;padding:14px;display:flex;flex-direction:column;gap:12px}
.msg{max-width:88%;border-radius:14px;padding:10px 12px;white-space:pre-wrap;overflow-wrap:anywhere;font-size:14px;line-height:1.5}
.me{align-self:flex-end;background:#8b7bf7;color:#fff;border-bottom-right-radius:5px}
.bot{align-self:flex-start;background:#171a21;border:1px solid #232833;border-bottom-left-radius:5px}
.role{font-size:10.5px;color:#8d94a6;margin-bottom:3px;letter-spacing:.03em;text-transform:uppercase}
.me .role{color:#e8e2ff}
form.composer{display:flex;gap:8px;padding:10px 12px 14px;background:#171a21;border-top:1px solid #2b303b;align-items:flex-end}
textarea{flex:1;resize:none;max-height:140px;background:#20242e;border:1px solid #2b303b;border-radius:12px;color:#e8eaf0;padding:11px 12px;font:inherit;font-size:15px;outline:none}
textarea:focus{border-color:#8b7bf7}
#gate{position:fixed;inset:0;background:#0e0f13;display:flex;align-items:center;justify-content:center;padding:24px;z-index:10}
#gate .card{width:100%;max-width:360px;background:#171a21;border:1px solid #2b303b;border-radius:18px;padding:22px}
#gate h1{margin:0 0 6px;font-size:19px}
#gate p{margin:0 0 14px;color:#a8aebd;font-size:13px}
#gate input{width:100%;background:#20242e;border:1px solid #2b303b;border-radius:12px;color:#e8eaf0;padding:14px;font-size:22px;letter-spacing:.35em;text-align:center;outline:none}
#gate button{width:100%;margin-top:12px;padding:13px}
.err{color:#ef6a6a;font-size:12.5px;min-height:18px;margin:10px 0 0}
.hidden{display:none!important}
#toast{position:fixed;left:50%;bottom:84px;transform:translateX(-50%);background:#3a2226;color:#efc9c9;padding:9px 14px;border-radius:10px;font-size:12.5px;opacity:0;transition:opacity .2s;pointer-events:none}
#toast.show{opacity:1}
.empty{color:#6f7688;text-align:center;margin:auto;font-size:13px;padding:20px}
</style>
</head>
<body>
<header>
  <div class="logo"><svg viewBox="0 0 512 512" width="34" height="34" aria-hidden="true"><defs><linearGradient id="ohTile" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#F6F3FF"/><stop offset="1" stop-color="#E6EBFF"/></linearGradient><linearGradient id="ohArch" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#5A4BDB"/><stop offset="1" stop-color="#E45873"/></linearGradient></defs><rect width="512" height="512" rx="116" fill="url(#ohTile)"/><path d="M180 112V400M332 112V400" fill="none" stroke="#FFFFFF" stroke-width="56" stroke-linecap="round"/><path d="M180 288Q256 196 332 288" fill="none" stroke="url(#ohArch)" stroke-width="48" stroke-linecap="round"/></svg></div>
  <div class="who"><b>Open<i>Harness</i></b><small id="sub">__CONNECTING__</small></div>
  <div class="grow"></div>
  <button id="stop" class="danger hidden" title="__STOP__">&#9632;</button>
  <button id="new" title="__NEWCHAT__">&#43;</button>
</header>
<div class="bar">
  <select id="conv" aria-label="__NONE__"></select>
  <span class="mode" id="mode"></span>
</div>
<main id="feed"><div class="empty">__EMPTY__</div></main>
<form class="composer" id="composer">
  <textarea id="input" rows="1" placeholder="__PLACEHOLDER__"></textarea>
  <button class="primary" id="send" type="submit">&#10148;</button>
</form>
<div id="gate">
  <form class="card" id="gateForm">
    <h1>__PAIRTITLE__</h1>
    <p>__PAIRTEXT__</p>
    <input id="code" inputmode="numeric" autocomplete="one-time-code" maxlength="6" placeholder="000000">
    <button class="primary" type="submit">__CONNECT__</button>
    <p class="err" id="gateErr"></p>
  </form>
</div>
<div id="toast"></div>
<script>
var L = __LABELS__;
var KEY = 'oh.remote.code';
var code = localStorage.getItem(KEY) || '';
var gate = document.getElementById('gate');
var gateErr = document.getElementById('gateErr');
var feed = document.getElementById('feed');
var input = document.getElementById('input');
var sendBtn = document.getElementById('send');
var stopBtn = document.getElementById('stop');
var convSel = document.getElementById('conv');
var sub = document.getElementById('sub');
var modeEl = document.getElementById('mode');
var toastEl = document.getElementById('toast');
var toastTimer = null;
var pollTimer = null;
var lastKey = '';
var busy = false;

function toast(text) {
  toastEl.textContent = text || L.failed;
  toastEl.className = 'show';
  clearTimeout(toastTimer);
  toastTimer = setTimeout(function () { toastEl.className = ''; }, 2600);
}

function showGate(message) {
  gate.classList.remove('hidden');
  gateErr.textContent = message || '';
}

async function call(path, options) {
  var url = path + (path.indexOf('?') >= 0 ? '&' : '?') + 'token=' + encodeURIComponent(code);
  var opts = options || {};
  opts.cache = 'no-store';
  var res = await fetch(url, opts);
  if (res.status === 401) throw new Error('auth');
  return res;
}

function post(path, payload) {
  return call(path, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify(payload || {})
  });
}

function row(role, text, streaming) {
  var wrap = document.createElement('div');
  wrap.className = 'msg ' + (role === 'user' ? 'me' : 'bot');
  var label = document.createElement('div');
  label.className = 'role';
  label.textContent = role === 'user' ? L.you : L.assistant;
  wrap.appendChild(label);
  var body = document.createElement('div');
  body.textContent = text + (streaming ? ' ▌' : '');
  wrap.appendChild(body);
  return wrap;
}

function render(list, streaming) {
  var nearBottom = feed.scrollHeight - feed.scrollTop - feed.clientHeight < 140;
  feed.textContent = '';
  if (!list.length && !streaming) {
    var empty = document.createElement('div');
    empty.className = 'empty';
    empty.textContent = L.empty;
    feed.appendChild(empty);
  }
  list.forEach(function (m) { feed.appendChild(row(m.role, m.content, false)); });
  if (streaming) feed.appendChild(row('assistant', streaming, true));
  if (nearBottom) feed.scrollTop = feed.scrollHeight;
}

function syncConversations(state) {
  var list = state.conversations || [];
  var signature = list.map(function (c) { return c.id; }).join(',');
  if (convSel.getAttribute('data-sig') !== signature) {
    convSel.setAttribute('data-sig', signature);
    convSel.textContent = '';
    var fresh = document.createElement('option');
    fresh.value = '';
    fresh.textContent = L.newChat;
    convSel.appendChild(fresh);
    list.forEach(function (c) {
      var opt = document.createElement('option');
      opt.value = c.id;
      opt.textContent = c.title || L.newChat;
      convSel.appendChild(opt);
    });
  }
  convSel.value = state.conversationId || '';
}

function apply(state) {
  gate.classList.add('hidden');
  var who = state.agent || 'OpenHarness';
  sub.textContent = who + (state.model ? ' · ' + state.model : '');
  if (state.error) sub.textContent = who + ' · ' + state.error;
  modeEl.textContent = state.auto ? L.auto : '';
  busy = !!state.busy;
  sendBtn.disabled = busy;
  stopBtn.classList.toggle('hidden', !busy);
  var key = JSON.stringify([state.conversationId, state.messages, state.streaming]);
  if (key !== lastKey) {
    lastKey = key;
    render(state.messages || [], state.streaming || '');
  }
  syncConversations(state);
}

async function sync() {
  try {
    var res = await call('/api/state');
    if (!res.ok) throw new Error('http');
    apply(await res.json());
  } catch (e) {
    if (e.message === 'auth') {
      showGate(L.badCode);
      return;
    }
    sub.textContent = L.offline;
  }
  clearTimeout(pollTimer);
  pollTimer = setTimeout(function () { if (!document.hidden) sync(); }, busy ? 700 : 1500);
}

async function doSend() {
  var text = input.value.trim();
  if (!text || busy) return;
  input.value = '';
  input.style.height = 'auto';
  try {
    var res = await post('/api/send', { message: text });
    var out = await res.json();
    if (!out.ok) toast(out.error || L.failed);
    if (out.state) apply(out.state);
  } catch (e) {
    toast(e.message === 'auth' ? L.badCode : L.offline);
  }
  clearTimeout(pollTimer);
  sync();
}

document.getElementById('composer').addEventListener('submit', function (e) {
  e.preventDefault();
  doSend();
});

document.getElementById('gateForm').addEventListener('submit', async function (e) {
  e.preventDefault();
  var value = document.getElementById('code').value.replace(/\D/g, '');
  if (value.length < 4) {
    gateErr.textContent = L.badCode;
    return;
  }
  code = value;
  localStorage.setItem(KEY, code);
  try {
    var res = await fetch('/api/state?token=' + encodeURIComponent(code), { cache: 'no-store' });
    if (res.status === 401) {
      gateErr.textContent = L.badCode;
      return;
    }
    apply(await res.json());
    gateErr.textContent = '';
    lastKey = '';
    clearTimeout(pollTimer);
    sync();
  } catch (err) {
    gateErr.textContent = L.offline;
  }
});

stopBtn.addEventListener('click', async function () {
  try {
    await post('/api/stop');
  } catch (e) {
  }
  clearTimeout(pollTimer);
  sync();
});

document.getElementById('new').addEventListener('click', async function () {
  try {
    var res = await post('/api/new');
    var out = await res.json();
    if (!out.ok) toast(out.error || L.failed);
    if (out.state) apply(out.state);
  } catch (e) {
    toast(L.offline);
  }
  clearTimeout(pollTimer);
  sync();
});

convSel.addEventListener('change', async function () {
  try {
    var res = convSel.value ? await post('/api/open', { id: convSel.value }) : await post('/api/new');
    var out = await res.json();
    if (!out.ok) toast(out.error || L.failed);
    if (out.state) apply(out.state);
  } catch (e) {
    toast(L.offline);
  }
  clearTimeout(pollTimer);
  sync();
});

input.addEventListener('input', function () {
  input.style.height = 'auto';
  input.style.height = Math.min(input.scrollHeight, 140) + 'px';
});

input.addEventListener('keydown', function (e) {
  if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault();
    doSend();
  }
});

document.addEventListener('visibilitychange', function () {
  if (!document.hidden) {
    clearTimeout(pollTimer);
    sync();
  }
});

if (code) {
  sync();
} else {
  showGate('');
}
</script>
</body>
</html>
"""

    private val labels: Map<String, String> = if (lang == "fr") FRENCH else ENGLISH
}
