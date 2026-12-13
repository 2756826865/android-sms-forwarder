package org.fossify.messages.forwarding

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import org.fossify.messages.activities.ForwardingHistoryActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.fossify.messages.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ForwardingHistoryTraceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val store get() = ForwardingHistoryStore(context)

    @Test
    fun oneSmsGroupsItsRulesAndChannelsWithoutMatchingBodyOrShortIdPrefix() {
        val seed = System.currentTimeMillis()
        val owner = "sms-$seed"
        val first = store.registerQueued("$owner-rule1-action1", "qa-trace-a", "test", "original", seed, 1, false, "Invoices")
        val next = store.registerQueued("$owner-rule2-action2", "qa-trace-b", "test", "rendered", seed, 1, false, "Archives")
        store.registerQueued("${owner}9-rule1-action1", "qa-trace-other", "test", "original", seed, 1, false)
        store.registerQueued("$owner-other-sim", "qa-trace-other-sim", "test", "original", seed, 2, false)
        store.registerQueued("$owner-other-time", "qa-trace-other-time", "test", "original", seed + 1, 1, false)
        store.registerQueued("$owner-test", "qa-trace-test", "test", "original", seed, 1, true)
        val records = store.traceRecords(first)
        assertEquals(setOf(first, next), records.map { it.recordId }.toSet())
        assertEquals(setOf("Invoices", "Archives"), records.map { it.matchedRuleName }.toSet())
        assertTrue(records.all { ForwardingHistoryTrace.key(it) == ForwardingHistoryTrace.key(records.first()) })
    }

    @Test
    fun existingHistoryOwnerKeepsOriginalRuleNameThroughDuplicatesAndStatusUpdates() {
        val now = System.currentTimeMillis()
        val id = store.registerQueued("trace-duplicate-$now", "qa-trace", "", "", now, -1, false, "At receipt")
        assertEquals(id, store.registerQueued("trace-duplicate-$now", "qa-trace", "", "", now, -1, false, "Edited later"))
        store.markUnknown(id, "No acknowledgement")
        val record = requireNotNull(store.record(id))
        assertEquals("At receipt", record.matchedRuleName)
        assertEquals("No acknowledgement", record.detail)
        assertEquals(R.string.forward_trace_unknown, ForwardingHistoryTrace.outcome(record.status))
    }

    @Test
    fun notificationAndSmsEvidenceAreNotJoinedEvenWithIdenticalContent() {
        val now = System.currentTimeMillis()
        val a = store.registerQueued("sms-notify-$now-0123456789abcdef-1-rule-action", "qa-a", "same", "same", now, 1, false)
        val b = store.registerQueued("sms-$now-rule-action", "qa-b", "same", "same", now, 1, false)
        val n = store.traceRecords(a).single()
        val s = store.traceRecords(b).single()
        assertEquals(R.string.forward_trace_notification_source, ForwardingHistoryTrace.source(n))
        assertEquals(R.string.forward_trace_sms_source, ForwardingHistoryTrace.source(s))
        assertEquals(a, n.recordId)
        assertEquals(b, s.recordId)
    }

    @Test
    fun historyCardCanOpenTheTraceWithoutSending() {
        val now = System.currentTimeMillis()
        val id = store.registerQueued("trace-ui-$now", "qa-trace-ui", "trace example", "", now, -1, true, "QA rule")
        store.markSuccess(id, "Test fixture; no send")
        ActivityScenario.launch(ForwardingHistoryActivity::class.java).use { scenario ->
            val deadline = SystemClock.uptimeMillis() + 8_000
            var clicked = false
            while (!clicked && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity { page ->
                    val list = page.findViewById<ViewGroup>(R.id.forwarding_history_list)
                    for (i in 0 until list.childCount) {
                        val card = list.getChildAt(i) as? ViewGroup ?: continue
                        val sender = card.getChildAt(0) as? android.widget.TextView ?: continue
                        if (sender.text.toString() != "测试消息") continue
                        val button = findTraceButton(card, page.getString(R.string.forward_trace_open)) ?: continue
                        if (walkText(card).none { it.contains("Test fixture; no send") }) continue
                        clicked = button.performClick()
                        break
                    }
                }
                if (!clicked) SystemClock.sleep(50)
            }
            assertTrue("Forwarding history trace button was not opened", clicked)
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            val dialogDeadline = SystemClock.uptimeMillis() + 8_000
            var rendered = false
            while (!rendered && SystemClock.uptimeMillis() < dialogDeadline) {
                rendered = containsTraceText(automation.rootInActiveWindow)
                if (!rendered) SystemClock.sleep(50)
            }
            assertTrue("Trace did not render the recorded rule and channel outcome", rendered)
        }
        assertEquals(ForwardingHistoryStore.STATUS_SUCCESS, store.record(id)?.status)
    }

    private fun containsTraceText(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val text = node.text?.toString().orEmpty()
        if (text.contains("QA rule") && text.contains("Test fixture; no send")) return true
        for (i in 0 until node.childCount) if (containsTraceText(node.getChild(i))) return true
        return false
    }

    private fun findTraceButton(view: View, label: String): Button? {
        if (view is Button && view.text.toString() == label) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            findTraceButton(view.getChildAt(i), label)?.let { return it }
        }
        return null
    }

    private fun walkText(view: View): Sequence<String> = sequence {
        if (view is android.widget.TextView) yield(view.text.toString())
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(walkText(view.getChildAt(i)))
    }

    @Test
    fun queueFailureAndUnconfirmedResultsKeepDifferentLabels() {
        assertEquals(R.string.forward_trace_skipped, ForwardingHistoryTrace.outcome(ForwardingHistoryStore.STATUS_SKIPPED))
        assertEquals(R.string.forward_trace_failed, ForwardingHistoryTrace.outcome(ForwardingHistoryStore.STATUS_FAILED))
        assertEquals(R.string.forward_trace_unknown, ForwardingHistoryTrace.outcome(ForwardingHistoryStore.STATUS_UNKNOWN))
        assertEquals(R.string.forward_trace_accepted, ForwardingHistoryTrace.outcome(ForwardingHistoryStore.STATUS_SUCCESS))
        assertEquals(R.string.forward_trace_queued, ForwardingHistoryTrace.outcome(ForwardingHistoryStore.STATUS_QUEUED))
        assertEquals(R.string.forward_trace_unknown, ForwardingHistoryTrace.outcome("future-unrecognized-status"))
        assertTrue(store.traceRecords("not-a-record").isEmpty())
    }
}
