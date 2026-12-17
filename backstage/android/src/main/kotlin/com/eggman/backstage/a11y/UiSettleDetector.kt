package com.eggman.backstage.a11y

import kotlinx.coroutines.delay

/**
 * Decides when the UI has "settled" after an action: no window/content change events for
 * [quietMs], bounded by a hard cap so animated or live-updating apps (video, timers) cannot
 * stall the agent. Fed by the accessibility event stream; the clock is injectable for tests.
 */
class UiSettleDetector(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    @Volatile var lastEventAtMs: Long = Long.MIN_VALUE
        private set
    @Volatile var eventCount: Long = 0
        private set

    private data class Event(val number: Long, val at: Long, val window: Boolean, val source: String?)
    private val recent = ArrayDeque<Event>()

    @Synchronized fun onEvent(windowChange: Boolean = true, source: String? = null) {
        lastEventAtMs = clock()
        eventCount++
        recent.addLast(Event(eventCount, lastEventAtMs, windowChange, source))
        if (recent.size > 512) recent.removeFirst()
    }

    @Synchronized private fun mark(): Pair<Long, Long> = clock() to eventCount

    class Mark internal constructor(internal val detector: UiSettleDetector, internal val count: Long)
    fun checkpoint() = Mark(this, eventCount)

    @Synchronized private fun eventsAfter(number: Long): List<Event> {
        // Most polls have no new events. Copy only the unread suffix, even on busy displays.
        val n = (eventCount - number).coerceIn(0, recent.size.toLong()).toInt()
        return if (n == 0) emptyList() else recent.takeLast(n)
    }

    data class Outcome(val changed: Boolean, val settled: Boolean, val waitedMs: Long)

    /**
     * First wait for a reaction, then for quiet. All state and time are local to this wait;
     * old events cannot manufacture a reaction. A continuous single-source content ticker gets
     * 1500 ms to postpone quiet; window changes and a different source always restart it.
   */
    suspend fun awaitOutcome(quietMs: Long = 400, maxMs: Long = 3_000, expectChangeMs: Long = 500, pollMs: Long = 10, action: Mark? = null): Outcome {
        val (start, startCount) = mark()
        var seen = startCount
        val cap = maxMs.coerceAtLeast(0)
        val expect = expectChangeMs.coerceIn(0, cap)
        val quiet = quietMs.coerceAtLeast(0)
        // A synchronous UI reaction during input already satisfies the first phase. Still
        // require a full quiet window after input returns, even for long gestures.
        var changed = action?.detector === this && action.count < startCount
        var quietAt = start
        var contentStart: Long? = null
        var contentLast = Long.MIN_VALUE
        var contentSource: String? = null
        while (true) {
            val now = clock()
            for (event in eventsAfter(seen)) {
                seen = event.number
                if (!changed && event.at - start > expect) continue
                changed = true
                if (event.window) {
                    quietAt = event.at
                    contentStart = null
                } else {
                    if (contentStart == null || contentSource != event.source || event.at - contentLast >= quiet) {
                        contentStart = event.at
                    }
                    contentSource = event.source
                    contentLast = event.at
                    if (event.at - contentStart!! <= 1_500) quietAt = event.at
                }
            }
            val elapsed = (now - start).coerceAtLeast(0)
            if (!changed && elapsed >= expect) return Outcome(false, true, elapsed)
            if (changed && now - quietAt >= quiet) return Outcome(true, true, elapsed)
            if (elapsed >= cap) return Outcome(changed, false, elapsed)
            val next = if (!changed) expect - elapsed else quiet - (now - quietAt)
            delay(minOf(pollMs.coerceAtLeast(1), cap - elapsed, next.coerceAtLeast(1)))
        }
    }

    data class Result(val settled: Boolean, val waitedMs: Long, val events: Long)

    /**
     * Waits until no event arrived for [quietMs] (measured from the later of "currently" and the last
     * event), but at most [maxMs]. [minMs] gives the app time to start reacting at all.
   */
    suspend fun awaitSettled(quietMs: Long = 400, maxMs: Long = 3_000, minMs: Long = 150, pollMs: Long = 50): Result {
        val (start, startCount) = mark()
        val cap = maxMs.coerceAtLeast(0)
        delay(minMs.coerceIn(0, cap))
        while (true) {
            val now = clock()
            val last = lastEventAtMs
            val quietSince = if (last == Long.MIN_VALUE || last < start) start else last
            if (now - quietSince >= quietMs) return Result(true, now - start, eventCount - startCount)
            if (now - start >= cap) return Result(false, now - start, eventCount - startCount)
            delay(minOf(pollMs.coerceAtLeast(1), cap - (now - start), quietMs - (now - quietSince)))
        }
    }
}

/**
 * One [UiSettleDetector] per display: a video playing or the user typing on the phone must not keep
 * resetting the quiet window while the agent waits for the desktop (and vice versa). Events without a
 * display (negative id) count for every display.
 */
class PerDisplaySettle(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val detectors = java.util.concurrent.ConcurrentHashMap<Int, UiSettleDetector>()

    fun forDisplay(displayId: Int): UiSettleDetector = detectors.getOrPut(displayId) { UiSettleDetector(clock) }

    fun onEvent(displayId: Int, windowChange: Boolean = true, source: String? = null) {
        if (displayId < 0) detectors.values.forEach { it.onEvent(windowChange, source) }
        else forDisplay(displayId).onEvent(windowChange, source)
    }
}
