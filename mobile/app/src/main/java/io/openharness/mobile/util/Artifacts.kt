package io.openharness.mobile.util

import org.json.JSONObject

/** One piece of an answer: plain text, a previewable HTML/SVG artifact, or a home-screen widget. */
sealed class MessagePart {
    data class Text(val value: String) : MessagePart()

    data class Artifact(
        val index: Int,
        val lang: String,
        val title: String,
        val code: String,
        /** Still streaming (unterminated fence): the card is shown, preview disabled. */
        val open: Boolean
    ) : MessagePart()

    /** JSON description of a home-screen widget (```widget block). */
    data class Widget(
        val index: Int,
        val title: String,
        val spec: String,
        /** Still streaming (unterminated fence): the card is shown, preview disabled. */
        val open: Boolean
    ) : MessagePart()
}

/**
 * Artifacts — the same rules as `shared/artifacts.ts` on the desktop build:
 * a fenced ```html / ```svg block of an assistant answer becomes a card whose
 * preview runs in an isolated WebView (see ui/ArtifactView.kt).
 */
object Artifacts {
    /** Above these limits the inline preview is deferred so a huge page never freezes the chat. */
    const val AUTO_PREVIEW_MAX_LINES = 450
    const val AUTO_PREVIEW_MAX_CHARS = 24_000

    private val artifactLangs = setOf("html", "htm", "svg", "ohdesign")
    private val widgetLang = "widget"
    private val fenceLine = Regex("^\\s*```([^\\s`]*)\\s*$")
    private val closingFence = Regex("^\\s*```\\s*$")

    /**
     * Split an answer into text and artifact parts. Everything outside an
     * artifact fence is returned verbatim; regular ```js / ```python blocks
     * keep their usual code-block rendering.
     */
    fun extract(source: String): List<MessagePart> {
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val parts = mutableListOf<MessagePart>()
        val buffer = mutableListOf<String>()
        var count = 0

        fun flush() {
            if (buffer.isEmpty()) return
            val value = buffer.joinToString("\n").trim('\n')
            buffer.clear()
            if (value.isNotBlank()) parts.add(MessagePart.Text(value))
        }

        var cursor = 0
        while (cursor < lines.size) {
            val lang = fenceLine.find(lines[cursor])?.groupValues?.get(1)?.lowercase()
            if (lang == null) {
                buffer.add(lines[cursor])
                cursor += 1
                continue
            }
            var end = cursor + 1
            while (end < lines.size && !closingFence.matches(lines[end])) end += 1
            val closed = end < lines.size
            val body = lines.subList(cursor + 1, end).joinToString("\n")
            if (lang in artifactLangs) {
                flush()
                count += 1
                parts.add(
                    MessagePart.Artifact(
                        index = count,
                        lang = when (lang) {
                            "svg" -> "svg"
                            "ohdesign" -> "design"
                            else -> "html"
                        },
                        title = if (lang == "ohdesign") Design.title(body) else title(body),
                        code = body,
                        open = !closed
                    )
                )
                cursor = if (closed) end + 1 else end
            } else if (lang == widgetLang) {
                flush()
                count += 1
                parts.add(
                    MessagePart.Widget(
                        index = count,
                        title = widgetTitle(body),
                        spec = body,
                        open = !closed
                    )
                )
                cursor = if (closed) end + 1 else end
            } else {
                val last = if (closed) end else lines.size - 1
                for (i in cursor..last) buffer.add(lines[i])
                cursor = if (closed) end + 1 else end
            }
        }
        flush()
        return parts
    }

    /** Whether the inline card may render this artifact automatically in a WebView. */
    fun shouldAutoPreview(part: MessagePart.Artifact, codeLines: Int = part.code.count { it == '\n' } + 1): Boolean =
        !part.open && codeLines <= AUTO_PREVIEW_MAX_LINES && part.code.length <= AUTO_PREVIEW_MAX_CHARS

    /** Languages of the artifact fences in an answer, in reading order. */
    fun artifactLanguages(source: String): List<String> =
        extract(source).filterIsInstance<MessagePart.Artifact>().map { it.lang }

    /** Title from the widget JSON's `name` field. */
    fun widgetTitle(spec: String): String = runCatching {
        JSONObject(spec.trim()).optString("name").trim().take(80)
    }.getOrDefault("")

    /** Title from `<!-- title: … -->`, <title> or the first <h1>. */
    fun title(code: String): String {
        // Titles live near the top (<!-- title -->, <title>, first <h1>); scan a
        // bounded prefix so a huge streaming page does not rescan every token.
        val sample = if (code.length > 16_000) code.substring(0, 16_000) else code
        fun strip(raw: String): String = raw
            .replace(Regex("<[^>]*>"), " ")
            .replace(Regex("&[a-zA-Z#0-9]+;"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)

        Regex("<!--\\s*(?:title|titre)\\s*:\\s*([\\s\\S]*?)\\s*-->", RegexOption.IGNORE_CASE)
            .find(sample)?.let { return strip(it.groupValues[1]) }
        Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
            .find(sample)?.let { return strip(it.groupValues[1]) }
        Regex("<h1[^>]*>([\\s\\S]*?)</h1>", RegexOption.IGNORE_CASE)
            .find(sample)?.let { return strip(it.groupValues[1]) }
        return ""
    }

    /** Document loaded by the preview WebView (SVG and designs get a minimal host page). */
    fun document(part: MessagePart.Artifact): String {
        if (part.lang == "html") return part.code
        if (part.lang == "design") {
            val project = Design.tryParse(part.code)
            if (project != null) return Design.previewDocument(project)
            val message = runCatching { Design.parse(part.code) }.exceptionOrNull()?.message
                ?: "Design invalide."
            return "<!doctype html><html><head><meta charset=\"utf-8\"><style>" +
                "html,body{margin:0;height:100%;display:grid;place-items:center;background:#fff;" +
                "font:13px sans-serif;color:#555;padding:16px;text-align:center}</style></head><body>" +
                Design.escapeXml(message) + "</body></html>"
        }
        return "<!doctype html><html><head><meta charset=\"utf-8\">"
            .plus("<style>html,body{margin:0;height:100%;display:grid;place-items:center;background:#fff}")
            .plus("svg{max-width:100%;max-height:100%}</style></head><body>")
            .plus(part.code)
            .plus("</body></html>")
    }
}
