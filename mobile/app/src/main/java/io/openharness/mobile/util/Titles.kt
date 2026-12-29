package io.openharness.mobile.util

/** Conversation titles: clean the model's answer, with a local fallback. */
object Titles {

    private val prefixes = Regex("^(?:titre|title)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)

    /** First meaningful line, no quotes/emoji/markdown, 2 to 6 words, max 60 chars. */
    fun clean(raw: String): String {
        val first = raw.trim().lineSequence().map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("```") } ?: return ""
        var text = prefixes.replace(first, "")
        text = text
            .replace("```", " ")
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("[\"“”«»'`*_#]"), " ")
            .replace(Regex("[\\p{So}\\p{Sk}]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', ',', ';', ':', '!', '?', '…')
        if (text.isEmpty()) return ""
        return text.split(" ").take(6).joinToString(" ").take(60).trim()
    }

    /** Local fallback used only when the model cannot name the thread. */
    fun fallback(raw: String): String {
        val text = raw
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("[#>*_`~]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (text.isEmpty()) return ""
        return text.split(" ").take(6).joinToString(" ").trimEnd('.', ',', ';', ':', '!', '?').take(60).trim()
    }
}
