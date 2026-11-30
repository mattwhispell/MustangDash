package com.mustangdash.obd.obd

/**
 * The stream loop's scheduling rules (which PID list, how long a window lasts, when to hold it, when the
 * tire/trans service read may run), as plain functions so they can be unit-tested. No behaviour of its own:
 * `ObdManager.innovaStreamLoop` calls these with the live state.
 */
object StreamPlan {
    /** The short list for Performance focus: RPM, speed, throttle, airflow. */
    val PERF_PIDS = listOf(0x0C, 0x0D, 0x11, 0x10)

    val DEFAULT_PIDS = listOf(0x0C, 0x0D, 0x11, 0x04, 0x10, 0x05, 0x0F, 0x2F, 0x46, 0x33)

    /** Slow PIDs that ride along with the fast ones in each normal window. */
    const val SLOW_PER_WINDOW = 3

    const val NORMAL_WINDOW_MS = 15_000L
    const val FOCUS_WINDOW_MS = 60_000L
    /** In focus, a window may be held this much longer while a launch is armed. */
    const val ARMED_HOLD_MS = 180_000L
    /** A service read that is this overdue runs even while moving (or with the Performance page open). */
    const val SERVICE_OVERDUE_MS = 10 * 60_000L

    /** Focus alternates: even rounds stream the short list, odd rounds one normal window. */
    fun focusWindow(performanceFocus: Boolean, focusRound: Int) = performanceFocus && focusRound % 2 == 0

    /**
     * Slow PIDs the warnings and the Drive page lean on (coolant, module voltage). With ~30 slow PIDs rotating 3 per
     * window, each came round only every ~3 min (13+ min with the Performance page open, past the warnings' 6 min
     * limit), so one slow slot per window cycles through these instead. The list stays the same length, so RPM and
     * speed keep their rate (the HT500 splits a fixed ~10 values/s across the list).
     */
    val PRIORITY_SLOW = listOf(0x05, 0x42)

    /**
     * The list for one window. [round] counts the normal (non-focus) windows so far; [supported] is the set of PIDs
     * the car supports.
     */
    fun list(focus: Boolean, fast: List<Int>, slow: List<Int>, round: Int, supported: Set<Int>): List<Int> =
        (if (focus) PERF_PIDS.filter { it in supported } else fast + slowPicks(slow, round)).ifEmpty { DEFAULT_PIDS.take(5) }

    /** The slow PIDs for normal window [round]: one priority PID (in turn), the rest rotating through the others. */
    fun slowPicks(slow: List<Int>, round: Int): List<Int> {
        val pri = PRIORITY_SLOW.filter { it in slow }
        val rest = slow.filterNot { it in pri }
        if (pri.isEmpty() || rest.isEmpty()) {
            return List(minOf(SLOW_PER_WINDOW, slow.size)) { slow[(round * SLOW_PER_WINDOW + it) % slow.size] }
        }
        val n = minOf(SLOW_PER_WINDOW - 1, rest.size)
        return listOf(pri[round % pri.size]) + List(n) { rest[(round * n + it) % rest.size] }
    }

    /** Window length; with no slow PIDs there is nothing to rotate, so the window never ends by itself. */
    fun windowMs(focus: Boolean, hasSlow: Boolean) = when {
        !hasSlow -> Long.MAX_VALUE / 2
        focus -> FOCUS_WINDOW_MS
        else -> NORMAL_WINDOW_MS
    }

    /**
     * Keep streaming the current list? Yes until the window ends, during a timed run (a swap costs ~1 s of
     * data), and in focus while a launch is armed, for up to [ARMED_HOLD_MS] more.
     */
    fun hold(now: Long, windowEnd: Long, runActive: Boolean, focus: Boolean, launchArmed: Boolean) =
        now < windowEnd || runActive || (focus && launchArmed && now < windowEnd + ARMED_HOLD_MS)

    /**
     * Run the tire/trans/check-engine read (pauses live data ~15 s) at this pause? Never after the car went away
     * or mid-run; on request at once; otherwise when due and stopped (not with the Performance page open, where a
     * stop is likely a launch), or once [SERVICE_OVERDUE_MS] overdue.
     */
    fun serviceNow(
        now: Long, nextServiceAt: Long, requested: Boolean, carGone: Boolean, runActive: Boolean,
        speedKmh: Double?, performanceFocus: Boolean,
    ): Boolean {
        if (carGone || runActive) return false
        if (requested) return true
        if (now < nextServiceAt) return false
        val stoppedOk = (speedKmh ?: 0.0) < 3 && !performanceFocus
        return stoppedOk || now >= nextServiceAt + SERVICE_OVERDUE_MS
    }

    /**
     * Read the tires in this service read? Not when it runs while moving (only once overdue): four tire reads pause
     * live data 16-31 s, trans temp alone a few seconds, and tire pressures don't need checking at 70 mph. A read the
     * driver asked for (Vehicle page) always includes them.
     */
    fun serviceReadsTires(requested: Boolean, speedKmh: Double?) = requested || (speedKmh ?: 0.0) < 3
}
