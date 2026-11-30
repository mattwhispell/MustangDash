package com.mustangdash.obd

import android.content.SharedPreferences
import com.mustangdash.obd.motion.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Saved best 0-60 / 5-60: loaded at start, only overwritten by a better run, cleared by resetBests. */
class MotionBestsTest {
    private val mph = 1.609344

    /** In-memory SharedPreferences (floats only, which is all Motion uses). */
    private class FakePrefs : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(k: String?, d: String?) = map[k] as? String ?: d
        override fun getStringSet(k: String?, d: MutableSet<String>?) = d
        override fun getInt(k: String?, d: Int) = map[k] as? Int ?: d
        override fun getLong(k: String?, d: Long) = map[k] as? Long ?: d
        override fun getFloat(k: String?, d: Float) = map[k] as? Float ?: d
        override fun getBoolean(k: String?, d: Boolean) = map[k] as? Boolean ?: d
        override fun contains(k: String?) = map.containsKey(k)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = HashMap<String, Any?>()
            val removed = HashSet<String>()
            override fun putString(k: String, v: String?) = apply { pending[k] = v }
            override fun putStringSet(k: String, v: MutableSet<String>?) = apply { pending[k] = v }
            override fun putInt(k: String, v: Int) = apply { pending[k] = v }
            override fun putLong(k: String, v: Long) = apply { pending[k] = v }
            override fun putFloat(k: String, v: Float) = apply { pending[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { pending[k] = v }
            override fun remove(k: String) = apply { removed += k }
            override fun clear() = apply { removed += map.keys }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { removed.forEach { map.remove(it) }; map.putAll(pending) }
        }
    }

    /** From a full stop, a steady 0-[top] mph pull at [mphPerS], sampled every 760 ms (the car's speed rate). */
    private fun launch(t0: Long, mphPerS: Double, top: Double = 65.0): Long {
        var t = t0
        repeat(4) { Motion.onObdSpeed(0.0, t); t += 760 }
        val go = t - 760
        while (true) {
            val v = (t - go) / 1000.0 * mphPerS
            Motion.onObdSpeed(minOf(v, top) * mph, t)
            if (v >= top) break
            t += 760
        }
        // Lift and stop so the run ends.
        repeat(3) { t += 760; Motion.onObdSpeed((top - 10) * mph, t) }
        return t + 60_000
    }

    @Test fun bestsSurviveAndOnlyImprove() {
        Motion.reset()
        val prefs = FakePrefs()
        prefs.map["best_0_60"] = 6.0f
        Motion.loadBests(prefs)
        assertEquals(6.0, Motion.state.value.timers.best0to60!!, 1e-6)
        assertNull(Motion.state.value.timers.best5to60)

        // A slower run (60 mph in 7.5 s) is logged but doesn't replace the saved best.
        var t = launch(5_000_000L, 8.0)
        // (The timer starts halfway between the last stopped sample and the first moving one, so ~0.38 s early here.)
        assertEquals(7.5 - 0.38, Motion.state.value.timers.zeroTo60!!, 0.1)
        assertEquals(6.0, Motion.state.value.timers.best0to60!!, 1e-6)
        assertEquals(6.0f, prefs.map["best_0_60"])

        // A faster one (5.0 s) becomes the best and is saved.
        t = launch(t, 12.0)
        assertEquals(5.0 - 0.38, Motion.state.value.timers.zeroTo60!!, 0.1)
        val best = Motion.state.value.timers.best0to60!!
        assertEquals(Motion.state.value.timers.zeroTo60!!, best, 1e-9)
        assertEquals(best.toFloat(), prefs.map["best_0_60"] as Float, 1e-4f)

        // Peaks reset keeps the bests; the second "Clear bests too?" tap removes them from the prefs as well.
        Motion.resetPeaks()
        assertEquals(best, Motion.state.value.timers.best0to60!!, 1e-9)
        Motion.resetBests()
        assertNull(Motion.state.value.timers.best0to60)
        assertFalse(prefs.contains("best_0_60") || prefs.contains("best_5_60"))

        // A restart with nothing saved starts empty.
        Motion.reset()
        Motion.loadBests(FakePrefs())
        assertNull(Motion.state.value.timers.best0to60)
    }
}
