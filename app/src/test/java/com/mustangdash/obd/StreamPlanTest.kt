package com.mustangdash.obd

import com.mustangdash.obd.obd.StreamPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamPlanTest {
    private val fast = listOf(0x0C, 0x0D, 0x11, 0x04, 0x10)
    private val slow = listOf(0x05, 0x0F, 0x2F, 0x46, 0x33)
    private val all = (fast + slow).toSet()

    @Test fun focusAlternatesShortAndNormalWindows() {
        assertTrue(StreamPlan.focusWindow(true, 0))
        assertFalse(StreamPlan.focusWindow(true, 1))
        assertTrue(StreamPlan.focusWindow(true, 2))
        assertFalse(StreamPlan.focusWindow(false, 0))
    }

    @Test fun normalListHasCoolantEveryWindowAndRotatesTheRest() {
        // Coolant (05) is a priority PID: in every window; the other slow ones share the two remaining slots.
        assertEquals(fast + listOf(0x05, 0x0F, 0x2F), StreamPlan.list(false, fast, slow, 0, all))
        assertEquals(fast + listOf(0x05, 0x46, 0x33), StreamPlan.list(false, fast, slow, 1, all))
        assertEquals(fast + listOf(0x05, 0x0F, 0x2F), StreamPlan.list(false, fast, slow, 2, all))
    }

    @Test fun coolantAndVoltageTakeTurns() {
        val slow2 = slow + 0x42 + listOf(0x06, 0x07, 0x0E)
        val rounds = (0 until 20).map { StreamPlan.slowPicks(slow2, it) }
        rounds.forEach { assertEquals(3, it.size); assertEquals(3, it.toSet().size) }
        assertEquals(listOf(0x05, 0x42), rounds.take(2).map { it.first() })
        // Every other slow PID still comes round, within (others / 2) windows.
        val others = slow2 - setOf(0x05, 0x42)
        assertEquals(others.toSet(), rounds.take((others.size + 1) / 2).flatMap { it.drop(1) }.toSet())
        // A real list (31 slow PIDs): coolant every 2nd window, so ~30 s apart instead of ~3 min.
        val real = (0x05..0x50).filter { it !in fast }.take(31).let { if (0x42 in it) it else it + 0x42 }
        val picks = (0 until 40).map { StreamPlan.slowPicks(real, it) }
        assertTrue(picks.withIndex().filter { 0x05 in it.value }.map { it.index }.zipWithNext().all { (a, b) -> b - a == 2 })
    }

    @Test fun withoutPriorityPidsAllThreeRotate() {
        val plain = listOf(0x0F, 0x2F, 0x46, 0x33)
        assertEquals(listOf(0x0F, 0x2F, 0x46), StreamPlan.slowPicks(plain, 0))
        assertEquals(listOf(0x33, 0x0F, 0x2F), StreamPlan.slowPicks(plain, 1))
        // Only priority PIDs: they rotate like any others.
        assertEquals(listOf(0x05, 0x42), StreamPlan.slowPicks(listOf(0x05, 0x42), 0))
    }

    @Test fun focusListIsShortAndOnlySupported() {
        assertEquals(listOf(0x0C, 0x0D, 0x11, 0x10), StreamPlan.list(true, fast, slow, 0, all))
        // A car without MAF: the short list drops it.
        assertEquals(listOf(0x0C, 0x0D, 0x11), StreamPlan.list(true, fast, slow, 0, all - 0x10))
    }

    @Test fun emptyListFallsBackToDefaults() {
        assertEquals(StreamPlan.DEFAULT_PIDS.take(5), StreamPlan.list(false, emptyList(), emptyList(), 0, emptySet()))
        assertEquals(StreamPlan.DEFAULT_PIDS.take(5), StreamPlan.list(true, fast, slow, 0, emptySet()))
    }

    @Test fun windowLengths() {
        assertEquals(15_000L, StreamPlan.windowMs(false, true))
        assertEquals(60_000L, StreamPlan.windowMs(true, true))
        assertTrue(StreamPlan.windowMs(false, false) > 1_000_000_000L)
    }

    @Test fun holdRules() {
        val end = 15_000L
        assertTrue(StreamPlan.hold(14_999, end, false, false, false))
        assertFalse(StreamPlan.hold(15_000, end, false, false, false))
        // A timed run holds the list as long as it lasts.
        assertTrue(StreamPlan.hold(500_000, end, true, false, false))
        // Armed only holds in focus, and only for 3 more minutes.
        assertFalse(StreamPlan.hold(20_000, end, false, false, true))
        assertTrue(StreamPlan.hold(end + 179_999, end, false, true, true))
        assertFalse(StreamPlan.hold(end + 180_000, end, false, true, true))
    }

    @Test fun serviceReadRules() {
        val due = 100_000L
        fun svc(now: Long, req: Boolean = false, gone: Boolean = false, run: Boolean = false,
                speed: Double? = 0.0, focus: Boolean = false) =
            StreamPlan.serviceNow(now, due, req, gone, run, speed, focus)
        assertFalse("not due yet", svc(due - 1))
        assertTrue("due and stopped", svc(due))
        assertTrue("no speed yet counts as stopped", svc(due, speed = null))
        assertFalse("due but moving", svc(due, speed = 50.0))
        assertTrue("moving but 10 min overdue", svc(due + 600_000, speed = 50.0))
        assertFalse("stopped with Performance open", svc(due, focus = true))
        assertTrue("Performance open but 10 min overdue", svc(due + 600_000, focus = true))
        assertTrue("requested, not due", svc(0, req = true, speed = 80.0))
        assertFalse("never mid-run, even requested", svc(due + 600_000, req = true, run = true))
        assertFalse("never after the car went away", svc(due + 600_000, req = true, gone = true))
    }

    @Test fun movingServiceReadSkipsTires() {
        assertTrue(StreamPlan.serviceReadsTires(false, 0.0))
        assertTrue(StreamPlan.serviceReadsTires(false, null))
        assertFalse(StreamPlan.serviceReadsTires(false, 110.0))
        assertTrue(StreamPlan.serviceReadsTires(true, 110.0))   // asked for on the Vehicle page
    }
}
