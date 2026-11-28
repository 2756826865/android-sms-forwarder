package org.fossify.messages.helpers

import android.content.Context
import org.fossify.messages.autofill.VerificationCodeExtractor
import org.fossify.messages.extensions.config
import org.fossify.messages.extensions.deleteMessage
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.extensions.moveMessageToRecycleBin
import org.fossify.messages.extensions.updateLastConversationMessage
import java.util.concurrent.TimeUnit

/**
 * Periodically archives/cleans expired OTP verification SMS older than `autoCleanExpiredOtpDays`
 * (when enabled by user, > 0 days).
 *
 * Financial & Personal Message Safety Guard:
 * Only cleans messages that:
 * 1. Are normal incoming inbox SMS older than `days` days;
 * 2. Contain a recognized OTP verification code AND explicit OTP keywords (`验证码` / `校验码` / `动态码` / `verification code`);
 * 3. Do NOT contain financial/billing/travel/express keywords (`余额`, `账单`, `消费`, `支出`, `入账`, `取件`, `快递`, `booking`, `balance`, etc.).
 * By default moves to Recycle Bin (`moveMessageToRecycleBin`) when `useRecycleBin` is enabled so nothing is unrecoverably lost!
 */
object ExpiredOtpCleaner {
    private const val PREFS_NAME = "expired_otp_cleaner_state"
    private const val KEY_LAST_RUN_MS = "last_run_ms"
    private const val MIN_INTERVAL_MS = 12 * 3600_000L

    private val OTP_CONTEXT_WORDS = listOf(
        "验证码", "校验码", "动态码", "动态密码",
        "驗證碼", "認證碼", "校驗碼", "一次性密碼", "動態密碼",
        "認証コード", "認証番号", "ワンタイムパスワード",
        "인증번호", "인증코드",
        "verification", "otp", "passcode", "código", "codigo", "codice", "bestätigungscode", "код подтверждения"
    )
    private val PROTECTED_WORDS = listOf(
        // 简体中文账务/物流/出行
        "余额", "账单", "消费", "支出", "入账", "转账", "还款",
        "快递", "取件", "驿站", "丰巢",
        "预订", "预约", "酒店", "航班", "机票", "车次", "取票", "核销", "提货", "订单", "初始密码", "服务密码",
        // 繁体中文账务/物流/出行
        "餘額", "帳單", "消費", "轉帳", "還款", "結餘", "款項", "簽帳",
        "快遞", "驛站",
        "預訂", "預約", "飯店", "旅館", "機票", "車次", "核銷", "提貨", "訂單", "初始密碼", "服務密碼",
        // 英文账务/物流/出行
        "balance", "payment", "amount", "spent", "charged", "invoice", "statement",
        "usd", "eur", "gbp", "hkd", "jpy",
        "booking", "reservation", "hotel", "flight", "ticket", "order", "delivery", "parcel", "pickup",
        // 日文账务/物流/出行
        "残高", "請求", "予約", "ホテル", "注文", "配送",
        // 韩文账务/物流/出行
        "잔액", "결제", "예약", "호텔", "항공", "주문", "배송",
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
                    !msg.isMMS && msg.read && !msg.isScheduled && msg.isReceivedMessage() &&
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
                    appContext.updateLastConversationMessage(msg.threadId)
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
