package org.fossify.messages.forwarding

import org.junit.Assert.assertFalse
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
}
