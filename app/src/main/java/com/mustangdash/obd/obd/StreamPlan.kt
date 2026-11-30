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

    /** The list for one window. [supported] is the set of PIDs the car supports. */
    fun list(focus: Boolean, fast: List<Int>, slow: List<Int>, slowIdx: Int, supported: Set<Int>): List<Int> {
        val extra = List(minOf(SLOW_PER_WINDOW, slow.size)) { slow[(slowIdx + it) % slow.size] }
        return (if (focus) PERF_PIDS.filter { it in supported } else fast + extra).ifEmpty { DEFAULT_PIDS.take(5) }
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
}
