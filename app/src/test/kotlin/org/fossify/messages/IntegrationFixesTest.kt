package org.fossify.messages

import org.fossify.messages.forwarding.*
import org.fossify.messages.remote.runtime.RouteState
import org.fossify.messages.services.*
import org.fossify.messages.ui.compose.theme.GatewayAsset
import org.fossify.messages.ui.compose.theme.restoreAppearanceAssets
import org.junit.Assert.*
import org.junit.Test

class IntegrationFixesTest {
    @Test fun equalBodiesCannotMergeAcrossSendersOrSims() {
        assertFalse(sameSmsSource("1001", 1, "1002", 1))
        assertFalse(sameSmsSource("1001", 1, "1001", 2))
        assertFalse(sameSmsSource("1001", -1, "1001", 2))
        assertFalse(sameSmsSource("Bank A", 1, "Bank B", 1))
        assertTrue(sameSmsSource("+86 138-0000-0000", 1, "13800000000", 1))
    }

    @Test fun nearestMustBeUnambiguous() {
        assertNull(listOf(1L, 3L).uniqueNearest(2) { it })
        assertEquals(2L, listOf(1L, 3L, 2L).uniqueNearest(2) { it })
    }

    private val now = 900000L
    private val notices = (1..3).map { SmsNotice("source", "item $it", now - 3000 + it, false) }
    private fun batch(items: List<SmsNotice>) = freshSmsBatch(items, now, now, 300000L)

    @Test fun burstAndRepeatedEntries() {
        assertEquals(notices, batch(notices + notices.last()))
        assertEquals(15, batch((1..15).map { notices.first().copy(body = "message $it") }).size)
    }

    @Test fun noOutgoingOrConversationHistory() {
        val reply = notices.last().copy(outgoing = true)
        assertTrue(batch(notices + reply).isEmpty())
        assertEquals(notices, batch(notices + reply + notices))
        assertTrue(batch(listOf(notices.first().copy(timestamp = now - 60000))).isEmpty())
        assertTrue(freshSmsBatch(notices, now - 400000, now, 300000).isEmpty())
    }

    @Test fun noEmptyOrUndatedEntries() {
        val first = notices.first()
        assertTrue(batch(listOf(first.copy(timestamp = 0), first.copy(body = " "), first.copy(sender = ""))).isEmpty())
    }

    @Test fun sameWifiValidationRecoveryWakesOnce() {
        val state = RouteState<String>()
        state.reset("wifi", true)
        assertFalse(state.observe("wifi", true))
        assertFalse(state.observe("cell", false))
        assertTrue(state.observe("wifi", false))
        assertFalse(state.settle("wifi", false))
        assertTrue(state.observe("wifi", true))
        assertTrue(state.settle("wifi", true))
        assertFalse(state.settle("wifi", true))
    }

    @Test fun shortOutageAndHandover() {
        val state = RouteState<String>()
        state.reset("wifi", true)
        state.observe("wifi", false)
        state.observe("wifi", true)
        assertTrue(state.settle("wifi", true))
        assertTrue(state.settle("cell", true))
        assertFalse(state.settle(null, false))
        assertTrue(state.settle("wifi", false))
    }

    @Test fun rateLimitUsesSecondsAndServerClock() {
        assertEquals(now + 120000, retryDeadline("120", now))
        assertEquals(now + 120000, retryDeadline("Wed, 21 Oct 2015 07:30:00 GMT", now,
            "Wed, 21 Oct 2015 07:28:00 GMT"))
    }

    @Test fun malformedAndExpiredHeadersUseNormalBackoff() {
        listOf(null, "", "-1", "0", "oops", Long.MAX_VALUE.toString()).forEach {
            assertNull(retryDeadline(it, now))
        }
    }

    @Test fun cooldownOnlyForExplicitTransientFailures() {
        for (status in listOf(429, 503)) {
            val error = runCatching { ForwardingHttpClient.HttpTextResponse(status, "", now).checkCooldown() }.exceptionOrNull()
            assertEquals(now, (error as HttpRetryAfter).deadline)
            assertFalse(DeliveryFailurePolicy.isUnknown(error))
        }
        ForwardingHttpClient.HttpTextResponse(200, "", now).checkCooldown()
        ForwardingHttpClient.HttpTextResponse(401, "", now).checkCooldown()
    }

