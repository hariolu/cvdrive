package com.cvapp.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReachTest {
    private var now = 1_000_000L
    private val reach = Reach { now }
    private val minute = 60_000L

    private fun linkFor(ms: Long, useful: Boolean = true) {
        reach.linked()
        now += ms
        reach.lost(ms, useful)
    }

    @Test
    fun aShopStopIsLookedThrough() {
        reach.heard()
        linkFor(12 * minute)
        // Android says "gone" with every broken link, and nothing more if it hears the dongle right after.
        reach.gone()
        now += 5 * minute
        assertTrue("still looking after five minutes", reach.wanted)
        now += 2 * 60 * minute
        assertTrue("and after two hours", reach.wanted)
        now += 60 * minute
        assertFalse("and not for ever", reach.wanted)
        assertFalse(reach.stoppedByHand)
    }

    @Test
    fun aTruckPassedByIsLetGo() {
        reach.heard()
        assertTrue(reach.wanted)
        reach.gone()
        assertFalse("never linked: Android's word is enough", reach.wanted)
        assertFalse(reach.stoppedByHand)
        reach.heard()
        assertTrue(reach.wanted)
    }

    @Test
    fun theLinkItselfIsNeverLetGo() {
        reach.heard()
        reach.linked()
        now += 20 * 60 * minute
        reach.gone()
        assertTrue("a dongle that is connected does not advertise", reach.wanted)
    }

    @Test
    fun stopIsStop() {
        reach.asked()
        reach.linked()
        reach.stopped()
        assertFalse("at once, not when the link has closed", reach.wanted)
        assertTrue("and the app does not wake itself again", reach.stoppedByHand)
        reach.dropped()
        assertFalse(reach.wanted)
        reach.asked()
        now += 24 * 60 * minute
        assertTrue("started by hand: until stopped by hand", reach.wanted)
    }

    @Test
    fun triesInTurnsThenWaits() {
        reach.heard()
        assertEquals(Reach.Attempt(false, Reach.DIRECT_MS), reach.next())
        assertEquals(Reach.Attempt(true, Reach.EAGER_WAIT_MS), reach.next())
        assertFalse(reach.next().background)
        now += Reach.EAGER_MS
        assertEquals("later nearly all of it in the background", Reach.Attempt(true, Reach.WAIT_MS), reach.next())
        reach.heard()
        assertFalse("heard again: straight away", reach.next().background)
    }

    @Test
    fun theEdgeOfReachIsNotHammered() {
        reach.heard()
        linkFor(12 * minute)
        assertEquals(Reach.PAUSE_MS, reach.pause())
        val pauses = (1..6).map { linkFor(5_000, useful = false); reach.pause() }
        assertEquals(listOf(4_000L, 8_000L, 16_000L, 30_000L, 30_000L, 30_000L), pauses)
        linkFor(5_000, useful = true)
        assertEquals("the ECU answered: quick again", Reach.PAUSE_MS, reach.pause())
    }

    @Test
    fun goesOnAfterTheProcessWasEnded() {
        reach.resumed()
        reach.gone()
        now += 60 * minute
        assertTrue(reach.wanted)
    }
}
