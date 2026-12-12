package org.fossify.messages.ui.compose.forwarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelEditTest {
    @Test fun rejectedOrThrowingWriteNeverTriggersLinkedChanges() {
        var links = 0
        assertEquals(ChannelEditOutcome.FAILED, commitChannelEdit({ false }) { links++ })
        assertEquals(ChannelEditOutcome.FAILED, commitChannelEdit({ error("unavailable") }) { links++ })
        assertEquals(0, links)
    }

    @Test fun committedWriteRunsLinkedChangesExactlyOnceInOrder() {
        val steps = mutableListOf<String>()
        val result = commitChannelEdit({ steps.add("commit") }) { steps.add("links") }
        assertEquals(ChannelEditOutcome.SAVED, result)
        assertEquals(listOf("commit", "links"), steps)
    }

    @Test fun linkFailureIsNotReportedAsFullSuccessOrRetriedAsANewInstance() {
        assertEquals(ChannelEditOutcome.PARTIAL, commitChannelEdit({ true }) { error("linked service") })
    }

    @Test fun groupStopsAtSixteenAndUnlocksAfterRemoval() {
        val members = (1..16).map { it.toString() }
        assertEquals(members, addGroupMember(members, "17"))
        assertEquals(members.drop(1), addGroupMember(members.drop(1), "2"))
        val replaced = addGroupMember(members.drop(1), "17")
        assertEquals(16, replaced.size)
        assertTrue("17" in replaced)
    }
}
