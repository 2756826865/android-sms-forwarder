package org.fossify.messages.helpers

import android.content.Context
import org.fossify.messages.autofill.VerificationCodeExtractor
import org.fossify.messages.extensions.config
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.extensions.moveMessageToRecycleBin
import org.fossify.messages.extensions.deleteMessage
import java.util.concurrent.TimeUnit

/**
 * Periodically archives/cleans expired OTP verification SMS older than `autoCleanExpiredOtpDays`
 * (when enabled by user, > 0 days).
 *
 * Financial & Personal Message Safety Guard:
 * Only cleans messages that:
 * 1. Are normal incoming inbox SMS older than `days` days;
 * 2. Contain a recognized OTP verification code AND explicit OTP keywords (`验证码` / `校验码` / `动态码` / `verification code`);
 * 3. Do NOT contain financial/billing/express keywords (`余额`, `账单`, `消费`, `支出`, `入账`, `取件`, `快递`).
 * By default moves to Recycle Bin (`moveMessageToRecycleBin`) when `useRecycleBin` is enabled so nothing is unrecoverably lost!
 */
object ExpiredOtpCleaner {
    private const val PREFS_NAME = "expired_otp_cleaner_state"
    private const val KEY_LAST_RUN_MS = "last_run_ms"
    private const val MIN_INTERVAL_MS = 12 * 3600_000L

    private val OTP_CONTEXT_WORDS = listOf("验证码", "校验码", "动态码", "verification", "otp", "passcode")
    private val PROTECTED_WORDS = listOf(
        "余额", "账单", "消费", "支出", "入账", "转账", "还款",
        "快递", "取件", "驿站", "丰巢",
        "预订", "预约", "酒店", "航班", "机票", "车次", "取票", "核销", "提货", "订单", "初始密码", "服务密码",
    )

    internal fun isSafeExpiredOtpCandidate(
        body: String,
        messageDateSec: Int,
        cutoffSec: Int,
    ): Boolean {
        if (messageDateSec <= 0 || messageDateSec > cutoffSec) return false
        if (OTP_CONTEXT_WORDS.none { body.contains(it, ignoreCase = true) }) return false
        if (PROTECTED_WORDS.any { body.contains(it, ignoreCase = true) }) return false
        return !VerificationCodeExtractor.extractCode(body).isNullOrBlank()
    }

    fun runIfDue(context: Context, force: Boolean = false): Int {
        val appContext = context.applicationContext
        val days = appContext.config.autoCleanExpiredOtpDays
        if (!force && days <= 0) return 0
        val effectiveDays = if (days > 0) days else 7
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - prefs.getLong(KEY_LAST_RUN_MS, 0L) < MIN_INTERVAL_MS) {
            return 0
        }
        prefs.edit().putLong(KEY_LAST_RUN_MS, nowMs).apply()

        val cutoffSec = ((nowMs - TimeUnit.DAYS.toMillis(effectiveDays.toLong())) / 1000L).toInt()
        val candidates = runCatching {
            appContext.messagesDB.getReadExpiredInboxSmsCandidates(cutoffSeconds = cutoffSec, limit = 400)
                .filter { msg ->
                    msg.read && !msg.isScheduled && msg.isReceivedMessage() &&
                        isSafeExpiredOtpCandidate(msg.body, msg.date, cutoffSec)
                }
                .take(200)
        }.getOrDefault(emptyList())

        if (candidates.isEmpty()) return 0
        val useTrash = appContext.config.useRecycleBin
        var cleaned = 0
        for (msg in candidates) {
            runCatching {
                if (useTrash) {
                    appContext.moveMessageToRecycleBin(msg.id)
                } else {
                    appContext.deleteMessage(msg.id, msg.isMMS)
                }
                cleaned++
            }
        }
        if (cleaned > 0) {
            refreshConversations()
        }
        return cleaned
    }
}
