package org.fossify.messages.autoreply

import android.content.Context
import android.util.Log
import org.fossify.messages.extensions.config
import org.fossify.messages.forwarding.SmsDirectSendGuard
import org.fossify.messages.messaging.MessagingUtils
import org.fossify.messages.messaging.SimResolutionRequest
import org.fossify.messages.messaging.SubscriptionResolver
import org.fossify.messages.models.SmsSendTriggerType
import org.fossify.messages.remote.NumberMatcher
import java.util.concurrent.TimeUnit

object AutoReplyProcessor {
    private const val TAG = "AutoReplyProcessor"

    sealed class Result {
        data class Executed(val ruleName: String, val replyContent: String, val toSender: String, val simSlot: Int, val delaySeconds: Int = 0, val ruleId: String = "") : Result()
        data class Skipped(val reason: String) : Result()
    }

    fun processIncoming(context: Context, senderNumber: String, messageBody: String, incomingSubId: Int, sourceId: String): Result {
        require(sourceId.isNotBlank()) { "缺少来源标识，已停止自动回复" }
        return synchronized(this) {
            val prepared = prepareIncoming(context, senderNumber, messageBody, incomingSubId)
            if (prepared is Result.Executed) {
                val rule = AutoReplyConfig(context).rules.first { it.id == prepared.ruleId }
                val effectiveDelaySec = prepared.delaySeconds.coerceIn(0, 300)
                // Persist only a compact rule digest. WorkManager input has a 10 KiB limit.
                // No budget or deduplication claim is consumed before durable enqueue succeeds.
                val data = androidx.work.workDataOf(
                    "rule" to prepared.ruleId, "to" to prepared.toSender,
                    "ruleSnapshot" to ruleDigest(rule), "text" to prepared.replyContent,
                    "sub" to prepared.simSlot, "source" to sourceId
                )
                val request = androidx.work.OneTimeWorkRequestBuilder<AutoReplyWorker>()
                    .setInputData(data)
                    .setInitialDelay(effectiveDelaySec.toLong(), TimeUnit.SECONDS)
                    .build()
                val config = AutoReplyConfig(context)
                config.lastDecision = "规则 [${prepared.ruleName}] 自动回复排队中，尚未提交发送"
                try {
                    androidx.work.WorkManager.getInstance(context)
                        .enqueueUniqueWork("auto-reply-$sourceId", androidx.work.ExistingWorkPolicy.KEEP, request)
                        .result.get()
                    AutoReplyHistoryStore.record(
                        context = context,
                        ruleName = prepared.ruleName,
                        targetNumber = prepared.toSender,
                        replyPreview = prepared.replyContent,
                        status = "排队中",
                        detail = if (effectiveDelaySec > 0) "延迟 ${effectiveDelaySec} 秒执行" else "立即执行",
                    )
                } catch (e: Exception) {
                    config.lastDecision = "自动回复排队失败，未提交发送"
                    AutoReplyHistoryStore.record(
                        context = context,
                        ruleName = prepared.ruleName,
                        targetNumber = prepared.toSender,
                        replyPreview = prepared.replyContent,
                        status = "排队失败",
                        detail = e.javaClass.simpleName,
                    )
                    throw e
                }
            }
            prepared
        }
    }