    @Test fun localOutcomeDistinguishesWriteFailuresFromRefreshFailures() {
        assertEquals(LocalWrite.EXISTING, localWriteOutcome(true, { false }) { error("unexpected") })
        assertEquals(LocalWrite.INSERTED, localWriteOutcome(false, { false }) {})
        assertEquals(LocalWrite.FAILED, localWriteOutcome(false, { false }) { error("write") })
        assertEquals(LocalWrite.INSERTED, localWriteOutcome(false, { true }) { error("refresh") })
    }

    @Test fun waitingDoesNotConsumeDeliveryAttempts() {
        val row = ForwardingHistoryRecord("record", "work", "webhook", "", "", now, -1,
            ForwardingHistoryStore.STATUS_RETRY, 1, "", now, false, now + 120000)
        for (elapsed in listOf(10000, 30000, 70000, 119999)) assertTrue(row.waitingForServer(now + elapsed))
        assertFalse(row.waitingForServer(now + 120000))
        assertFalse(row.copy(status = ForwardingHistoryStore.STATUS_FAILED).waitingForServer(now))
        assertEquals(1, row.attempts)
    }

    private val revisions = mapOf("font_revision" to 11L, "wallpaper_revision" to 12L)
    @Test fun sameDeviceKeepsOnlyLocalRevisions() {
        val restored = restoreAppearanceAssets(mapOf("font" to "custom", "font_revision" to 99L), revisions) { true }
        assertEquals(revisions + ("font" to "custom"), restored)
    }

    @Test fun missingFontFallsBackWithoutDiscardingWallpaper() {
        val restored = restoreAppearanceAssets(mapOf("font" to "custom"), revisions) { it == GatewayAsset.WALLPAPER }
        assertEquals(mapOf("font" to "system", "wallpaper_revision" to 12L), restored)
        assertEquals(mapOf("font" to "system"), restoreAppearanceAssets(mapOf("font" to "custom"),
            emptyMap<String, Any>()) { true })
    }

    @Test fun delayedBurstsKeepDistinctIncomingEvents() {
        for (gap in listOf(1000L, 2000L, 5000L)) {
            val data = (0..14).map { SmsNotice("Shop", "item", now - gap * (14-it), false) }
            assertEquals(data, batch(data))
        }
        assertEquals(1, batch(listOf(notices.first().copy(timestamp = now - 30000L))).size)
        assertEquals(notices, batch(listOf(notices.first().copy(timestamp = now - 80000L)) + notices))
    }

    @Test fun expiryAndCapacityDoNotClearUnrelatedFingerprints() {
        val cache = NoticeWindow(2)
        assertTrue(cache.claim("short", now, 5000))
        assertTrue(cache.claim("long", now, 300000))
        assertFalse(cache.claim("short", now + 4999, 5000))
        assertTrue(cache.claim("short", now + 5000, 5000))
        assertTrue(cache.claim("third", now + 5100, 5000))
        assertFalse(cache.claim("short", now + 5200, 5000))
    }

    @Test fun observingRunningCannotBypassRetryAfter() {
        val row = ForwardingHistoryRecord("r", "w", "webhook", "", "", now, 1,
            "running", 1, "", now, false, now + 120000)
        assertTrue(row.waitingForServer(now + 10000))
        assertFalse(row.waitingForServer(now + 120000))
    }

    @Test fun distinctSenderNamesCannotConsumeEachOthersBroadcast() {
        val service = IncomingSmsService
        service.onSmsBroadcastReceived("test", "Shop A", "common", now, now, 1)
        assertTrue(service.claimNotificationSmsForward("common", now + 1, "Shop B", 1))
        assertFalse(service.claimNotificationSmsForward("common", now + 2, "Shop A", 1))
        service.releaseNotificationSmsForward("common", "Shop B", 1)
    }

    @Test fun localReplacementRejectsOtherSimDirectionAndMedia() {
        val real = org.fossify.messages.models.Message(42L, "note", 1, 0, arrayListOf(),
            1000, false, 2L, false, null, "Shop", "", "", 1)
        val local = real.copy(id = 8000000000001L, date = 1001)
        assertTrue(real.matchesLocalSms(local))
        assertFalse(real.matchesLocalSms(local.copy(subscriptionId = 2)))
        assertFalse(real.matchesLocalSms(local.copy(type = 2)))
        assertFalse(real.matchesLocalSms(local.copy(senderPhoneNumber = "Other")))
        assertFalse(real.matchesLocalSms(local.copy(isMMS = true)))
        assertFalse(real.matchesLocalSms(local.copy(isScheduled = true)))
        assertFalse(real.matchesLocalSms(local.copy(date = 1010)))
        assertNull(listOf(local, local.copy(id = local.id+1)).singleOrNull { real.matchesLocalSms(it) })
    }
}
