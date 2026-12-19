package de.fencednote.app

import org.junit.Assert.*
import org.junit.Test

class TrialManagerTest {

    @Test
    fun revokedOrExpiredStatus_locksImmediatelyEvenIfFutureDate() {
        val now = 1_700_000_000_000L
        val futureEnd = now + 30L * TrialManager.DAY_MS

        assertTrue(TrialManager.evaluateExpired("expired", futureEnd, now, now))
        assertTrue(TrialManager.evaluateExpired("canceled", futureEnd, now, now))
        assertEquals(0, TrialManager.computeRemainingDays("expired", futureEnd, now, now))
    }

    @Test
    fun activeAndTrialingSubscriptions_respectOnlineExpirationDate() {
        val now = 1_700_000_000_000L
        val pastEnd = now - 5_000L
        val futureEnd = now + 10L * TrialManager.DAY_MS

        assertTrue(TrialManager.evaluateExpired("active", pastEnd, now, now))
        assertEquals(0, TrialManager.computeRemainingDays("active", pastEnd, now, now))

        assertFalse(TrialManager.evaluateExpired("trialing", futureEnd, now - 20L * TrialManager.DAY_MS, now))
        assertEquals(10, TrialManager.computeRemainingDays("trialing", futureEnd, now - 20L * TrialManager.DAY_MS, now))
    }
}
