package io.openharness.mobile.util

import io.openharness.mobile.net.ToolCall

/**
 * Cheap per-frame preparation of the streaming answer.
 *
 * The previous path scanned and rewrote the whole answer on every token even
 * when it contained neither a tool call nor a READ request. That work, plus
 * the Compose relayout of a growing 600-line block, ran on the main thread
 * and froze the chat. The common case now returns the text untouched.
 */
object StreamPreview {
    fun visible(text: String): String {
        var out = text
        if (out.contains("MTOOL:")) out = ToolCall.visible(out)
        if (out.contains("READ", ignoreCase = true)) out = Workspace.stripReadRequests(out)
        return out
    }
}

/**
 * Coalesces token deltas into a slower, steady stream of UI updates. The
 * network reader keeps appending at full speed; Compose only relayouts the
 * live message every [intervalMs] instead of once per token.
 */
class StreamThrottle(intervalMs: Long = 60L) {
    private val intervalNanos = intervalMs.coerceAtLeast(1L) * 1_000_000L
    private var lastEmit = Long.MIN_VALUE

    fun reset() {
        lastEmit = Long.MIN_VALUE
    }

    fun shouldEmit(nowNanos: Long): Boolean {
        if (lastEmit == Long.MIN_VALUE || nowNanos - lastEmit >= intervalNanos) {
            lastEmit = nowNanos
            return true
        }
        return false
    }
}
