// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TouchAdaptationTest {
    // keys are 100 x 100, J is centered at (150, 150), SPACE at (350, 350)
    private val j = 106
    private val space = 32

    private fun tapJ(dx: Float, dy: Float, now: Long) =
        TouchAdaptation.recordTap(j, 150f, 150f, 100f, 100f, 150f + dx, 150f + dy, now)

    private fun tapSpace(dx: Float, dy: Float, now: Long) =
        TouchAdaptation.recordTap(space, 350f, 350f, 100f, 100f, 350f + dx, 350f + dy, now)

    @Before
    fun setUp() = TouchAdaptation.resetForTest()

    @After
    fun tearDown() = TouchAdaptation.resetForTest(false)

    @Test
    fun `first taps are averaged`() {
        TouchAdaptation.update(97, 0.10f, -0.10f)
        TouchAdaptation.update(97, 0.20f, 0.0f)
        val s = TouchAdaptation.statFor(97)!!
        assertEquals(0.15f, s.dx, 1e-5f)
        assertEquals(-0.05f, s.dy, 1e-5f)
        assertEquals(2, s.n)
    }

    @Test
    fun `offset is limited`() {
        repeat(200) { TouchAdaptation.update(97, 0.5f, -0.5f) }
        val s = TouchAdaptation.statFor(97)!!
        assertEquals(TouchAdaptation.MAX_OFFSET, s.dx, 1e-5f)
        assertEquals(-TouchAdaptation.MAX_OFFSET, s.dy, 1e-5f)
    }

    @Test
    fun `a single far tap counts as at most half a key`() {
        TouchAdaptation.update(97, 5f, -5f)
        val s = TouchAdaptation.statFor(97)!!
        assertEquals(TouchAdaptation.MAX_OFFSET, s.dx, 1e-5f) // 0.5 clamped to the offset limit
    }

    @Test
    fun `later taps move the average slowly`() {
        repeat(100) { TouchAdaptation.update(97, 0.1f, 0f) }
        TouchAdaptation.update(97, -0.4f, 0f)
        assertTrue(TouchAdaptation.statFor(97)!!.dx > 0.07f)
    }

    @Test
    fun `serialize and parse round trip`() {
        TouchAdaptation.update(97, 0.1f, -0.2f)
        TouchAdaptation.update(98, -0.05f, 0.02f)
        val parsed = TouchAdaptation.parse(
            TouchAdaptation.serialize(mapOf(97 to TouchAdaptation.statFor(97)!!, 98 to TouchAdaptation.statFor(98)!!))
        )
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
        assertEquals(TouchAdaptation.MAX_OFFSET, parsed[98]!!.dx, 1e-5f)
        assertEquals(-TouchAdaptation.MAX_OFFSET, parsed[98]!!.dy, 1e-5f)
    }

    @Test
    fun `a tap is counted when the next key is pressed`() {
        tapJ(10f, 0f, 0)
        assertNull(TouchAdaptation.statFor(j)) // could still be deleted
        tapSpace(0f, 0f, 500)
        assertEquals(1, TouchAdaptation.statFor(j)!!.n)
        assertEquals(0.1f, TouchAdaptation.statFor(j)!!.dx, 1e-5f)
    }

    @Test
    fun `a deleted tap is not counted for the wrong key`() {
        tapJ(0f, -40f, 0) // meant for something above
        TouchAdaptation.onDelete(300)
        tapSpace(0f, 0f, 600) // the J was far from space, so it can't have been meant for it
        assertNull(TouchAdaptation.statFor(j))
    }

    @Test
    fun `a deleted tap is counted for the key that is typed instead`() {
        // the user taps the space key, but low and to the right so J gets it ...
        TouchAdaptation.recordTap(j, 150f, 150f, 100f, 100f, 190f, 195f, 0)
        TouchAdaptation.onDelete(400)
        // ... deletes it and taps space, with the space hex in reach of the first tap
        TouchAdaptation.recordTap(space, 230f, 250f, 100f, 100f, 230f, 250f, 900)
        assertNull(TouchAdaptation.statFor(j)) // J does not learn to grow over the space key
        val s = TouchAdaptation.statFor(space)!!
        assertEquals(1, s.n) // the deleted tap counts for space: it was up and to the left of the space hex center
        assertTrue(s.dx < 0f && s.dy < 0f)
    }

    @Test
    fun `a delete long after the tap is not a correction`() {
        tapJ(10f, 0f, 0)
        TouchAdaptation.onDelete(10_000)
        assertEquals(1, TouchAdaptation.statFor(j)!!.n)
    }

    @Test
    fun `retyping after a long pause does not credit the deleted tap`() {
        TouchAdaptation.recordTap(j, 150f, 150f, 100f, 100f, 190f, 195f, 0)
        TouchAdaptation.onDelete(400)
        TouchAdaptation.recordTap(space, 230f, 250f, 100f, 100f, 230f, 250f, 10_000)
        assertNull(TouchAdaptation.statFor(j))
        assertNull(TouchAdaptation.statFor(space)) // the tap itself is still pending
    }

    @Test
    fun `deleting and retyping the same key credits nothing`() {
        tapJ(30f, 30f, 0)
        TouchAdaptation.onDelete(300)
        tapJ(0f, 0f, 700)
        assertNull(TouchAdaptation.statFor(j)) // only the retyped tap is pending
    }

    @Test
    fun `nothing is learned while off`() {
        TouchAdaptation.resetForTest(false)
        tapJ(10f, 0f, 0)
        tapSpace(0f, 0f, 100)
        assertNull(TouchAdaptation.statFor(j))
    }
}
