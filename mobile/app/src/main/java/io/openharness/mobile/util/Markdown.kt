package io.openharness.mobile.util

/**
 * Minimal Markdown block parser, mirroring src/ui/markdown.ts on the desktop
 * build: headings, fenced code, lists, quotes, rules and paragraphs. Inline
 * spans (bold, italic, code, links) are handled by ui/MarkdownText.kt.
 */
object Markdown {
    data class Block(val type: String, val lines: List<String>)

    private val fenceStart = Regex("^\\s*```")
    private val fenceEnd = Regex("^\\s*```\\s*$")
    private val heading = Regex("^(#{1,6})\\s+(.*)$")
    private val rule = Regex("^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$")
    private val quote = Regex("^\\s*>\\s?")
    private val bullet = Regex("^\\s*[-*+]\\s+")
    private val ordered = Regex("^\\s*\\d+[.)]\\s+")

    fun blocks(source: String): List<Block> {
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = mutableListOf<Block>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]

            if (fenceStart.containsMatchIn(line)) {
                val lang = line.replace(fenceStart, "").trim()
                val body = mutableListOf<String>()
                i += 1
                while (i < lines.size && !fenceEnd.matches(lines[i])) {
                    body.add(lines[i])
                    i += 1
                }
                i += 1 // closing fence (or end of text)
                out.add(Block("code", listOf(lang, body.joinToString("\n"))))
                continue
            }
            if (line.isBlank()) { i += 1; continue }

            val head = heading.find(line)
            if (head != null) {
                val level = minOf(head.groupValues[1].length, 4)
                out.add(Block("h$level", listOf(head.groupValues[2])))
                i += 1
                continue
            }
            if (rule.matches(line)) {
                out.add(Block("hr", emptyList()))
                i += 1
                continue
            }
            if (quote.containsMatchIn(line)) {
                val body = mutableListOf<String>()
                while (i < lines.size && quote.containsMatchIn(lines[i])) {
                    body.add(lines[i].replaceFirst(quote, ""))
                    i += 1
                }
                out.add(Block("quote", body))
                continue
            }
            if (bullet.containsMatchIn(line)) {
                val items = mutableListOf<String>()
                while (i < lines.size && bullet.containsMatchIn(lines[i])) {
                    items.add(lines[i].replaceFirst(bullet, ""))
                    i += 1
                }
                out.add(Block("ul", items))
                continue
            }
            if (ordered.containsMatchIn(line)) {
                val items = mutableListOf<String>()
                while (i < lines.size && ordered.containsMatchIn(lines[i])) {
                    items.add(lines[i].replaceFirst(ordered, ""))
                    i += 1
                    // A blank line between numbered items keeps the list going.
                    if (i < lines.size && lines[i].isBlank() && i + 1 < lines.size &&
                        ordered.containsMatchIn(lines[i + 1])
                    ) i += 1
                }
                out.add(Block("ol", items))
                continue
            }

            val paragraph = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank() &&
                !fenceStart.containsMatchIn(lines[i]) && !heading.containsMatchIn(lines[i]) &&
                !bullet.containsMatchIn(lines[i]) && !ordered.containsMatchIn(lines[i]) &&
                !quote.containsMatchIn(lines[i])
            ) {
                paragraph.add(lines[i])
                i += 1
            }
            out.add(Block("p", paragraph))
        }
        return out
    }
}
