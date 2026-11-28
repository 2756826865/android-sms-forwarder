package org.fossify.messages.rule.template

import android.content.Context
import org.fossify.messages.autofill.VerificationCodeExtractor
import org.fossify.messages.forwarding.ForwardingMessageFormatter
import org.fossify.messages.forwarding.ForwardingSimSnapshot
import org.fossify.messages.rule.model.IncomingMessageContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 动态转发模板渲染引擎（已与 [ForwardingMessageFormatter] 统一全量占位符集合，单遍防注入替换）。
 */
object TemplateRenderer {
    private val PLACEHOLDER_REGEX = Regex("""\{\{([^\{\}]+)\}\}|\{([a-zA-Z_]+)\}""")

    fun render(
        template: String?,
        context: IncomingMessageContext,
        androidContext: Context? = null,
        simSnapshot: ForwardingSimSnapshot? = null,
    ): String {
        if (template.isNullOrBlank()) {
            return context.body
        }
        if (androidContext != null) {
            return ForwardingMessageFormatter.renderRuleTemplate(
                context = androidContext,
                template = template,
                sender = context.sender,
                body = context.body,
                receivedAt = context.timestamp,
                subscriptionId = context.subscriptionId,
                simSnapshot = simSnapshot,
            )
        }

        val code by lazy { extractVerificationCode(context.body) }
        val formattedTime by lazy {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(context.timestamp))
        }
        val dateOnly by lazy {
            SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(context.timestamp))
        }
        val timeOnly by lazy {
            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(context.timestamp))
        }
        val currentTime by lazy {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        }
        val simLabel = when {
            simSnapshot != null && simSnapshot.slotIndex >= 0 ->
                simSnapshot.description.ifBlank { "SIM ${simSnapshot.slotIndex + 1}" }
            context.subscriptionId in 1..2 -> "SIM ${context.subscriptionId}"
            context.subscriptionId > 2 -> "订阅#${context.subscriptionId}"
            else -> "未知接收卡"
        }
        val simIndex = when {
            simSnapshot != null && simSnapshot.slotIndex >= 0 -> (simSnapshot.slotIndex + 1).toString()
            context.subscriptionId in 1..2 -> context.subscriptionId.toString()
            else -> ""
        }

        return PLACEHOLDER_REGEX.replace(template) { match ->
            when (match.value) {
                "{{CODE}}", "{{code}}", "{{VERIFICATION_CODE}}", "{{verification_code}}", "{{验证码}}" -> code
                "{{FROM}}", "{{from}}", "{{SENDER}}", "{{sender}}", "{{发件人}}",
                "{{CONTACT_NAME}}", "{{contact_name}}", "{{联系人}}" -> context.sender
                "{{SMS}}", "{{sms}}", "{{BODY}}", "{{body}}", "{{CONTENT}}", "{{content}}", "{{短信内容}}", "{{正文}}" -> context.body
                "{{RECEIVE_TIME}}", "{{receive_time}}", "{{TIME}}", "{{time}}", "{{接收时间}}", "{{时间}}" -> formattedTime
                "{{DATE_YMD}}", "{{date_ymd}}", "{{日期}}" -> dateOnly
                "{{DATE_HMS}}", "{{date_hms}}" -> timeOnly
                "{{TIMESTAMP}}", "{{timestamp}}" -> context.timestamp.toString()
                "{{SIM_SLOT}}", "{{sim_slot}}", "{{CARD_SLOT}}", "{{card_slot}}", "{{SIM}}", "{{sim}}", "{sim}", "{{卡槽}}", "{{卡槽备注}}" -> simLabel
                "{{SIM_INDEX}}", "{{sim_index}}", "{{SIM_ID}}", "{{sim_id}}", "{{卡槽序号}}" -> simIndex
                "{{CURRENT_TIME}}", "{{current_time}}" -> currentTime
                else -> match.value
            }
        }
    }

    fun extractVerificationCode(body: String): String {
        return VerificationCodeExtractor.extractCode(body).orEmpty()
    }
}
