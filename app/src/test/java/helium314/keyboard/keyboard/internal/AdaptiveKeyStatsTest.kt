// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AdaptiveKeyStatsTest {
    @Test
    fun noShiftBeforeEnoughSamples() {
        val stats = AdaptiveKeyStats()
        repeat(AdaptiveKeyStats.MIN_SAMPLES) { stats.add(0.2f, -0.1f) }
        assertEquals(0f, stats.appliedX())
        assertEquals(0f, stats.appliedY())
    }

    @Test
    fun fullShiftAfterManySamples() {
        val stats = AdaptiveKeyStats()
        repeat(AdaptiveKeyStats.FULL_SAMPLES) { stats.add(0.2f, -0.1f) }
        assertEquals(0.2f, stats.appliedX(), 0.001f)
        assertEquals(-0.1f, stats.appliedY(), 0.001f)
    }

    @Test
    fun shiftIsClamped() {
        val stats = AdaptiveKeyStats()
        repeat(100) { stats.add(0.7f, -0.7f) }
        assertEquals(AdaptiveKeyStats.MAX_SHIFT, stats.appliedX())
        assertEquals(-AdaptiveKeyStats.MAX_SHIFT, stats.appliedY())
    }

    @Test
    fun outliersAreIgnored() {
        val stats = AdaptiveKeyStats()
        assertFalse(stats.add(0.9f, 0f))
        assertFalse(stats.add(Float.NaN, 0f))
        assertEquals(0, stats.samples)
        assertTrue(stats.add(0.1f, 0f))
        assertEquals(1, stats.samples)
    }

    @Test
    fun oldHabitsFade() {
        val stats = AdaptiveKeyStats()
        repeat(200) { stats.add(0.2f, 0f) }
        repeat(100) { stats.add(-0.2f, 0f) }
        assertTrue(stats.meanX < -0.15f, "mean should follow recent taps, was ${stats.meanX}")
    }

    @Test
    fun roundTripsThroughText() {
        val stats = AdaptiveKeyStats()
        repeat(30) { stats.add(0.12f, -0.05f) }
        val fields = stats.toFields().split('\t')
        val copy = assertNotNull(AdaptiveKeyStats.fromFields(fields[0], fields[1], fields[2]))
        assertEquals(stats.samples, copy.samples)
        assertEquals(stats.meanX, copy.meanX, 0.0001f)
        assertEquals(stats.meanY, copy.meanY, 0.0001f)
    }
}
