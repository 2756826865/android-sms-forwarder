package org.fossify.messages.forwarding

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/** Shared by instance testing and real forwarding so the same receipt rules apply. */
internal object WxPusherSender {
    fun send(appToken: String, targetId: String, title: String, body: String) {
        val token = appToken.trim()
        val target = targetId.trim()
        require(token.isNotEmpty() && target.isNotEmpty()) { "WxPusher AppToken 和 UID/Topic ID 不能为空" }
        val recipients = JSONObject()
        val parts = target.split(',', ';', '\n', ' ').map(String::trim).filter(String::isNotEmpty)
        val uids = parts.filter { it.startsWith("UID_") }
        val topics = parts.filter { !it.startsWith("UID_") }.map {
            it.toLongOrNull()?.takeIf { id -> id > 0 } ?: error("WxPusher 目标须为 UID_ 开头的 UID 或数字 Topic ID")
        }
        require(uids.isNotEmpty() || topics.isNotEmpty()) { "WxPusher 目标须为 UID_ 开头的 UID 或数字 Topic ID" }
        if (uids.isNotEmpty()) recipients.put("uids", JSONArray(uids))
        if (topics.isNotEmpty()) recipients.put("topicIds", JSONArray(topics))
        val content = "【$title】\n$body"
        require(content.length <= 40_000 && content.toByteArray(StandardCharsets.UTF_8).size <= 65_535) {
            "WxPusher 内容超过服务端长度限制"
        }
        val payload = recipients.put("appToken", token)
            .put("content", content)
            .put("summary", title.take(100))
            .put("contentType", 1)
        val res = ForwardingHttpClient.executeRaw(
            url = "https://wxpusher.zjiecode.com/api/send/message",
            method = "POST",
            bodyText = payload.toString(),
            contentType = "application/json; charset=utf-8",
            connectTimeoutMs = 10_000,
            readTimeoutMs = 12_000,
        )
        check(res.statusCode in 200..299) { "WxPusher HTTP ${res.statusCode}" }
        val result = runCatching { JSONObject(res.body) }.getOrElse { error("WxPusher 返回无效响应") }
        val serverMsg = result.optString("msg").trim()
        check(result.optBoolean("success", false) && result.optInt("code", -1) == 1000) {
            "WxPusher 拒绝发送（业务码 ${result.optInt("code", -1)}${if (serverMsg.isNotEmpty()) "：$serverMsg" else ""}）"
        }
        val items = result.optJSONArray("data")
        val anyAccepted = items != null && items.length() >= 1 &&
            (0 until items.length()).any { items.optJSONObject(it)?.optInt("code", -1) == 1000 }
        check(anyAccepted) {
            val firstStatus = items?.optJSONObject(0)?.optString("status").orEmpty().trim()
            "WxPusher 接收目标未创建发送任务${if (firstStatus.isNotEmpty()) "：$firstStatus" else ""}"
        }
    }
}
