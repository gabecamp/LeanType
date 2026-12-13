// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchAdaptationTest {
    @After
    fun tearDown() = TouchAdaptation.clearForTest()

    @Test
    fun `first taps are averaged`() {
        TouchAdaptation.clearForTest()
        TouchAdaptation.update(97, 0.10f, -0.10f)
        TouchAdaptation.update(97, 0.20f, 0.0f)
        val s = TouchAdaptation.statFor(97)!!
        assertEquals(0.15f, s.dx, 1e-5f)
        assertEquals(-0.05f, s.dy, 1e-5f)
        assertEquals(2, s.n)
    }

    @Test
    fun `offset is limited`() {
        TouchAdaptation.clearForTest()
        repeat(200) { TouchAdaptation.update(97, 0.5f, -0.5f) }
        val s = TouchAdaptation.statFor(97)!!
        assertEquals(TouchAdaptation.MAX_OFFSET, s.dx, 1e-5f)
        assertEquals(-TouchAdaptation.MAX_OFFSET, s.dy, 1e-5f)
    }

    @Test
    fun `later taps move the average slowly`() {
        TouchAdaptation.clearForTest()
        repeat(100) { TouchAdaptation.update(97, 0.1f, 0f) }
        TouchAdaptation.update(97, -0.4f, 0f)
        val s = TouchAdaptation.statFor(97)!!
        // one stray tap moves it by at most 5% of the difference
        assertTrue(s.dx > 0.07f)
    }

    @Test
    fun `landscape and portrait are separate`() {
        TouchAdaptation.clearForTest()
        TouchAdaptation.update(97, 0.1f, 0f)
        TouchAdaptation.update(97 or (1 shl 30), -0.1f, 0f)
        assertEquals(0.1f, TouchAdaptation.statFor(97)!!.dx, 1e-5f)
        assertEquals(-0.1f, TouchAdaptation.statFor(97 or (1 shl 30))!!.dx, 1e-5f)
    }

    @Test
    fun `serialize and parse round trip`() {
        TouchAdaptation.clearForTest()
        TouchAdaptation.update(97, 0.1f, -0.2f)
        TouchAdaptation.update(98, -0.05f, 0.02f)
        val text = TouchAdaptation.serialize(mapOf(97 to TouchAdaptation.statFor(97)!!, 98 to TouchAdaptation.statFor(98)!!))
        val parsed = TouchAdaptation.parse(text)
        assertEquals(2, parsed.size)
        assertEquals(0.1f, parsed[97]!!.dx, 1e-5f)
        assertEquals(-0.2f, parsed[97]!!.dy, 1e-5f)
        assertEquals(1, parsed[98]!!.n)
    }

    @Test
    fun `parse ignores garbage`() {
        assertTrue(TouchAdaptation.parse(null).isEmpty())
        assertTrue(TouchAdaptation.parse("").isEmpty())
        val parsed = TouchAdaptation.parse("x,1,2,3;97,0.1,0.2;97,9.0,NaN,5;98,5.0,-5.0,40")
        assertEquals(1, parsed.size)
        assertNull(parsed[97])
        assertNotNull(parsed[98])
        // values are clamped on load
        assertEquals(TouchAdaptation.MAX_OFFSET, parsed[98]!!.dx, 1e-5f)
        assertEquals(-TouchAdaptation.MAX_OFFSET, parsed[98]!!.dy, 1e-5f)
    }
}
