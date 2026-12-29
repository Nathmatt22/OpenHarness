package io.openharness.mobile.util

import java.util.concurrent.atomic.AtomicBoolean

/** Synchronous one-turn gate: blocks a second send before the async state flips busy. */
class TurnGate {
    private val held = AtomicBoolean(false)

    fun tryEnter(): Boolean = held.compareAndSet(false, true)

    fun leave() {
        held.set(false)
    }
}
