package org.fossify.messages.forwarding

import android.content.Context
import android.content.SharedPreferences
import org.fossify.messages.autofill.VerificationCodeExtractor
import java.util.concurrent.TimeUnit

/**
 * Automatic failover to `SMS_DIRECT` when all network channels fail terminally (e.g. "Fake Wi-Fi" where router/ISP
 * upstream is dead while Wi-Fi remains connected, so standard "offline-only" SMS direct never fires).
 *
 * Strict Billing Safety Guards:
 * 1. Off by default (`smsDirectNetworkFailoverEnabled = false`).
 * 2. Never fires on `STATUS_UNKNOWN` (where a network request may have already been accepted) or on test messages.
 * 3. By default (`smsDirectFailoverOtpOnly = true`), only fires if the incoming SMS contains an extracted OTP code.
 * 4. Enforces a hard daily cap (`smsDirectFailoverDailyLimit`, default 5/day) + per-SMS unique idempotency (`failover_<baseKey>`),
 *    so even if 5 different network channels fail for the same incoming SMS, AT MOST ONE fallback SMS is ever sent!
 */
object NetworkFailoverSmsDirect {
    private const val PREFS_NAME = "network_failover_sms_state"
    private const val KEY_DAY = "budget_day"
    private const val KEY_COUNT = "budget_count"
    private const val KEY_CLAIMED_PREFIX = "claimed_"

    private val ROOT_SMS_KEY_REGEX = Regex(
        "^(sms-minimal-[a-f0-9]{16,64}|sms-notify-\\d+-[a-f0-9]{8,32}-\\d+|sms-\\d+)(?=-|$)"
    )

    /**
     * Extracts the canonical root SMS key ONLY for genuine incoming SMS work IDs (`sms-<id>`, `sms-minimal-<sha256>`,
     * `sms-notify-<ts>-<hash>-<seq>`). Returns `null` for app notifications (`notify-...`), MMS (`mms-...`),
     * keep-number (`keep-num-...`), calls, hardware alerts, or existing `-netfailover` tasks!
     */
    fun baseSmsKey(workId: String): String? {
        val trimmed = workId.trim()
        if (!trimmed.startsWith("sms-") || trimmed.contains("-netfailover")) return null
        return ROOT_SMS_KEY_REGEX.find(trimmed)?.groupValues?.get(1)
    }

    internal fun tryClaimFailover(
        prefs: SharedPreferences,
        enabled: Boolean,
        otpOnly: Boolean,
        dailyLimit: Int,
        rawSmsBody: String,
        baseKey: String,
        dayKey: String,
        nowMs: Long,
    ): Boolean {
        if (!enabled || baseKey.isBlank() || dailyLimit <= 0) return false
        if (otpOnly && VerificationCodeExtractor.extractCode(rawSmsBody).isNullOrBlank()) {
            return false
        }
        synchronized(this) {
            val claimKey = "$KEY_CLAIMED_PREFIX$baseKey"
            if (prefs.contains(claimKey)) return false
            val currentDay = prefs.getString(KEY_DAY, "").orEmpty()
            val usedToday = if (currentDay == dayKey) prefs.getInt(KEY_COUNT, 0) else 0
            if (usedToday >= dailyLimit) return false

            val editor = prefs.edit()
            if (prefs.all.size > 250) {
                val cutoff = nowMs - TimeUnit.DAYS.toMillis(2)
                prefs.all.forEach { (k, v) ->
                    if (k.startsWith(KEY_CLAIMED_PREFIX) && v is Long && v < cutoff) {
                        editor.remove(k)
                    }
                }
            }
            editor.putString(KEY_DAY, dayKey)
                .putInt(KEY_COUNT, usedToday + 1)
                .putLong(claimKey, nowMs)
            return editor.commit()
        }
    }

