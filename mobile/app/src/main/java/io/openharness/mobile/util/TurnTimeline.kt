package io.openharness.mobile.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Real phases of one assistant turn. Each phase is entered only when the
 * matching stream event actually happens (no random rotating labels).
 */
enum class TurnPhase(val labelKey: String) {
    CONTEXT("think.context"),
    WAITING("think.waiting"),
    REASONING("think.reasoning"),
    WRITING("think.writing"),
    TOOL("think.tool"),
    READING("think.reading"),
    CONTINUING("think.continuing")
}

/** One step of a turn, with the moment it started and (if finished) ended. */
data class TurnStep(
    val id: Long,
    val phase: TurnPhase,
    val detail: String = "",
    val startedAt: Long,
    val endedAt: Long? = null
) {
    val running: Boolean get() = endedAt == null

    fun durationMs(now: Long): Long = maxOf(0L, (endedAt ?: now) - startedAt)
}

/** Immutable snapshot shown by the UI (safe across threads). */
data class TurnTimelineState(
    val steps: List<TurnStep> = emptyList(),
    val current: TurnStep? = null
) {
    /** Step whose label is the live status line. */
    val activeStep: TurnStep? get() = current?.takeIf { it.running } ?: steps.lastOrNull()
}

/**
 * Chronology of the steps an assistant turn really went through. Entering a
 * phase closes the previous running step; entering the same phase only updates
 * its detail, so a stream of tokens never creates a step per token.
 */
class TurnTimeline(private val clock: () -> Long = { System.currentTimeMillis() }) {
    private val items = mutableListOf<TurnStep>()
    private var nextId = 1L
    private var active: TurnStep? = null

    val steps: List<TurnStep> get() = items.toList()

    /** Returns true when the visible phase or detail changed. */
    fun enter(phase: TurnPhase, detail: String = ""): Boolean {
        val current = active
        if (current != null && current.running && current.phase == phase) {
            if (detail.isEmpty() || detail == current.detail) return false
            val index = items.indexOfFirst { it.id == current.id }
            if (index < 0) return false
            val updated = current.copy(detail = detail)
            items[index] = updated
            active = updated
            return true
        }
        closeActive()
        val step = TurnStep(nextId++, phase, detail, clock())
        items += step
        active = step
        return true
    }

    fun finish() {
        closeActive()
    }

    /** Close the running step when the turn stops or fails. */
    fun close() {
        closeActive()
    }

    private fun closeActive() {
        val current = active ?: return
        if (!current.running) return
        val index = items.indexOfFirst { it.id == current.id }
        if (index >= 0) {
            val done = current.copy(endedAt = clock())
            items[index] = done
            active = done
        }
    }

    fun snapshot(): TurnTimelineState = TurnTimelineState(items.toList(), active)
}

/** "0,4 s" / "1,2 min" style duration for a step. */
fun formatStepDuration(ms: Long): String {
    val safe = maxOf(0L, ms)
    if (safe < 1000) return "$safe ms"
    if (safe < 60_000) return String.format(Locale.US, "%.1f s", safe / 1000.0)
    return String.format(Locale.US, "%.1f min", safe / 60_000.0)
}

/** Local wall-clock time of a step, e.g. "14:32:07". */
fun formatStepTime(at: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(at))
