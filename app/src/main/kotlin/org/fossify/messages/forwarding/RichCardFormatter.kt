package org.fossify.messages.forwarding

import org.fossify.messages.autofill.VerificationCodeExtractor
import org.fossify.messages.helpers.YellowPageHelper
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Formats structured highlight Markdown / Interactive Card payloads for DingTalk, Feishu, and WeCom bots
 * when `richBotCardEnabled == true`!
 *
 * Highlights extracted OTP verification codes, carrier/brand signatures (`【阿里云】`), sender, and SIM slot
 * for instant glanceability on PC / iOS / Watch notifications.
 */
internal object RichCardFormatter {

    private fun cleanSingleLineTitle(title: String): String =
        title.replace('\r', ' ').replace('\n', ' ').trim().ifBlank { "新消息通知" }

    private fun truncateUtf8Bytes(input: String, maxBytes: Int): String {
        val bytes = input.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size <= maxBytes) return input
        var cut = maxBytes
        while (cut > 0 && (bytes[cut].toInt() and 0xC0) == 0x80) {
            cut--
        }
        return String(bytes, 0, cut, StandardCharsets.UTF_8).trimEnd() + "…"
    }

    fun buildDingTalkPayload(
        title: String,
        content: String,
        rawSmsBody: String,
        richEnabled: Boolean,
        maskCode: Boolean = false,
    ): JSONObject {
        if (!richEnabled) {
            return JSONObject()
                .put("msgtype", "text")
                .put("text", JSONObject().put("content", content))
        }
        val safeTitle = cleanSingleLineTitle(title)
        val sourceForExtract = if (rawSmsBody.isNotBlank()) rawSmsBody else content
        val code = if (maskCode) null else VerificationCodeExtractor.extractCode(sourceForExtract)
        val signature = YellowPageHelper.extractSignature(sourceForExtract)
            ?.replace('\r', ' ')?.replace('\n', ' ')?.trim()
        val mdText = buildString {
            append("### ")
            if (!signature.isNullOrBlank()) append("【").append(signature).append("】")
            appendLine(safeTitle)
            if (!code.isNullOrBlank()) {
                appendLine("> 🔑 **验证码：`$code`**")
                appendLine()
            }
            content.lines().forEach { line ->
                appendLine(line)
            }
        }.trim()
        return JSONObject()
            .put("msgtype", "markdown")
            .put(
                "markdown",
                JSONObject()
                    .put("title", if (!code.isNullOrBlank()) "验证码 $code · $safeTitle" else safeTitle)
                    .put("text", mdText)
            )
    }

    fun buildWeComBotPayload(
        title: String,
        content: String,
        rawSmsBody: String,
        richEnabled: Boolean,
        maskCode: Boolean = false,
    ): JSONObject {
        if (!richEnabled) {
            return JSONObject()
                .put("msgtype", "text")
                .put("text", JSONObject().put("content", truncateUtf8Bytes(content, 2000)))
        }
        val safeTitle = cleanSingleLineTitle(title)
        val sourceForExtract = if (rawSmsBody.isNotBlank()) rawSmsBody else content
        val code = if (maskCode) null else VerificationCodeExtractor.extractCode(sourceForExtract)
        val signature = YellowPageHelper.extractSignature(sourceForExtract)
            ?.replace('\r', ' ')?.replace('\n', ' ')?.trim()
        val md = buildString {
            append("**")
            if (!signature.isNullOrBlank()) append("【").append(signature).append("】")
            append(safeTitle)
            appendLine("**")
            if (!code.isNullOrBlank()) {
                appendLine("> 验证码：<font color=\"info\">**$code**</font>")
            }
            appendLine(content)
        }.trim()
        // WeCom Bot markdown.content hard limit is 4096 UTF-8 bytes
        val boundedMd = truncateUtf8Bytes(md, 4000)
        return JSONObject()
            .put("msgtype", "markdown")
            .put("markdown", JSONObject().put("content", boundedMd))
    }

    fun buildFeishuBotPayload(
        title: String,
        content: String,
        rawSmsBody: String,
        richEnabled: Boolean,
        maskCode: Boolean = false,
    ): JSONObject {
        if (!richEnabled) {
            return JSONObject()
                .put("msg_type", "text")
                .put("content", JSONObject().put("text", content))
        }
        val safeTitle = cleanSingleLineTitle(title)
        val sourceForExtract = if (rawSmsBody.isNotBlank()) rawSmsBody else content
        val code = if (maskCode) null else VerificationCodeExtractor.extractCode(sourceForExtract)
        val signature = YellowPageHelper.extractSignature(sourceForExtract)
            ?.replace('\r', ' ')?.replace('\n', ' ')?.trim()
        val headerTitle = buildString {
            if (!signature.isNullOrBlank()) append("【").append(signature).append("】")
            append(safeTitle)
            if (!code.isNullOrBlank()) append(" · ").append(code)
        }
        val elements = JSONArray()
        if (!code.isNullOrBlank()) {
            elements.put(
                JSONObject()
                    .put("tag", "div")
                    .put(
                        "text",
                        JSONObject()
                            .put("tag", "lark_md")
                            .put("content", "🔑 **验证码：`$code`**")
                    )
            )
            elements.put(JSONObject().put("tag", "hr"))
        }
        elements.put(
            JSONObject()
                .put("tag", "div")
                .put(
                    "text",
                    JSONObject()
                        .put("tag", "lark_md")
                        .put("content", content)
                )
        )
        val card = JSONObject()
            .put(
                "header",
                JSONObject()
                    .put("template", if (!code.isNullOrBlank()) "blue" else "turquoise")
                    .put("title", JSONObject().put("tag", "plain_text").put("content", headerTitle.take(100)))
            )
            .put("elements", elements)
        return JSONObject()
            .put("msg_type", "interactive")
            .put("card", card)
    }
}
