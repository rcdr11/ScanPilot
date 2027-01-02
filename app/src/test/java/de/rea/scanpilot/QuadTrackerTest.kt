package de.rea.scanpilot

import de.rea.scanpilot.imaging.Pt
import de.rea.scanpilot.imaging.Quad
import de.rea.scanpilot.imaging.QuadTracker
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuadTrackerTest {
    private val random = Random(7)

    private fun page(dx: Float = 0f, noise: Float = 0f): Quad {
        fun p(x: Float, y: Float) = Pt(x + dx + (random.nextFloat() - 0.5f) * 2 * noise, y + (random.nextFloat() - 0.5f) * 2 * noise)
        return Quad(p(0.2f, 0.2f), p(0.7f, 0.2f), p(0.7f, 0.8f), p(0.2f, 0.8f))
    }

    @Test
    fun jitteringDetectionLeavesFrameStill() {
        val tracker = QuadTracker()
        repeat(25) { tracker.update(page(noise = 0.012f)) }
        repeat(300) {
            val before = tracker.shown!!
            assertEquals(QuadTracker.State.STEADY, tracker.update(page(noise = 0.012f)))
            // Ein Tausendstel der Bildbreite ist auf dem Handy etwa ein Pixel.
            assertTrue(tracker.shown!!.maxDistance(before) < 0.001f)
            assertTrue(tracker.shown!!.maxDistance(page()) < 0.01f)
        }
    }

    @Test
    fun frameFollowsMovementAndSettles() {
        val tracker = QuadTracker()
        repeat(5) { tracker.update(page()) }
        repeat(12) { tracker.update(page(dx = it * 0.01f)) }
        repeat(20) { tracker.update(page(dx = 0.11f)) }
        assertTrue(tracker.shown!!.maxDistance(page(dx = 0.11f)) < 0.01f)
        assertEquals(QuadTracker.State.STEADY, tracker.update(page(dx = 0.11f)))
    }

    @Test
    fun frameKeepsUpWhileMoving() {
        val tracker = QuadTracker()
        repeat(10) { tracker.update(page()) }
        repeat(20) { tracker.update(page(dx = it * 0.01f)) }
        assertTrue(tracker.shown!!.maxDistance(page(dx = 0.19f)) < 0.05f)
    }

    @Test
    fun shortDropoutsAndOutliersAreIgnored() {
        val tracker = QuadTracker()
        repeat(10) { tracker.update(page()) }
        val before = tracker.shown
        repeat(2) { assertEquals(QuadTracker.State.STEADY, tracker.update(null)) }
        assertEquals(QuadTracker.State.STEADY, tracker.update(Quad.FULL))
        tracker.update(page())
        assertEquals(before, tracker.shown)
    }

    @Test
    fun removedAndNewSheetAreReported() {
        val tracker = QuadTracker()
        repeat(10) { tracker.update(page()) }
        val states = List(6) { tracker.update(page(dx = 0.25f)) }
        assertEquals(QuadTracker.State.JUMPED, states.last())
        assertNotNull(tracker.shown)
        repeat(4) { tracker.update(null) }
        assertNull(tracker.shown)
        assertEquals(QuadTracker.State.LOST, tracker.update(null))
    }
}
