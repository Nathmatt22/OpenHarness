package io.openharness.mobile.util

import android.content.Context
import java.io.File
import java.time.Instant

/**
 * A bounded local journal, the mobile counterpart of the desktop debug log.
 * Every line is appended to a file in the app's private storage; the file is
 * trimmed to its most recent lines once it grows past [MAX_BYTES].
 */
object DebugLog {
    private const val MAX_BYTES = 256 * 1024

    private val lock = Any()
    private var file: File? = null

    @Volatile
    var enabled: Boolean = true

    fun init(context: Context) {
        if (file == null) file = File(context.filesDir, "openharness.log")
    }

    fun path(): String = file?.absolutePath ?: "—"

    fun size(): Long = file?.length() ?: 0L

    fun write(scope: String, event: String, detail: String? = null) {
        if (!enabled) return
        val target = file ?: return
        val line = buildString {
            append(Instant.now().toString())
            append(" [").append(scope).append("] ").append(event)
            if (!detail.isNullOrBlank()) append(" · ").append(detail.take(300))
            append('\n')
        }
        synchronized(lock) {
            runCatching {
                target.appendText(line)
                if (target.length() > MAX_BYTES) {
                    target.writeText(target.readLines().takeLast(1_500).joinToString("\n") + "\n")
                }
            }
        }
    }

    fun tail(maxBytes: Int = 64 * 1024): String = synchronized(lock) {
        runCatching { file?.readText()?.takeLast(maxBytes) ?: "" }.getOrDefault("")
    }

    fun clear() = synchronized(lock) {
        runCatching { file?.writeText("") }
        Unit
    }
}
