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
        ruleId: String = "",
        smsBodyAlreadyRendered: Boolean = false,
    ): Boolean {
        if (isTest || workId.isBlank() || rawSmsBody.isBlank()) return false
        val baseKey = baseSmsKey(workId) ?: return false

        val appContext = context.applicationContext
        if (ForwardingPauseController.isPaused(appContext)) return false
        val multiCfg = MultiForwardConfig(appContext)
        if (!multiCfg.smsDirectNetworkFailoverEnabled) return false

        val allInstances = multiCfg.channelInstances()
        val instancesById = allInstances.associateBy { it.id }
        val enabledSmsInstances = allInstances.filter {
            it.enabled && it.channelType == ForwardingChannels.SMS_DIRECT && it.hasDispatchConfiguration()
        }
        val legacyAllowed = ForwardingChannels.SMS_DIRECT !in multiCfg.managedLegacyChannelTypes()
        val legacyPhone = if (legacyAllowed && multiCfg.smsDirectEnabled) multiCfg.smsDirectPhone().trim() else ""

        // Resolve eligible SMS_DIRECT target honoring rule scope and bindings BEFORE claiming quota
        val rulesConfig = runCatching { ForwardingRulesConfig(appContext) }.getOrNull()
        val (smsDirectInstance, selectedPhone) = if (rulesConfig != null && rulesConfig.enabled) {
            val allRules = rulesConfig.rules
            fun ruleSmsDirectIds(rule: ForwardingRule): List<String> = buildList {
                rule.actions.filter { it.enabled }.forEach { action ->
                    val inst = enabledSmsInstances.firstOrNull { it.id == action.targetInstanceId }
                    if (inst != null) add(inst.id)
                }
                rule.targetInstanceIds.forEach { instId ->
                    if (enabledSmsInstances.any { it.id == instId }) add(instId)
                }
            }
            val allRuleBoundIds = allRules.flatMapTo(mutableSetOf(), ::ruleSmsDirectIds)
            val hasAnyRuleLegacySms = allRules.any { rule ->
                ForwardingChannels.SMS_DIRECT in rule.channels ||
                    rule.actions.any { it.channelType == ForwardingChannels.SMS_DIRECT && it.targetInstanceId.isBlank() }
            }
            val evaluatedMatches = runCatching {
                ForwardingRuleEngine(
                    rules = allRules,
                    instancesById = instancesById,
                    clock = { receivedAt },
                ).evaluate(
                    sender = sender,
                    body = rawSmsBody,
                    subscriptionId = subscriptionId,
                    channelCandidates = setOf(ForwardingChannels.SMS_DIRECT),
                    simSlotIndex = originalSim?.slotIndex?.takeIf { it >= 0 },
                ).matchedRules
            }.getOrDefault(emptyList())
            val explicitRule = ruleId.takeIf(String::isNotBlank)?.let { id ->
                allRules.filter { it.id == id && it.enabled }
            }.orEmpty()
            val matchedRules = (explicitRule + evaluatedMatches).distinctBy { it.id }
            val matchedSmsIds = matchedRules.flatMap(::ruleSmsDirectIds)
            val matchedAllowsLegacySms = matchedRules.any { rule ->
                ForwardingChannels.SMS_DIRECT in rule.channels ||
                    rule.actions.any { it.enabled && it.channelType == ForwardingChannels.SMS_DIRECT && it.targetInstanceId.isBlank() }
            }
            when {
                matchedSmsIds.isNotEmpty() -> {
                    val inst = enabledSmsInstances.firstOrNull { it.id in matchedSmsIds }
                    inst to inst?.optString("phone")?.trim().orEmpty()
                }
                matchedAllowsLegacySms -> {
                    val unboundInst = enabledSmsInstances.firstOrNull { it.id !in allRuleBoundIds }
                    if (unboundInst != null) {
                        unboundInst to unboundInst.optString("phone").trim()
                    } else {
                        null to legacyPhone
                    }
                }
                rulesConfig.scope != ForwardingRulesConfig.SCOPE_FORWARDING_ONLY -> {
                    // Scope governs SMS_DIRECT via rules and no matched rule authorized SMS_DIRECT -> forbid leak!
                    return false
                }
                else -> {
                    // SCOPE_FORWARDING_ONLY: only unbound standalone SMS_DIRECT may act as fallback;
                    // never leak to an SMS_DIRECT instance bound to an unrelated non-matching rule!
                    val unboundInst = enabledSmsInstances.firstOrNull { it.id !in allRuleBoundIds }
                    if (unboundInst != null) {
                        unboundInst to unboundInst.optString("phone").trim()
                    } else if (enabledSmsInstances.isEmpty() && !hasAnyRuleLegacySms) {
                        null to legacyPhone
                    } else {
                        return false
                    }
                }
            }
        } else {
            val inst = enabledSmsInstances.firstOrNull()
            val phone = inst?.optString("phone")?.trim().orEmpty().ifBlank { legacyPhone }
            inst to phone
        }

        val targetPhone = selectedPhone.trim()
        if (targetPhone.isBlank()) return false

        // Pre-validate SIM availability before claiming daily quota
        val simMode = smsDirectInstance?.optInt("simMode", multiCfg.smsDirectSimMode) ?: multiCfg.smsDirectSimMode
        if (simMode !in 0..2 || (simMode == 0 && subscriptionId < 0)) return false
        val simResolved = runCatching {
            org.fossify.messages.messaging.SubscriptionResolver.resolve(
                appContext,
                org.fossify.messages.messaging.SimResolutionRequest(
                    explicitSubId = if (simMode == 0) subscriptionId else null,
                    explicitSlotIndex = if (simMode == 0) null else simMode - 1,
                    allowFallback = false,
                ),
            )
        }.getOrNull()
        if (simResolved != null && simResolved.resolvedSubscriptionId < 0) return false

        // Pre-validate echo/self-loop & rate limit BEFORE claiming daily budget
        val ownNumbers = runCatching {
            buildSet {
                add(multiCfg.simOneNumber)
                add(multiCfg.simTwoNumber)
                originalSim?.receiverNumber?.let(::add)
                org.fossify.messages.messaging.SubscriptionResolver.getActiveSubscriptionSnapshots(appContext)
                    .forEach { add(it.number) }
            }
        }.getOrDefault(emptySet())
        val failoverWorkId = "$baseKey-netfailover"
        val failoverSource = SmsDirectBillingPolicy.workerSource(failoverWorkId, receivedAt, failoverWorkId)
        if (SmsDirectBillingPolicy.isSelfNumber(targetPhone, ownNumbers) ||
            SmsDirectBillingPolicy.isSelfNumber(sender, ownNumbers) ||
            SmsDirectBillingPolicy.isEcho(sender, targetPhone) ||
            SmsDirectBillingPolicy.isForwardedLoopContent(rawSmsBody, alreadyRendered = smsBodyAlreadyRendered) ||
            SmsDirectSendGuard.isRecentOutboundLoop(
                incomingBody = rawSmsBody,
                currentSource = failoverSource,
                rawIncomingBodyHash = SmsDirectSendGuard.bodyHash(rawSmsBody),
                context = appContext,
            ) ||
            SmsDirectSendGuard.hasExistingClaim(appContext, failoverSource, targetPhone)
        ) {
            return false
        }

        val rateLimitEnabled = smsDirectInstance?.optBoolean("rateLimitEnabled", multiCfg.smsDirectRateLimitEnabled)
            ?: multiCfg.smsDirectRateLimitEnabled
        if (rateLimitEnabled) {
            val nowCheck = System.currentTimeMillis()
            val minuteLimit = smsDirectInstance?.optInt("minuteLimit", multiCfg.smsDirectMinuteLimit) ?: multiCfg.smsDirectMinuteLimit
            val hourLimit = smsDirectInstance?.optInt("hourLimit", multiCfg.smsDirectHourLimit) ?: multiCfg.smsDirectHourLimit
            val violation = SmsDirectBillingPolicy.rateLimitViolation(
                enabled = true,
                recentMinuteCount = SmsDirectSendGuard.countClaimsSince(appContext, nowCheck - 60_000L),
                minuteLimit = minuteLimit,
                recentHourCount = SmsDirectSendGuard.countClaimsSince(appContext, nowCheck - 3_600_000L),
                hourLimit = hourLimit,
            )
            if (violation != null) return false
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
                bodyAlreadyRendered = smsBodyAlreadyRendered,
                threadId = threadId,
                originalSim = originalSim,
                rawBody = if (smsBodyAlreadyRendered) "" else rawSmsBody,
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
                bodyAlreadyRendered = smsBodyAlreadyRendered,
                threadId = threadId,
                originalSim = originalSim,
                rawBody = if (smsBodyAlreadyRendered) "" else rawSmsBody,
                isNetworkFailover = true,
            )
        }
        return true
    }
}