    internal fun ruleDigest(rule: AutoReplyRule): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(rule.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun normalizeSenderKey(phone: String): String {
        val normalized = NumberMatcher.normalize(phone)
        if (normalized.isNotEmpty()) return normalized
        return phone.trim().filterNot { it.isWhitespace() || it in "-()" }
    }

    /** One atomic reservation immediately before submission; unknown outcomes retain the claim. */
    internal fun reserveSubmission(context: Context, source: String, sender: String, rule: AutoReplyRule): Boolean =
        synchronized(this) {
            val config = AutoReplyConfig(context)
            val limits = context.getSharedPreferences("auto_reply_limits", Context.MODE_PRIVATE)
            val legacyClaims = context.getSharedPreferences("auto_reply_submission_claims", Context.MODE_PRIVATE)
            if (legacyClaims.contains(source) || limits.contains("submitted_$source")) return@synchronized false
            val today = getTodayKey()
            val count = if (limits.getString("day", "") == today) limits.getInt("count", 0) else 0
            val now = System.currentTimeMillis()
            val cooldownKey = "cooldown_" + android.net.Uri.encode(normalizeSenderKey(sender))
            val last = limits.getLong(cooldownKey, 0L)
            if (count >= config.dailyLimit ||
                (rule.rateLimitMinutes > 0 && now - last < TimeUnit.MINUTES.toMillis(rule.rateLimitMinutes.toLong()))
            ) {
                config.lastDecision = "自动回复取消：已达到每日上限或号码冷却期"
                return@synchronized false
            }
            val editor = limits.edit()
            if (limits.all.size > 300) {
                val cutoff = now - TimeUnit.DAYS.toMillis(2)
                limits.all.forEach { (k, v) ->
                    if ((k.startsWith("submitted_") || k.startsWith("cooldown_")) && v is Long && v < cutoff) {
                        editor.remove(k)
                    }
                }
            }
            editor.putString("day", today).putInt("count", count + 1)
                .putLong(cooldownKey, now).putLong("submitted_$source", now).commit()
        }

    private fun prepareIncoming(
        context: Context,
        senderNumber: String,
        messageBody: String,
        incomingSubId: Int
    ): Result {
        val config = AutoReplyConfig(context)
        if (!config.enabled) {
            return Result.Skipped("自动回复功能未启用")
        }

        val ownNumbers = runCatching {
            val multiCfg = org.fossify.messages.forwarding.MultiForwardConfig(context)
            buildSet {
                add(multiCfg.simOneNumber)
                add(multiCfg.simTwoNumber)
                SubscriptionResolver.getActiveSubscriptionSnapshots(context).forEach { add(it.number) }
            }
        }.getOrDefault(emptySet())
        if (org.fossify.messages.forwarding.SmsDirectBillingPolicy.isSelfNumber(senderNumber, ownNumbers)) {
            val msg = "发件人为本机 SIM 号码，已拦截自动回复以防循环发信"
            config.lastDecision = msg
            return Result.Skipped(msg)
        }

        val rules = config.rules.filter { it.enabled }
        if (rules.isEmpty()) {
            return Result.Skipped("无已启用的自动回复规则")
        }

        // Daily limit check
        val todayKey = getTodayKey()
        val limits = context.getSharedPreferences("auto_reply_limits", Context.MODE_PRIVATE)
        val currentDailyCount = if (limits.getString("day", "") == todayKey) limits.getInt("count", 0) else 0
        if (currentDailyCount >= config.dailyLimit) {
            val msg = "已达单日自动回复上限 (${config.dailyLimit} 条)"
            config.lastDecision = msg
            Log.w(TAG, msg)
            return Result.Skipped(msg)
        }

        val normalizedSender = normalizeSenderKey(senderNumber)
        var lastSkipReason: String? = null
        for (rule in rules) {
            if (!matchesRule(rule, senderNumber, messageBody)) {
                continue
            }

            // Rate limit check for this sender
            if (rule.rateLimitMinutes > 0) {
                val lastReplyTime = limits.getLong("cooldown_" + android.net.Uri.encode(normalizedSender), 0L)
                val cooldownMillis = TimeUnit.MINUTES.toMillis(rule.rateLimitMinutes.toLong())
                val now = System.currentTimeMillis()
                if (now - lastReplyTime < cooldownMillis) {
                    val minutesRemaining = ((cooldownMillis - (now - lastReplyTime)) / (1000 * 60)).coerceAtLeast(1)
                    val msg = "号码 $senderNumber 处于冷却期中 " +
                        "(设定冷却: ${rule.formatCooldownLabel()}，还剩约 ${minutesRemaining} 分钟)"
                    config.lastDecision = msg
                    Log.i(TAG, msg)
                    lastSkipReason = msg
                    continue
                }
            }

            // Perform auto-reply
            val replyText = rule.replyContent.trim()
            if (replyText.isBlank()) {
                lastSkipReason = "规则 [${rule.name}] 回复内容为空"
                continue
            }

            val targetSubId = runCatching {
                resolveSubscriptionId(context, rule.simScope, incomingSubId)
            }.getOrElse { e ->
                val msg = "规则 [${rule.name}] 发送卡不可用 (${e.message ?: e.javaClass.simpleName})"
                config.lastDecision = msg
                Log.w(TAG, msg)
                lastSkipReason = msg
                continue
            }

            return Result.Executed(
                ruleName = rule.name,
                replyContent = replyText,
                toSender = senderNumber,
                simSlot = targetSubId,
                delaySeconds = rule.delaySeconds.coerceIn(0, 300),
                ruleId = rule.id
            )
        }

        return Result.Skipped(lastSkipReason ?: "未匹配到适用的自动回复规则")
    }

    private fun matchesRule(rule: AutoReplyRule, sender: String, body: String): Boolean {
        // Sender filter using strict NumberMatcher equivalence (with wildcard '*' support)
        if (rule.senderFilter.isNotBlank()) {
            val filters = rule.senderFilter.split('\n', '\r', ',', ';', '，', '；', ' ')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val normalizedSender = NumberMatcher.normalize(sender)
            val matched = filters.any { filter ->
                when {
                    filter == "*" -> true
                    filter.endsWith("*") && filter.length > 1 -> {
                        val prefixNorm = NumberMatcher.normalize(filter.removeSuffix("*"))
                        if (prefixNorm.isNotEmpty()) {
                            normalizedSender.isNotEmpty() && normalizedSender.startsWith(prefixNorm)
                        } else {
                            sender.startsWith(filter.removeSuffix("*"), ignoreCase = true)
                        }
                    }
                    NumberMatcher.normalize(filter).isNotEmpty() -> {
                        NumberMatcher.equivalent(filter, sender)
                    }
                    else -> {
                        sender.equals(filter, ignoreCase = true)
                    }
                }
            }
            if (!matched) return false
        }

        // Include keywords
        if (rule.includeKeywords.isNotEmpty()) {
            val matched = rule.includeKeywords.any { kw ->
                body.contains(kw, ignoreCase = true)
            }
            if (!matched) return false
        }

        // Exclude keywords
        if (rule.excludeKeywords.isNotEmpty()) {
            val excluded = rule.excludeKeywords.any { kw ->
                body.contains(kw, ignoreCase = true)
            }
            if (excluded) return false
        }

        // Include Regex
        if (rule.includeRegex.isNotBlank()) {
            val matched = runCatching {
                Regex(rule.includeRegex, RegexOption.IGNORE_CASE).containsMatchIn(body)
            }.getOrDefault(false)
            if (!matched) return false
        }

        return true
    }

    private fun resolveSubscriptionId(context: Context, simScope: String, incomingSubId: Int): Int {
        val configuredMode = when (simScope) {
            AutoReplyRule.SIM_SAME -> SubscriptionResolver.MODE_FOLLOW_RECEIVE
            AutoReplyRule.SIM_1 -> SubscriptionResolver.MODE_SIM1
            AutoReplyRule.SIM_2 -> SubscriptionResolver.MODE_SIM2
            else -> SubscriptionResolver.MODE_DEFAULT
        }
        val allowFallback = when (simScope) {
            AutoReplyRule.SIM_1, AutoReplyRule.SIM_2 -> false
            AutoReplyRule.SIM_SAME -> incomingSubId < 0
            else -> true
        }
        val result = SubscriptionResolver.resolve(
            context,
            SimResolutionRequest(
                targetAddress = null,
                receivedSubId = incomingSubId.takeIf { it >= 0 },
                configuredMode = configuredMode,
                allowFallback = allowFallback
            )
        )
        check(result.isSuccessful) { "自动回复指定发送卡不可用，已停止发送：${result.errorReason}" }
        return result.resolvedSubscriptionId
    }

    internal fun sendSms(context: Context, destination: String, text: String, subId: Int) {
        check(AutoReplyConfig(context).enabled) { "自动回复已关闭，取消发送" }
        try {
            SmsDirectSendGuard.recordOutboundContent(text, "auto-reply")
            // 统一走应用发送链：先写系统短信 Provider 和本地 DB，再创建发送观测记录，
            // 最后由 SmsSender 提交。避免自动回复发送成功却不显示在会话和运行大盘。
            MessagingUtils(context).sendSmsMessage(
                text = text,
                addresses = setOf(destination),
                subId = subId,
                requireDeliveryReport = context.config.enableDeliveryReports,
                triggerType = SmsSendTriggerType.AUTO_REPLY
            )
            Log.i(TAG, "Auto-reply submitted")
        } catch (e: Exception) {
            Log.w(TAG, "Auto-reply submission failed: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private fun getTodayKey(): String {
        val cal = java.util.Calendar.getInstance()
        return "${cal.get(java.util.Calendar.YEAR)}_${cal.get(java.util.Calendar.DAY_OF_YEAR)}"
    }
}
