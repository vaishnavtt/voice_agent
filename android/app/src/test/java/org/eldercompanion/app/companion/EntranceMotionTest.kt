package org.eldercompanion.app.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EntranceMotionTest {
    @Test fun alternatesFeetAndKeepsOneFootPlanted() {
        val steps = (0 until WALK_MILLIS.toInt() step 20).map { arrivalAt(it.toLong()) }
        assertTrue(steps.any { it.leftLift > .5f && it.rightLift == 0f })
        assertTrue(steps.any { it.rightLift > .5f && it.leftLift == 0f })
        assertTrue(steps.all { it.leftLift == 0f || it.rightLift == 0f })
        assertTrue(steps.any { it.stride > .5f })
        assertTrue(steps.any { it.stride < -.5f })
    }

    @Test fun perspectiveDeceleratesIntoTheGreetingAndRest() {
        val points = (0..25).map { arrivalAt(it * 100L).approach }
        assertTrue(points.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(points.last() - points[24] < points[13] - points[12])
        val greeting = arrivalAt(WALK_MILLIS + 420)
        assertEquals(ArrivalPhase.GREETING, greeting.phase)
        assertEquals(1f, greeting.approach, 0f)
        assertTrue(greeting.greeting > .9f)
        assertEquals(ArrivalPhase.ARRIVED, arrivalAt(ENTRANCE_MILLIS).phase)
    }

    @Test fun skippingAndFinishingAreStickyForASession() {
        val session = EntranceSession()
        assertFalse(session.finished)
        session.moveTo(1234)
        session.moveTo(10)
        assertEquals(1234L, session.elapsed)
        session.finish()
        session.moveTo(900)
        assertTrue(session.finished)
        assertFalse(EntranceSession().finished)
    }
}
