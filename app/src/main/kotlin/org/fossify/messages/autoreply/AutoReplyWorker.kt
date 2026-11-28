package org.fossify.messages.autoreply

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.fossify.messages.messaging.SimResolutionRequest
import org.fossify.messages.messaging.SubscriptionResolver

/** Delayed reply, with a durable one-submit claim. Unknown outcomes are never retried. */
class AutoReplyWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val source = inputData.getString("source") ?: return Result.failure()
        val target = inputData.getString("to") ?: return Result.failure()
        val text = inputData.getString("text") ?: return Result.failure()
        val sub = inputData.getInt("sub", -1)
        val config = AutoReplyConfig(applicationContext)
        val rule = config.rules.firstOrNull { it.id == inputData.getString("rule") }
            ?: return Result.failure()
        if (AutoReplyProcessor.ruleDigest(rule) != inputData.getString("ruleSnapshot")) {
            AutoReplyHistoryStore.record(applicationContext, rule.name, target, text, "已跳过", "延迟等待期间规则已变更")
            return Result.failure()
        }
        if (!config.enabled || !rule.enabled || rule.replyContent.trim() != text) {
            AutoReplyHistoryStore.record(applicationContext, rule.name, target, text, "已跳过", "自动回复或规则在发送前已关闭")
            return Result.failure()
        }
        val resolved = SubscriptionResolver.resolve(applicationContext,
            SimResolutionRequest(receivedSubId = sub, configuredMode = when (rule.simScope) {
                AutoReplyRule.SIM_SAME -> SubscriptionResolver.MODE_FOLLOW_RECEIVE
                AutoReplyRule.SIM_1 -> SubscriptionResolver.MODE_SIM1
                AutoReplyRule.SIM_2 -> SubscriptionResolver.MODE_SIM2
                else -> SubscriptionResolver.MODE_DEFAULT
            }, allowFallback = rule.simScope !in setOf(AutoReplyRule.SIM_1, AutoReplyRule.SIM_2)))
        if (!resolved.isSuccessful || resolved.resolvedSubscriptionId != sub) {
            AutoReplyHistoryStore.record(applicationContext, rule.name, target, text, "失败", "指定发送 SIM 卡不可用")
            return Result.failure()
        }
        if (!AutoReplyProcessor.reserveSubmission(applicationContext, source, target, rule)) {
            AutoReplyHistoryStore.record(applicationContext, rule.name, target, text, "风控拦截", "达到频率上限或已存在提交记录")
            return Result.failure()
        }
        return try {
            AutoReplyProcessor.sendSms(applicationContext, target, text, sub)
            config.lastDecision = "规则 [${rule.name}] 自动回复已提交，最终结果请查看发送记录"
            AutoReplyHistoryStore.record(
                context = applicationContext,
                ruleName = rule.name,
                targetNumber = target,
                replyPreview = text,
                status = "已提交",
                detail = "已写入会话与发送观测记录",
            )
            Result.success()
        } catch (e: Exception) {
            config.lastDecision = "自动回复提交失败或结果不确定，未自动重试"
            AutoReplyHistoryStore.record(
                context = applicationContext,
                ruleName = rule.name,
                targetNumber = target,
                replyPreview = text,
                status = "失败",
                detail = e.javaClass.simpleName,
            )
            android.util.Log.w("AutoReplyWorker", "Submission failed: ${e.javaClass.simpleName}")
            Result.failure()
        }
    }
}
