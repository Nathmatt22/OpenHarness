package io.openharness.mobile.util

/**
 * Safe continuation of a cut answer: detects cut responses and merges the
 * continuation without ever duplicating an overlap or mixing a restarted
 * document (for example a second `<!DOCTYPE html>` or a reopened code fence).
 */
object Continuation {
    /** Instruction sent to the model for the missing suffix only. */
    const val PROMPT =
        "Ta réponse s’est arrêtée avant la fin (limite de tokens ou bloc de code non fermé). " +
            "Continue exactement là où tu t’es arrêté. Réponds uniquement par la suite du texte, " +
            "sans préambule, sans commentaire, sans répéter ce qui précède, sans rouvrir un bloc " +
            "ni un document, et ferme le bloc de code ou la page en cours si nécessaire."

    fun wasCut(reason: String): Boolean =
        Regex("^(length|max_tokens)$", RegexOption.IGNORE_CASE).matches(reason.trim())

    fun hasOpenFence(text: String): Boolean =
        text.split("\n").count { Regex("^\\s*```").containsMatchIn(it) } % 2 == 1

    private fun fenceOpen(text: String): Boolean = hasOpenFence(text)

    fun shouldContinue(finishReason: String, full: String): Boolean =
        full.isNotBlank() && (wasCut(finishReason) || hasOpenFence(full))

    /**
     * Appends [next] to [base] only when it is a genuine continuation.
     * Returns [base] unchanged for a restarted document or a full repeat.
     */
    fun merge(base: String, next: String): String {
        if (base.isEmpty()) return next
        if (next.isEmpty()) return base

        // A second document root is a restart, not a continuation: keep the
        // original text instead of mixing old and new HTML/CSS.
        if ((base.contains("<!doctype", ignoreCase = true) && next.contains("<!doctype", ignoreCase = true)) ||
            (base.contains("<html", ignoreCase = true) && next.contains("<html", ignoreCase = true))
        ) {
            return base
        }

        // The model replayed the beginning of the answer: reject it.
        val probe = minOf(base.length, next.length, 240)
        if (probe >= 40 && base.regionMatches(0, next, 0, probe)) return base

        var addition = next

        // Drop an exact suffix/prefix overlap (repeated last line or tokens).
        val overlap = overlapLength(base, addition)
        if (overlap >= 12 || (overlap >= 3 && base.substring(base.length - overlap).contains('\n'))) {
            addition = addition.substring(overlap)
        }

        // Inside an open fence, drop a fence the model reopened for its suffix.
        if (fenceOpen(base)) {
            addition = addition.trimStart('\n')
            val reopened = Regex("^\\s*```[^\\n]*\\n").find(addition)
            if (reopened != null) addition = addition.substring(reopened.range.last + 1)
        }

        return base + addition
    }

    /** Length of the longest prefix of [next] that is also a suffix of [base]. */
    private fun overlapLength(base: String, next: String): Int {
        val max = minOf(base.length, next.length, 4000)
        if (max == 0 || base[base.length - 1] != next[0]) return 0
        val pattern = next.substring(0, max)
        val text = base.substring(base.length - max)
        val pi = IntArray(pattern.length)
        var j = 0
        for (i in 1 until pattern.length) {
            while (j > 0 && pattern[i] != pattern[j]) j = pi[j - 1]
            if (pattern[i] == pattern[j]) j += 1
            pi[i] = j
        }
        j = 0
        for (i in text.indices) {
            val c = text[i]
            while (j > 0 && c != pattern[j]) j = pi[j - 1]
            if (c == pattern[j]) j += 1
            if (j == pattern.length) {
                if (i == text.length - 1) return j
                j = pi[j - 1]
            }
        }
        return j
    }
}
