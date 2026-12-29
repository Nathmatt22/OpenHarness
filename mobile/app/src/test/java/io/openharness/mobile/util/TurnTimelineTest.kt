package io.openharness.mobile.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnTimelineTest {

    @Test
    fun recordsOnlyPhasesActuallyEnteredWithRealDurations() {
        var clock = 1_000L
        val timeline = TurnTimeline { clock }

        assertTrue(timeline.enter(TurnPhase.CONTEXT))
        clock = 1_200L
        // Repeated text events in the same phase do not create new steps.
        assertTrue(timeline.enter(TurnPhase.WAITING, "model-x"))
        clock = 1_500L
        assertFalse(timeline.enter(TurnPhase.WAITING, "model-x"))
        assertTrue(timeline.enter(TurnPhase.WRITING))
        clock = 1_600L
        assertFalse(timeline.enter(TurnPhase.WRITING))
        clock = 2_600L
        timeline.finish()

        val snap = timeline.snapshot()
        assertEquals(
            listOf(TurnPhase.CONTEXT, TurnPhase.WAITING, TurnPhase.WRITING),
            snap.steps.map { it.phase }
        )
        // Reasoning is only present when the provider really streamed it.
        assertTrue(snap.steps.none { it.phase == TurnPhase.REASONING })
        assertEquals(200L, snap.steps[0].durationMs(9_999L))
        assertEquals(300L, snap.steps[1].durationMs(9_999L))
        assertEquals(1_100L, snap.steps[2].durationMs(9_999L))
        assertEquals("model-x", snap.steps[1].detail)
        assertTrue(snap.steps.all { !it.running })
    }

    @Test
    fun reasoningAndToolStepsAppearInOrder() {
        var clock = 10L
        val timeline = TurnTimeline { clock }
        timeline.enter(TurnPhase.CONTEXT)
        clock = 20L
        timeline.enter(TurnPhase.WAITING, "model")
        clock = 30L
        timeline.enter(TurnPhase.REASONING)
        clock = 80L
        timeline.enter(TurnPhase.WRITING)
        clock = 100L
        timeline.enter(TurnPhase.TOOL, "github.search")

        val snap = timeline.snapshot()
        assertEquals(
            listOf(
                TurnPhase.CONTEXT, TurnPhase.WAITING, TurnPhase.REASONING,
                TurnPhase.WRITING, TurnPhase.TOOL
            ),
            snap.steps.map { it.phase }
        )
        assertEquals("github.search", snap.activeStep?.detail)
        // The previous steps were closed when the next phase started.
        assertEquals(30L, snap.steps[1].endedAt)
        assertEquals(50L, snap.steps[2].durationMs(9_999L))
    }

    @Test
    fun durationFormatting() {
        assertEquals("400 ms", formatStepDuration(400))
        assertEquals("1.2 s", formatStepDuration(1_234))
        assertEquals("2.0 min", formatStepDuration(120_000))
    }
}