    fun triggerIfEligible(
        context: Context,
        workId: String,
        currentHistoryRecordId: String = "",
        sender: String,
        rawSmsBody: String,
        receivedAt: Long,
        subscriptionId: Int,
        threadId: Long,
        originalSim: ForwardingSimSnapshot?,
        isTest: Boolean,
    ): Boolean {
        if (isTest || workId.isBlank() || rawSmsBody.isBlank()) return false
        val baseKey = baseSmsKey(workId) ?: return false

        val appContext = context.applicationContext
        if (ForwardingPauseController.isPaused(appContext)) return false
        val multiCfg = MultiForwardConfig(appContext)
        if (!multiCfg.smsDirectNetworkFailoverEnabled) return false

        val smsDirectInstance = multiCfg.channelInstances().firstOrNull {
            it.enabled && it.channelType == ForwardingChannels.SMS_DIRECT && it.hasDispatchConfiguration()
        }
        val legacyAllowed = ForwardingChannels.SMS_DIRECT !in multiCfg.managedLegacyChannelTypes()
        val legacyPhone = if (legacyAllowed && multiCfg.smsDirectEnabled) multiCfg.smsDirectPhone().trim() else ""
        val targetPhone = smsDirectInstance?.optString("phone")?.trim().orEmpty().ifBlank { legacyPhone }
        if (targetPhone.isBlank()) return false

        // Pre-validate echo/self-loop BEFORE claiming daily budget
        val ownNumbers = runCatching {
            buildSet {
                add(multiCfg.simOneNumber)
                add(multiCfg.simTwoNumber)
                originalSim?.receiverNumber?.let(::add)
                org.fossify.messages.messaging.SubscriptionResolver.getActiveSubscriptionSnapshots(appContext)
                    .forEach { add(it.number) }
            }
        }.getOrDefault(emptySet())
        if (SmsDirectBillingPolicy.isSelfNumber(targetPhone, ownNumbers) ||
            SmsDirectBillingPolicy.isEcho(sender, targetPhone) ||
            SmsDirectBillingPolicy.isForwardedLoopContent(rawSmsBody) ||
            SmsDirectSendGuard.isRecentOutboundLoop(
                incomingBody = rawSmsBody,
                rawIncomingBodyHash = SmsDirectSendGuard.bodyHash(rawSmsBody),
            )
        ) {
            return false
        }

        // Only fail over when NO other channel for the same SMS succeeded or is still active/queued/unknown
        if (ForwardingHistoryStore(appContext).hasNonFailedSiblingForSms(baseKey, excludeRecordId = currentHistoryRecordId)) {
            return false
        }

        val statePrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val dayKey = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val claimed = tryClaimFailover(
            prefs = statePrefs,
            enabled = true,
            otpOnly = multiCfg.smsDirectFailoverOtpOnly,
            dailyLimit = multiCfg.smsDirectFailoverDailyLimit,
            rawSmsBody = rawSmsBody,
            baseKey = baseKey,
            dayKey = dayKey,
            nowMs = System.currentTimeMillis(),
        )
        if (!claimed) return false

        val failoverWorkId = "$baseKey-netfailover"
        if (smsDirectInstance != null) {
            MultiChannelForwardWorker.enqueueSingle(
                context = appContext,
                sender = sender,
                body = rawSmsBody,
                receivedAt = receivedAt,
                subscriptionId = subscriptionId,
                uniqueId = failoverWorkId,
                targetChannel = ForwardingChannels.SMS_DIRECT,
                allowedChannels = setOf(smsDirectInstance.id),
                isTest = false,
                targetInstanceId = smsDirectInstance.id,
                threadId = threadId,
                originalSim = originalSim,
                rawBody = rawSmsBody,
                isNetworkFailover = true,
            )
        } else {
            MultiChannelForwardWorker.enqueueSingle(
                context = appContext,
                sender = sender,
                body = rawSmsBody,
                receivedAt = receivedAt,
                subscriptionId = subscriptionId,
                uniqueId = failoverWorkId,
                targetChannel = ForwardingChannels.SMS_DIRECT,
                allowedChannels = setOf(ForwardingChannels.SMS_DIRECT),
                isTest = false,
                threadId = threadId,
                originalSim = originalSim,
                rawBody = rawSmsBody,
                isNetworkFailover = true,
            )
        }
        return true
    }
}
