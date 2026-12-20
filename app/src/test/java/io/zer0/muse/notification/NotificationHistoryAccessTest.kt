package io.zer0.muse.notification

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationHistoryAccessTest {
    @Test fun permissionLossBeforeFirstBatchStopsReplayingTheOldTray() {
        val access = NotificationHistoryAccess()
        assertFalse(access.observe(true, 5))
        assertTrue(access.mayRecord(4))
        assertTrue(access.observe(false, 10))
        assertFalse(access.mayRecord(12))
        assertFalse(access.observe(false, 13))
        assertFalse(access.observe(true, 14))
        assertFalse(access.mayRecord(4))
        assertFalse(access.mayRecord(10))
        assertTrue(access.mayRecord(11))
        assertTrue(access.observe(false, 15))
        assertFalse(access.observe(true, 20))
        assertFalse(access.mayRecord(11))
        assertTrue(access.mayRecord(16))
    }

    @Test fun anOrdinaryDisconnectAndRepeatedDeniedReadsDoNotInventRevocations() {
        val access = NotificationHistoryAccess()
        assertFalse(access.observe(false, 100))
        assertFalse(access.observe(false, 200))
        assertFalse(access.observe(true, 300))
        assertFalse(access.observe(true, 400))
        assertTrue(access.mayRecord(50))
    }
}
