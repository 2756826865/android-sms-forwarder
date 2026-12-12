package org.fossify.messages.forwarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseWindowsTest {
    @Test fun restartAndDelayedScanRememberOnlyTheOriginalInterval() {
        val state = PauseWindows(null).apply { open(1000, 2000) }
        val restarted = PauseWindows(state.encode())
        assertFalse(restarted.contains(999))
        assertTrue(restarted.contains(1000))
        assertTrue(restarted.contains(1999))
        assertFalse(restarted.contains(2000))
    }

    @Test fun earlyResumeAndSecondPauseLeaveGapOpen() {
        val state = PauseWindows(null).apply {
            open(1000, 2000)
            close(1200)
            open(1400, 2200)
        }
        val restarted = PauseWindows(state.encode())
        assertTrue(restarted.contains(1100))
        assertFalse(restarted.contains(1200))
        assertFalse(restarted.contains(1399))
        assertTrue(restarted.contains(1400))
    }

    @Test fun extendingPauseDoesNotReleaseTheFirstWindow() {
        val state = PauseWindows(null).apply { open(100, 300); open(200, 400) }
        assertTrue(state.contains(110))
        assertTrue(state.contains(310))
        assertFalse(state.contains(400))
    }

    @Test fun compactedWindowsCannotBeReplayed() {
        val state = PauseWindows(null)
        repeat(300) { state.open(it * 10L, it * 10L + 5) }
        val restarted = PauseWindows(state.encode())
        assertTrue(restarted.contains(1L))
        assertFalse(restarted.contains(2999L))
    }

    @Test fun olderAdmittedSmsWaitsButPausedSmsNeverReplays() {
        val windows = PauseWindows(null).apply { open(1000, 2000) }
        assertEquals(SmsDispatchGate.Action.WAIT, SmsDispatchGate.decide(windows, 999, true))
        assertEquals(SmsDispatchGate.Action.SKIP, SmsDispatchGate.decide(windows, 1000, true))
        assertEquals(SmsDispatchGate.Action.PROCEED, SmsDispatchGate.decide(windows, 999, false))
        assertEquals(SmsDispatchGate.Action.SKIP, SmsDispatchGate.decide(windows, 1999, false))
        assertEquals(SmsDispatchGate.Action.PROCEED, SmsDispatchGate.decide(windows, 2000, false))
    }

    @Test fun gateIncludesBackupAndExcludesManualTestAndNonSmsWork() {
        val source = "worker:sms-123:1000"
        assertEquals("sms-123-step-0", SmsDispatchGate.automaticWork("sms-123-step-0", source, false, false))
        assertEquals("sms-123", SmsDispatchGate.automaticWork("fallback-abc", source, false, false))
        assertNull(SmsDispatchGate.automaticWork("manual-retry-123", source, false, false))
        assertNull(SmsDispatchGate.automaticWork("sms-123", source, true, false))
        assertNull(SmsDispatchGate.automaticWork("sms-123", source, false, true))
        assertNull(SmsDispatchGate.automaticWork("call-123", "worker:call-123:1000", false, false))
    }

    @Test fun queueVetoLookupUsesOnlyExactPrefixes() {
        assertEquals(listOf("sms-123", "sms-123-new", "sms-123-new-channel"),
            SmsDispatchGate.ownerCandidates("sms-123-new-channel"))
        assertFalse("sms-1" in SmsDispatchGate.ownerCandidates("sms-10"))
        assertTrue(SmsDispatchGate.ownerCandidates("sms-7-" + "-x".repeat(1000)).size <= 9)
    }
}
