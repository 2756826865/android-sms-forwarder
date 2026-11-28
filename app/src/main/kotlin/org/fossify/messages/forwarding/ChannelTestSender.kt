package org.fossify.messages.forwarding

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.fossify.messages.messaging.sendMessageCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object ChannelTestSender {
    suspend fun sendTest(context: Context, channelId: String, ancestors: Set<String> = emptySet()): Result<String> = withContext(Dispatchers.IO) {
        val node = "legacy:$channelId"
        if (node in ancestors || ancestors.size >= 16) {
            return@withContext Result.failure(IllegalArgumentException("通道组存在循环引用或嵌套过深"))
        }
        val path = ancestors + node
        val config = MultiForwardConfig(context)
        val history = ForwardingHistoryStore(context)
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val title = "【SMS Forwarder 测试通知】"
        val content = "这是一条来自 SMS Forwarder 的测试消息\n发送时间: $now\n如果您收到此消息，说明该通道已成功打通！"

        val historyId = history.registerQueued(
            workId = "test-${System.currentTimeMillis()}::$channelId",
            channel = channelId,
            sender = "10086",
            body = "【通道测试】$content",
            receivedAt = System.currentTimeMillis(),
            subscriptionId = 1,
            isTest = true
        )

        val res = runCatching {
            when (channelId) {
                ForwardingChannels.PUSHPLUS -> {
                    val token = config.pushPlusToken()
                    require(token.isNotBlank()) { "PushPlus Token 不能为空，请先配置" }
                    val topic = config.pushPlusTopic()
                    val res = postJson("https://www.pushplus.plus/send", PushPlusPayload.create(token, topic, title, content))
                    PushPlusPayload.requireAccepted(res)
                    "PushPlus 接口已受理（最终送达以接收端为准）"
                }
                ForwardingChannels.WECHAT_TEST -> {
                    val appId = config.wechatTestAppId()
                    val appSecret = config.wechatTestAppSecret()
                    val templateId = config.wechatTestTemplateId()
                    val openId = config.wechatTestOpenId()
                    require(appId.isNotBlank() && appSecret.isNotBlank() && templateId.isNotBlank() && openId.isNotBlank()) {
                        "微信测试号配置不完整，请先配置"
                    }
                    val tokenUrl = "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid=${URLEncoder.encode(appId, "UTF-8")}&secret=${URLEncoder.encode(appSecret, "UTF-8")}"
                    val tokenRes = getJson(tokenUrl)
                    val token = tokenRes.optString("access_token")
                    check(token.isNotBlank()) { tokenRes.optString("errmsg", "获取微信 Token 失败") }

                    val dataObj = JSONObject()
                        .put("title", JSONObject().put("value", title))
                        .put("content", JSONObject().put("value", content))
                        .put("time", JSONObject().put("value", now))
                    val sendPayload = JSONObject()
                        .put("touser", openId)
                        .put("template_id", templateId)
                        .put("data", dataObj)
                    val sendRes = postJson("https://api.weixin.qq.com/cgi-bin/message/template/send?access_token=$token", sendPayload)
                    check(sendRes.optInt("errcode", -1) == 0) { sendRes.optString("errmsg", "微信测试号模板发送失败") }
                    "微信测试号模板消息推送成功！"
                }
                ForwardingChannels.QQ -> {
                    val target = config.qqWebhook()
                    val type = config.qqType()
                    require(target.isNotBlank()) { "QQ 消息配置不能为空，请先配置" }
                    val text = "$title\n$content"
                    if (type == "qmsg" || !target.startsWith("http")) {
                        QmsgSender.send(target, text)
                    } else {
                        ForwardingUrlPolicy.requireAllowed(target, target.startsWith("http://"))
                        val res = postJson(target, JSONObject().put("message", text).put("auto_escape", false))
                        if (res.has("retcode")) {
                            check(res.optInt("retcode", -1) == 0) {
                                res.optString("message").ifBlank { res.optString("wording", "OneBot 11 发送失败") }
                            }
                        }
                    }
                    if (type == "qmsg") "Qmsg 已受理（可凭消息 ID 查询最终回执）" else "QQ 消息已成功推送！"
                }
                ForwardingChannels.WECOM, ForwardingChannels.WECOM_APP -> {
                    val corpId = config.weComCorpId()
                    val agentId = config.weComAgentId()
                    val secret = config.weComSecret()
                    val toUser = config.weComToUser()
                    require(corpId.isNotBlank() && agentId.isNotBlank() && secret.isNotBlank() && toUser.isNotBlank()) {
                        "企业微信应用号配置不完整，请先配置"
                    }
                    val tokenUrl = "https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid=${URLEncoder.encode(corpId, "UTF-8")}&corpsecret=${URLEncoder.encode(secret, "UTF-8")}"
                    val tokenRes = getJson(tokenUrl)
                    val token = tokenRes.optString("access_token")
                    check(token.isNotBlank()) { tokenRes.optString("errmsg", "获取企微 Token 失败") }

                    val sendPayload = JSONObject()
                        .put("touser", toUser)
                        .put("msgtype", "text")
                        .put("agentid", agentId.trim().toLongOrNull() ?: 0L)
                        .put("text", JSONObject().put("content", "$title\n$content"))
                        .put("safe", 0)
                    val sendRes = postJson("https://qyapi.weixin.qq.com/cgi-bin/message/send?access_token=$token", sendPayload)
                    check(sendRes.optInt("errcode", -1) == 0) { sendRes.optString("errmsg", "企业微信发送失败") }
                    "企业微信应用号消息推送成功！"
                }
                ForwardingChannels.WECOM_BOT -> {
                    val webhook = config.weComBotWebhook()
                    require(webhook.isNotBlank()) { "企业微信群机器人 Webhook 不能为空，请先配置" }
                    val payload = JSONObject()
                        .put("msgtype", "text")
                        .put("text", JSONObject().put("content", "$title\n$content"))
                    val res = postJson(webhook, payload)
                    check(res.optInt("errcode", -1) == 0) { res.optString("errmsg", "企微群机器人响应失败") }
                    "企业微信群机器人推送成功！"
                }
                ForwardingChannels.FEISHU_APP -> {
                    val appId = config.feishuAppId()
                    val appSecret = config.feishuAppSecret()
                    val receiveId = config.feishuReceiveId().trim()
                    require(appId.isNotBlank() && appSecret.isNotBlank() && receiveId.isNotBlank()) {
                        "飞书自建应用配置不完整，请先配置"
                    }
                    val authUrl = "https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal"
                    val authRes = postJson(authUrl, JSONObject().put("app_id", appId).put("app_secret", appSecret))
                    val token = authRes.optString("tenant_access_token")
                    check(token.isNotBlank()) { authRes.optString("msg", "获取飞书 Token 失败") }

                    val receiveIdType = MultiChannelForwardWorker.inferFeishuReceiveIdType(receiveId)
                    val msgUrl = "https://open.feishu.cn/open-apis/im/v1/messages?receive_id_type=$receiveIdType"
                    val sendPayload = JSONObject()
                        .put("receive_id", receiveId)
                        .put("msg_type", "text")
                        .put("content", JSONObject().put("text", "$title\n$content").toString())
                    val res = postJson(msgUrl, sendPayload, mapOf("Authorization" to "Bearer $token"))
                    check(res.optInt("code", -1) == 0) {
                        res.optString("msg", "飞书发送失败")
                    }
                    "飞书自建应用消息推送成功！"
                }
                ForwardingChannels.FEISHU, ForwardingChannels.FEISHU_BOT -> {
                    val webhook = config.feishuWebhook()
                    val secret = config.feishuSecret()
                    require(webhook.isNotBlank()) { "飞书群机器人 Webhook 不能为空，请先配置" }
                    val payload = JSONObject()
                        .put("msg_type", "text")
                        .put("content", JSONObject().put("text", "$title\n$content"))
                    if (secret.isNotBlank()) {
                        val timestamp = System.currentTimeMillis() / 1000
                        val stringToSign = "$timestamp\n$secret"
                        val mac = Mac.getInstance("HmacSHA256")
                        mac.init(SecretKeySpec(stringToSign.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
                        val sign = Base64.encodeToString(mac.doFinal(ByteArray(0)), Base64.NO_WRAP)
                        payload.put("timestamp", timestamp.toString()).put("sign", sign)
                    }
                    val res = postJson(webhook, payload)
                    val code = if (res.has("StatusCode")) res.optInt("StatusCode", -1) else res.optInt("code", -1)
                    check(code == 0) { res.optString("msg", res.optString("StatusMessage", "飞书群机器人拒绝请求")) }
                    "飞书群机器人推送成功！"
                }
                ForwardingChannels.DINGTALK -> {
                    val webhook = config.dingTalkWebhook()
                    val secret = config.dingTalkSecret()
                    require(webhook.isNotBlank()) { "钉钉群机器人 Webhook 不能为空，请先配置" }
                    val timestamp = System.currentTimeMillis()
                    val signedUrl = if (secret.isBlank()) webhook else {
                        val mac = Mac.getInstance("HmacSHA256")
                        mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
                        val signData = "$timestamp\n$secret".toByteArray(StandardCharsets.UTF_8)
                        val sign = Base64.encodeToString(mac.doFinal(signData), Base64.NO_WRAP)
                        val sep = if (webhook.contains('?')) '&' else '?'
                        "$webhook${sep}timestamp=$timestamp&sign=${URLEncoder.encode(sign, "UTF-8")}"
                    }
                    val payload = JSONObject()
                        .put("msgtype", "text")
                        .put("text", JSONObject().put("content", "$title\n$content"))
                    val res = postJson(signedUrl, payload)
                    check(res.optInt("errcode", -1) == 0) { res.optString("errmsg", "钉钉群机器人拒绝请求") }
                    "钉钉群机器人推送成功！"
                }
                ForwardingChannels.BARK -> {
                    val server = config.barkServerUrl().trim().trimEnd('/')
                    val key = config.barkDeviceKey().trim()
                    require(key.isNotBlank()) { "Bark DeviceKey 不能为空，请先配置" }
                    ForwardingUrlPolicy.requireAllowed(server.trim().trimEnd('/'), config.barkAllowHttp)
                    val url = "$server/${URLEncoder.encode(key, "UTF-8")}"
                    val payload = JSONObject().put("title", title).put("body", content)
                    val level = config.barkLevel.trim()
                    if (level in setOf("active", "timeSensitive", "critical", "passive")) {
                        payload.put("level", level)
                    }
                    if (config.barkGroup.isNotBlank()) {
                        payload.put("group", config.barkGroup.trim())
                    }
                    val res = postJson(url, payload)
                    check(res.optInt("code", -1) == 200) { res.optString("message", "Bark 请求失败") }
                    "Bark 服务端已受理（设备通知待确认）"
                }
                ForwardingChannels.TELEGRAM -> {
                    val token = config.telegramBotToken()
                    val chatId = config.telegramChatId()
                    require(token.isNotBlank() && chatId.isNotBlank()) { "Telegram 配置不完整，请先配置" }
                    val baseUrl = config.telegramRemoteCustomHost().trim().trimEnd('/')
                        .ifBlank { "https://api.telegram.org" }
                        .let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
                    ForwardingUrlPolicy.requireAllowed(baseUrl, allowPrivateHttp = true)
                    val url = "$baseUrl/bot$token/sendMessage"
                    val payload = JSONObject().put("chat_id", chatId).put("text", "$title\n\n$content")
                    val res = postJson(url, payload)
                    check(res.optBoolean("ok", false)) { res.optString("description", "Telegram 发送失败") }
                    "Telegram 机器人消息推送成功！"
                }
                ForwardingChannels.DISCORD -> {
                    val webhook = config.discordWebhook()
                    require(webhook.isNotBlank()) { "Discord Webhook 不能为空，请先配置" }
                    ForwardingUrlPolicy.requireAllowed(webhook, false)
                    val embed = JSONObject().put("title", title).put("description", content).put("color", 5814783)
                    val payload = JSONObject().put("embeds", org.json.JSONArray().put(embed))
                    postJson(webhook, payload)
                    "Discord 频道消息推送成功！"
                }
                ForwardingChannels.TENCENT_CLOUD -> {
                    val webhook = config.tencentCloudWebhook()
                    val secret = config.tencentCloudSecret()
                    require(webhook.isNotBlank()) { "腾讯云告警 Webhook 不能为空，请先配置" }
                    ForwardingUrlPolicy.requireAllowed(webhook, false)
                    val payload = JSONObject().put("text", "$title\n$content")
                    if (secret.isNotBlank()) payload.put("secret", secret)
                    val res = postJson(webhook, payload)
                    MultiChannelForwardWorker.requireTencentCloudAccepted(res)
                    "腾讯云自定义告警触发成功！"
                }
                ForwardingChannels.CUSTOM_WEBHOOK -> {
                    val url = config.customWebhookUrl()
                    require(url.isNotBlank()) { "自定义 Webhook URL 不能为空，请先配置" }
                    sendCustomWebhookTest(
                        url, config.customWebhookHeaders(), config.customWebhookMethod(),
                        config.customWebhookContentType(), config.customWebhookBodyTemplate(),
                        title, content, now, config
                    )
                    "自定义 Webhook 请求已按配置判定成功，不代表终端送达。"
                }
                ForwardingChannels.SMS_DIRECT -> {
                    val phone = config.smsDirectPhone().trim()
                    require(phone.isNotBlank()) { "短信直发目标号码不能为空，请先配置" }
                    val ownNumbers = buildList {
                        add(config.simOneNumber)
                        add(config.simTwoNumber)
                        runCatching {
                            org.fossify.messages.messaging.SubscriptionResolver
                                .getActiveSubscriptionSnapshots(context)
                                .forEach { add(it.number) }
                        }
                    }
                    require(!SmsDirectBillingPolicy.isSelfNumber(phone, ownNumbers)) {
                        "短信直发测试目标不能是本机 SIM 卡号码，请填写其他接收手机号以防双卡回环扣费"
                    }
                    val mode = config.smsDirectSimMode
                    require(mode in 1..2) { "测试没有接收卡信息，请先选择固定 SIM1 或 SIM2" }
                    val resolved = org.fossify.messages.messaging.SubscriptionResolver.resolve(context,
                        org.fossify.messages.messaging.SimResolutionRequest(explicitSlotIndex = mode - 1, allowFallback = false))
                    require(resolved.resolvedSubscriptionId >= 0) { "指定卡不可用或缺少电话权限，已停止发送" }
                    val testBody = "$title $content"
                    SmsDirectSendGuard.recordOutboundContent(testBody, "sms-direct-test", context = context)
                    context.sendMessageCompat(
                        text = testBody,
                        addresses = listOf(phone),
                        subId = resolved.resolvedSubscriptionId,
                        attachments = emptyList(),
                        propagateErrors = true,
                        triggerType = org.fossify.messages.models.SmsSendTriggerType.SMS_DIRECT_TEST,
                        beforeBillableSubmit = { _ ->
                            SmsDirectSendGuard.recordOutboundContent(testBody, "sms-direct-test", context = context)
                        }
                    )
                    "测试短信已提交，实际发送结果请查看发送记录。"
                }
                ForwardingChannels.CHANNEL_GROUP -> {
                    val members = config.channelGroupMembers()
                    require(members.isNotEmpty()) { "群组中尚未添加任何通道成员，请先点击「⚙️ 配置」选择成员" }
                    val results = mutableListOf<String>()
                    members.distinct().forEach { memberId ->
                        val subRes = sendTest(context, memberId, path)
                        if (subRes.isSuccess) {
                            results.add("✅ ${ForwardingChannels.displayName(memberId)}")
                        } else {
                            results.add("❌ ${ForwardingChannels.displayName(memberId)}: ${subRes.exceptionOrNull()?.message}")
                        }
                    }
                    check(results.none { it.startsWith("❌") }) { "群组测试未全部成功:\n" + results.joinToString("\n") }
                    "群组分发完成:\n" + results.joinToString("\n")
                }
                ForwardingChannels.EMAIL -> {
                    sendEmailTest(
                        host = config.emailHost(),
                        port = config.emailPort,
                        user = config.emailUser(),
                        password = config.emailPassword(),
                        recipientsText = config.emailRecipients(),
                        subject = title,
                        content = content,
                        security = config.emailSecurity
                    )
                    "邮件测试消息已发送！"
                }
                ForwardingChannels.GOTIFY -> {
                    val serverUrl = config.gotifyServerUrl().trim().trimEnd('/')
                    val token = config.gotifyToken()
                    require(serverUrl.isNotBlank() && token.isNotBlank()) { "Gotify URL 或 Token 不能为空" }
                    ForwardingUrlPolicy.requireAllowed(serverUrl, config.gotifyAllowHttp)
                    val res = postJson(
                        "$serverUrl/message?token=${URLEncoder.encode(token.trim(), "UTF-8")}",
                        JSONObject().put("title", title).put("message", content).put("priority", 5)
                    )
                    check(res.optLong("id", -1L) > 0L) { "Gotify 推送失败" }
                    "Gotify 消息推送成功！"
                }
                ForwardingChannels.WEBSOCKET -> {
                    val serverUrl = config.websocketUrl()
                    require(serverUrl.isNotBlank()) { "WebSocket URL 不能为空，请先配置" }
                    sendWebSocketTest(
                        serverUrl,
                        config.websocketToken(),
                        title,
                        content
                    )
                    "WebSocket 消息已加入发送队列（服务端接收待确认）"
                }
                else -> error("该通道请在多实例通道管理中配置并测试：$channelId")
            }
        }
        if (res.isSuccess) {
            history.markSuccess(historyId, res.getOrNull().orEmpty())
        } else {
            history.markFailed(historyId, res.exceptionOrNull()?.message ?: "测试发送失败")
        }
        res
    }

    suspend fun sendTestInstance(context: Context, instance: ForwardingChannelInstance, ancestors: Set<String> = emptySet()): Result<String> = withContext(Dispatchers.IO) {
        val config = MultiForwardConfig(context)
        val node = "instance:${instance.id}"
        if (node in ancestors || ancestors.size >= 16) {
            return@withContext Result.failure(IllegalArgumentException("通道组存在循环引用或嵌套过深"))
        }
        val path = ancestors + node
        val history = ForwardingHistoryStore(context)
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val title = "【SMS Forwarder 测试通知】"
        val content = "这是一条来自 SMS Forwarder 的测试消息\n通道名称: ${instance.name}\n发送时间: $now\n如果您收到此消息，说明该通道实例已成功打通！"

        val historyId = history.registerQueued(
            workId = "test-${System.currentTimeMillis()}::${instance.id}",
            channel = instance.channelType,
            sender = "10086",
            body = "【通道实例测试】$content",
            receivedAt = System.currentTimeMillis(),
            subscriptionId = 1,
            isTest = true
        )

        val res = runCatching {
            when (instance.channelType) {
                ForwardingChannels.PUSHPLUS -> {
                    val token = instance.optString("token")
                    require(token.isNotBlank()) { "PushPlus Token 不能为空，请先配置" }
                    val topic = instance.optString("topic")
                    val res = postJson("https://www.pushplus.plus/send", PushPlusPayload.create(token, topic, title, content))
                    PushPlusPayload.requireAccepted(res)
                    "PushPlus 接口已受理（最终送达以接收端为准）"
                }
                ForwardingChannels.WECHAT_TEST -> {
                    val appId = instance.optString("appId")
                    val appSecret = instance.optString("appSecret")
                    val templateId = instance.optString("templateId")
                    val openId = instance.optString("openId")
                    require(appId.isNotBlank() && appSecret.isNotBlank() && templateId.isNotBlank() && openId.isNotBlank()) {
                        "微信测试号配置不完整，请先配置"
                    }
                    val tokenUrl = "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid=${URLEncoder.encode(appId, "UTF-8")}&secret=${URLEncoder.encode(appSecret, "UTF-8")}"
                    val tokenRes = getJson(tokenUrl)
                    val token = tokenRes.optString("access_token")
                    check(token.isNotBlank()) { tokenRes.optString("errmsg", "获取微信 Token 失败") }

                    val dataObj = JSONObject()
                        .put("title", JSONObject().put("value", title))
                        .put("content", JSONObject().put("value", content))
                        .put("time", JSONObject().put("value", now))
                    val sendPayload = JSONObject()
                        .put("touser", openId)
                        .put("template_id", templateId)
                        .put("data", dataObj)
                    val sendRes = postJson("https://api.weixin.qq.com/cgi-bin/message/template/send?access_token=$token", sendPayload)
                    check(sendRes.optInt("errcode", -1) == 0) { sendRes.optString("errmsg", "微信测试号模板发送失败") }
                    "微信测试号模板消息推送成功！"
                }
                ForwardingChannels.QQ -> {
                    val qmsgKey = instance.optString("qmsgKey")
                    val onebotUrl = instance.optString("onebotUrl")
                    val target = if (qmsgKey.isNotBlank()) qmsgKey else if (onebotUrl.isNotBlank()) onebotUrl else instance.optString("webhook")
                    val type = if (qmsgKey.isNotBlank() || instance.optString("type") == "qmsg") "qmsg" else "onebot"
                    require(target.isNotBlank()) { "QQ 消息配置不能为空，请先配置" }
                    val text = "$title\n$content"
                    if (type == "qmsg" || !target.startsWith("http")) {
                        QmsgSender.send(target, text)
                    } else {
                        val targetType = instance.optString("targetType").ifBlank {
                            if (instance.optString("groupId").isNotBlank()) "group" else "private"
                        }
                        val targetId = instance.optString("targetId")
                            .ifBlank { instance.optString("userId") }
                            .ifBlank { instance.optString("groupId") }
                        ForwardingUrlPolicy.requireAllowed(target, target.startsWith("http://"))
                        if (targetId.isBlank() && (target.contains("user_id=") || target.contains("group_id="))) {
                            val accessToken = instance.optString("accessToken")
                            val headers = if (accessToken.isBlank()) emptyMap() else {
                                mapOf("Authorization" to "Bearer ${accessToken.trim()}")
                            }
                            val response = postJson(target, JSONObject().put("message", text).put("auto_escape", false), headers)
                            if (response.has("retcode")) {
                                check(response.optInt("retcode", -1) == 0) {
                                    response.optString("message").ifBlank { response.optString("wording", "OneBot 11 发送失败") }
                                }
                            }
                        } else {
                            require(targetId.isNotBlank()) { "OneBot 11 必须配置 user_id 或 group_id" }
                            val isGroup = targetType == "group"
                            val action = if (isGroup) "send_group_msg" else "send_private_msg"
                            val idField = if (isGroup) "group_id" else "user_id"
                            val baseUrl = target.trim().trimEnd('/')
                                .removeSuffix("/send_private_msg")
                                .removeSuffix("/send_group_msg")
                            val payload = JSONObject()
                                .put(idField, targetId.toLongOrNull() ?: targetId)
                                .put("message", text)
                                .put("auto_escape", false)
                            val accessToken = instance.optString("accessToken")
                            val headers = if (accessToken.isBlank()) emptyMap() else {
                                mapOf("Authorization" to "Bearer ${accessToken.trim()}")
                            }
                            val response = postJson("$baseUrl/$action", payload, headers)
                            check(response.optInt("retcode", -1) == 0 && response.optString("status") == "ok") {
                                response.optString("message").ifBlank { response.optString("wording", "OneBot 11 发送失败") }
                            }
                        }
                    }
                    if (type == "qmsg") "Qmsg 已受理（可凭消息 ID 查询最终回执）" else "QQ 消息已成功推送！"
                }
                ForwardingChannels.WECOM, ForwardingChannels.WECOM_APP -> {
                    val corpId = instance.optString("corpId")
                    val agentId = instance.optString("agentId")
                    val secret = instance.optString("secret")
                    val toUser = instance.optString("toUser")
                    require(corpId.isNotBlank() && agentId.isNotBlank() && secret.isNotBlank() && toUser.isNotBlank()) {
                        "企业微信应用号配置不完整，请先配置"
                    }
                    val tokenUrl = "https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid=${URLEncoder.encode(corpId, "UTF-8")}&corpsecret=${URLEncoder.encode(secret, "UTF-8")}"
                    val tokenRes = getJson(tokenUrl)
                    val token = tokenRes.optString("access_token")
                    check(token.isNotBlank()) { tokenRes.optString("errmsg", "获取企微 Token 失败") }

                    val sendPayload = JSONObject()
                        .put("touser", toUser)
                        .put("msgtype", "text")
                        .put("agentid", agentId.trim().toLongOrNull() ?: 0L)
                        .put("text", JSONObject().put("content", "$title\n$content"))
                        .put("safe", 0)
                    val sendRes = postJson("https://qyapi.weixin.qq.com/cgi-bin/message/send?access_token=$token", sendPayload)
                    check(sendRes.optInt("errcode", -1) == 0) { sendRes.optString("errmsg", "企业微信发送失败") }
                    "企业微信应用号消息推送成功！"
                }
                ForwardingChannels.WECOM_BOT -> {
                    val webhook = instance.optString("webhook")
                    require(webhook.isNotBlank()) { "企业微信群机器人 Webhook 不能为空，请先配置" }
                    val payload = JSONObject()
                        .put("msgtype", "text")
                        .put("text", JSONObject().put("content", "$title\n$content"))
                    val res = postJson(webhook, payload)
                    check(res.optInt("errcode", -1) == 0) { res.optString("errmsg", "企微群机器人响应失败") }
                    "企业微信群机器人推送成功！"
                }
                ForwardingChannels.WECOM_STREAM -> {
                    val chatId = instance.optString("chatId")
                    val sourceInstanceId = instance.optString("sourceInstanceId")
                    require(chatId.isNotBlank()) { "企业微信智能机器人推送目标 ChatID / UserID 不能为空，请先配置" }
                    val result = org.fossify.messages.remote.runtime.RemoteSourceRuntimeManager
                        .getInstance(context)
                        .sendWeComPush(sourceInstanceId, chatId, "$title\n$content")
                    check(result.isSuccess) {
                        result.weComErrorCode?.let { "${result.message}（错误码 $it）" } ?: result.message
                    }
                    "企业微信智能机器人 (长连接) 测试消息推送成功！"
                }
                ForwardingChannels.FEISHU_APP -> {
                    val appId = instance.optString("appId")
                    val appSecret = instance.optString("appSecret")
                    val receiveId = instance.optString("receiveId").trim()
                    require(appId.isNotBlank() && appSecret.isNotBlank() && receiveId.isNotBlank()) {
                        "飞书自建应用配置不完整，请先配置"
                    }
                    val authUrl = "https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal"
                    val authRes = postJson(authUrl, JSONObject().put("app_id", appId).put("app_secret", appSecret))
                    val token = authRes.optString("tenant_access_token")
                    check(token.isNotBlank()) { authRes.optString("msg", "获取飞书 Token 失败") }

                    val receiveIdType = MultiChannelForwardWorker.inferFeishuReceiveIdType(receiveId)
                    val msgUrl = "https://open.feishu.cn/open-apis/im/v1/messages?receive_id_type=$receiveIdType"
                    val sendPayload = JSONObject()
                        .put("receive_id", receiveId)
                        .put("msg_type", "text")
                        .put("content", JSONObject().put("text", "$title\n$content").toString())
                    val res = postJson(msgUrl, sendPayload, mapOf("Authorization" to "Bearer $token"))
                    check(res.optInt("code", -1) == 0) { res.optString("msg", "飞书发送失败") }
                    "飞书自建应用消息推送成功！"
                }
                ForwardingChannels.FEISHU, ForwardingChannels.FEISHU_BOT -> {
                    val webhook = instance.optString("webhook")
                    val secret = instance.optString("secret")
                    require(webhook.isNotBlank()) { "飞书群机器人 Webhook 不能为空，请先配置" }
                    val payload = JSONObject()
                        .put("msg_type", "text")
                        .put("content", JSONObject().put("text", "$title\n$content"))
                    if (secret.isNotBlank()) {
                        val timestamp = System.currentTimeMillis() / 1000
                        val stringToSign = "$timestamp\n$secret"
                        val mac = Mac.getInstance("HmacSHA256")
                        mac.init(SecretKeySpec(stringToSign.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
                        val sign = Base64.encodeToString(mac.doFinal(ByteArray(0)), Base64.NO_WRAP)
                        payload.put("timestamp", timestamp.toString()).put("sign", sign)
                    }
                    val res = postJson(webhook, payload)
                    val code = if (res.has("StatusCode")) res.optInt("StatusCode", -1) else res.optInt("code", -1)
                    check(code == 0) { res.optString("msg", res.optString("StatusMessage", "飞书群机器人拒绝请求")) }
                    "飞书群机器人推送成功！"
                }
                ForwardingChannels.DINGTALK -> {
                    val webhook = instance.optString("webhook")
                    val secret = instance.optString("secret")
                    require(webhook.isNotBlank()) { "钉钉群机器人 Webhook 不能为空，请先配置" }
                    val timestamp = System.currentTimeMillis()
                    val signedUrl = if (secret.isBlank()) webhook else {
                        val mac = Mac.getInstance("HmacSHA256")
                        mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
                        val signData = "$timestamp\n$secret".toByteArray(StandardCharsets.UTF_8)
                        val sign = Base64.encodeToString(mac.doFinal(signData), Base64.NO_WRAP)
                        val sep = if (webhook.contains('?')) '&' else '?'
                        "$webhook${sep}timestamp=$timestamp&sign=${URLEncoder.encode(sign, "UTF-8")}"
                    }
                    val payload = JSONObject()
                        .put("msgtype", "text")
                        .put("text", JSONObject().put("content", "$title\n$content"))
                    val res = postJson(signedUrl, payload)
                    check(res.optInt("errcode", -1) == 0) { res.optString("errmsg", "钉钉群机器人拒绝请求") }
                    "钉钉群机器人推送成功！"
                }
                ForwardingChannels.BARK -> {
                    val server = instance.optString("serverUrl").trim().trimEnd('/')
                    val key = instance.optString("deviceKey").trim()
                    require(server.isNotBlank() && key.isNotBlank()) { "Bark URL 或 DeviceKey 不能为空，请先配置" }
                    val allowHttp = instance.optBoolean("allowHttp", server.startsWith("http://", ignoreCase = true))
                    ForwardingUrlPolicy.requireAllowed(server.trim().trimEnd('/'), allowHttp)
                    val url = "$server/${URLEncoder.encode(key, "UTF-8")}"
                    val payload = JSONObject().put("title", title).put("body", content)
                    val level = instance.optString("level", "active").trim()
                    if (level in setOf("active", "timeSensitive", "critical", "passive")) {
                        payload.put("level", level)
                    }
                    val group = instance.optString("group", "").trim()
                    if (group.isNotBlank()) {
                        payload.put("group", group)
                    }
                    val res = postJson(url, payload)
                    check(res.optInt("code", -1) == 200) { res.optString("message", "Bark 请求失败") }
                    "Bark 服务端已受理（设备通知待确认）"
                }
                ForwardingChannels.TELEGRAM -> {
                    val token = instance.optString("botToken")
                    val chatId = instance.optString("chatId")
                    require(token.isNotBlank() && chatId.isNotBlank()) { "Telegram 配置不完整，请先配置" }
                    val baseUrl = instance.optString("customHost", config.telegramRemoteCustomHost())
                        .trim()
                        .trimEnd('/')
                        .ifBlank { "https://api.telegram.org" }
                        .let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
                    ForwardingUrlPolicy.requireAllowed(baseUrl, allowPrivateHttp = true)
                    val url = "$baseUrl/bot$token/sendMessage"
                    val payload = JSONObject().put("chat_id", chatId).put("text", "$title\n\n$content")
                    val res = postJson(url, payload)
                    check(res.optBoolean("ok", false)) { res.optString("description", "Telegram 发送失败") }
                    "Telegram 机器人消息推送成功！"
                }
                ForwardingChannels.DISCORD -> {
                    val webhook = instance.optString("webhook")
                    require(webhook.isNotBlank()) { "Discord Webhook 不能为空，请先配置" }
                    ForwardingUrlPolicy.requireAllowed(webhook, false)
                    val embed = JSONObject().put("title", title).put("description", content).put("color", 5814783)
                    val payload = JSONObject().put("embeds", org.json.JSONArray().put(embed))
                    postJson(webhook, payload)
                    "Discord 频道消息推送成功！"
                }
                ForwardingChannels.TENCENT_CLOUD -> {
                    val webhook = instance.optString("webhook")
                    val secret = instance.optString("secret")
                    require(webhook.isNotBlank()) { "腾讯云告警 Webhook 不能为空，请先配置" }
                    ForwardingUrlPolicy.requireAllowed(webhook, false)
                    val payload = JSONObject().put("text", "$title\n$content")
                    if (secret.isNotBlank()) payload.put("secret", secret)
                    val res = postJson(webhook, payload)
                    MultiChannelForwardWorker.requireTencentCloudAccepted(res)
                    "腾讯云自定义告警触发成功！"
                }
                ForwardingChannels.CUSTOM_WEBHOOK -> {
                    val url = instance.optString("url")
                    require(url.isNotBlank()) { "自定义 Webhook URL 不能为空，请先配置" }
                    sendCustomWebhookTest(
                        url, instance.optString("headers"), instance.optString("method", "POST"),
                        instance.optString("contentType", "application/json"),
                        instance.optString("bodyTemplate", MultiForwardConfig.DEFAULT_CUSTOM_WEBHOOK_BODY),
                        title, content, now, config,
                        instance.optString("successMode", "http"),
                        instance.optString("successField"), instance.optString("successValue")
                    )
                    "自定义 Webhook 请求已按配置判定成功，不代表终端送达。"
                }
                ForwardingChannels.GOTIFY -> {
                    val serverUrl = instance.optString("serverUrl").trim().trimEnd('/')
                    val token = instance.optString("token")
                    require(serverUrl.isNotBlank() && token.isNotBlank()) { "Gotify URL 或 Token 不能为空" }
                    val allowHttp = instance.optBoolean("allowHttp", serverUrl.startsWith("http://", ignoreCase = true))
                    ForwardingUrlPolicy.requireAllowed(serverUrl, allowHttp)
                    val res = postJson(
                        "$serverUrl/message?token=${URLEncoder.encode(token.trim(), "UTF-8")}",
                        JSONObject().put("title", title).put("message", content).put("priority", 5)
                    )
                    check(res.optLong("id", -1L) > 0L) { "Gotify 推送失败" }
                    "Gotify 消息推送成功！"
                }
                ForwardingChannels.WXPUSHER -> {
                    WxPusherSender.send(instance.optString("appToken"), instance.optString("targetId"), title, content)
                    "WxPusher 已创建发送任务（最终送达以接收端为准）"
                }
                ForwardingChannels.NTFY -> {
                    val serverUrl = instance.optString("serverUrl").trim().ifBlank { "https://ntfy.sh" }.trimEnd('/')
                    val topic = instance.optString("topic")
                    val token = instance.optString("token")
                    val priority = instance.optString("priority").ifBlank { "default" }
                    require(topic.isNotBlank()) { "ntfy Topic 不能为空，请先配置" }
                    ForwardingUrlPolicy.requireAllowed(serverUrl, serverUrl.startsWith("http://"))
                    val headers = mutableMapOf(
                        "Title" to NtfyProtocol.titleHeader(title),
                        "Priority" to NtfyProtocol.asciiHeaderValue(priority).ifBlank { "default" }
                    )
                    if (token.isNotBlank()) headers["Authorization"] = "Bearer ${token.trim()}"
                    NtfyProtocol.tagsHeader(instance.optString("tags")).takeIf { it.isNotBlank() }?.let { headers["Tags"] = it }
                    NtfyProtocol.asciiHeaderValue(instance.optString("clickUrl")).takeIf { it.isNotBlank() }?.let { headers["Click"] = it }
                    postText(
                        "$serverUrl/${NtfyProtocol.requireTopic(topic)}",
                        content,
                        headers
                    )
                    "ntfy 服务端已受理（设备通知待确认）"
                }
                ForwardingChannels.WEBSOCKET -> {
                    sendWebSocketTest(
                        instance.optString("serverUrl"),
                        instance.optString("token"),
                        title,
                        content
                    )
                    "WebSocket 消息已加入发送队列（服务端接收待确认）"
                }
                ForwardingChannels.MQTT -> {
                    val brokerUrl = instance.optString("brokerUrl")
                    val topic = instance.optString("topic")
                    require(brokerUrl.isNotBlank() && topic.isNotBlank()) { "MQTT Broker 地址和 Topic 不能为空" }
                    val testPayload = JSONObject()
                        .put("title", title)
                        .put("content", content)
                        .put("sender", "10086")
                        .put("time", System.currentTimeMillis())
                        .toString()
                    MqttProtocol.publishOnce(
                        brokerUrl = brokerUrl,
                        topic = topic,
                        payload = testPayload,
                        username = instance.optString("username"),
                        password = instance.optString("password"),
                        qos = instance.optInt("qos", 1),
                        retain = instance.optBoolean("retain", false),
                    )
                    "MQTT Broker 已受理测试消息！"
                }
                ForwardingChannels.EMAIL -> {
                    val port = instance.optInt("port", 465)
                    val security = instance.optInt(
                        "security",
                        if (port == 587) MultiForwardConfig.EMAIL_SECURITY_STARTTLS else MultiForwardConfig.EMAIL_SECURITY_SSL
                    )
                    sendEmailTest(
                        host = instance.optString("host"),
                        port = port,
                        user = instance.optString("user"),
                        password = instance.optString("password"),
                        recipientsText = instance.optString("recipients"),
                        subject = title,
                        content = content,
                        security = security
                    )
                    "邮件测试消息已发送！"
                }
                ForwardingChannels.SERVERCHAN3 -> {
                    val sendKey = instance.optString("sendKey").trim()
                    require(sendKey.isNotBlank()) { "Server酱³ SendKey 不能为空，请先配置" }
                    val tags = instance.optString("tags").trim()
                    val url = if (sendKey.startsWith("http://") || sendKey.startsWith("https://")) {
                        ForwardingUrlPolicy.requireAllowed(sendKey, allowPrivateHttp = false)
                        sendKey
                    } else {
                        val match = Regex("""^sctp(\d+)t""").find(sendKey)
                        val uid = match?.groupValues?.get(1)
                        if (uid != null) {
                            "https://$uid.push.ft07.com/send/${URLEncoder.encode(sendKey, "UTF-8")}.send"
                        } else {
                            "https://push.ft07.com/send/${URLEncoder.encode(sendKey, "UTF-8")}.send"
                        }
                    }
                    val payload = JSONObject()
                        .put("title", title)
                        .put("desp", content)
                    if (tags.isNotBlank()) {
                        payload.put("tags", tags)
                    }
                    val res = postJson(url, payload)
                    ServerChan3Protocol.requireAccepted(res)
                    "Server酱³ 服务端已受理，请检查客户端通知。"
                }
                ForwardingChannels.SMS_DIRECT -> {
                    val phone = instance.optString("phone").trim()
                    require(phone.isNotBlank()) { "短信直发目标号码不能为空，请先配置" }
                    val ownNumbers = buildList {
                        add(config.simOneNumber)
                        add(config.simTwoNumber)
                        runCatching {
                            org.fossify.messages.messaging.SubscriptionResolver
                                .getActiveSubscriptionSnapshots(context)
                                .forEach { add(it.number) }
                        }
                    }
                    require(!SmsDirectBillingPolicy.isSelfNumber(phone, ownNumbers)) {
                        "短信直发测试目标不能是本机 SIM 卡号码，请填写其他接收手机号以防双卡回环扣费"
                    }
                    val mode = instance.optInt("simMode", config.smsDirectSimMode)
                    require(mode in 1..2) { "测试没有接收卡信息，请先选择固定 SIM1 或 SIM2" }
                    val resolved = org.fossify.messages.messaging.SubscriptionResolver.resolve(context,
                        org.fossify.messages.messaging.SimResolutionRequest(explicitSlotIndex = mode - 1, allowFallback = false))
                    require(resolved.resolvedSubscriptionId >= 0) { "指定卡不可用或缺少电话权限，已停止发送" }
                    val testBody = "$title $content"
                    SmsDirectSendGuard.recordOutboundContent(testBody, "sms-direct-test", context = context)
                    context.sendMessageCompat(
                        text = testBody,
                        addresses = listOf(phone),
                        subId = resolved.resolvedSubscriptionId,
                        attachments = emptyList(),
                        propagateErrors = true,
                        triggerType = org.fossify.messages.models.SmsSendTriggerType.SMS_DIRECT_TEST,
                        beforeBillableSubmit = { _ ->
                            SmsDirectSendGuard.recordOutboundContent(testBody, "sms-direct-test", context = context)
                        }
                    )
                    "测试短信已提交，实际发送结果请查看发送记录。"
                }
                ForwardingChannels.CHANNEL_GROUP -> {
                    val members = runCatching {
                        val array = JSONObject(instance.configJson).optJSONArray("members") ?: org.json.JSONArray()
                        buildList {
                            for (i in 0 until array.length()) {
                                array.optString(i).trim().takeIf(String::isNotBlank)?.let(::add)
                            }
                        }
                    }.getOrDefault(emptyList())
                    require(members.isNotEmpty()) { "通道组中尚未添加任何成员通道" }
                    val repo = org.fossify.messages.forwarding.repository.ChannelRepository.getInstance(context)
                    val results = mutableListOf<String>()
                    val mode = instance.optString("executionMode", "all")
                    var anySuccess = false
                    var unknown = false
                    for (memberId in members.distinct()) {
                        val member = repo.getInstanceById(memberId)
                        val result = if (member != null && member.enabled) sendTestInstance(context, member, path)
                            else Result.failure(IllegalArgumentException("成员已停用或不存在"))
                        val success = result.isSuccess
                        anySuccess = anySuccess || success
                        unknown = unknown || result.exceptionOrNull()?.let(DeliveryFailurePolicy::isUnknown) == true
                        results += if (success) "✅ ${member?.name ?: memberId}" else "❌ ${member?.name ?: memberId}: ${result.exceptionOrNull()?.message}"
                        val status = if (unknown) "unknown" else if (success) "success" else "failed"
                        if (!GroupExecutionPolicy.shouldContinue(mode, status)) break
                    }
                    check(!unknown && (if (mode == GroupExecutionPolicy.UNTIL_SUCCESS) anySuccess else results.none { it.startsWith("❌") })) { "群组实例测试未全部成功:\n" + results.joinToString("\n") }
                    "群组实例分发完成:\n" + results.joinToString("\n")
                }
                else -> error("该通道暂不支持实例测试：${instance.channelType}")
            }
        }
        if (res.isSuccess) {
            history.markSuccess(historyId, res.getOrNull().orEmpty())
        } else {
            history.markFailed(historyId, res.exceptionOrNull()?.message ?: "测试发送失败")
        }
        res
    }

    private fun postJson(urlString: String, payload: JSONObject, headers: Map<String, String> = emptyMap()): JSONObject =
        ForwardingHttpClient.requestJson(
            url = urlString,
            method = "POST",
            payload = payload,
            headers = headers,
            connectTimeoutMs = 8_000,
            readTimeoutMs = 8_000,
        )

    private fun parseCustomHeaders(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val jsonHeaders = runCatching {
            val json = JSONObject(raw)
            buildMap {
                json.keys().forEach { key ->
                    val name = key.trim()
                    val value = json.optString(key).trim()
                    if (name.isNotBlank() && value.isNotBlank()) put(name, value)
                }
            }
        }.getOrNull()
        if (!jsonHeaders.isNullOrEmpty()) return jsonHeaders

        return buildMap {
            raw.lineSequence().forEach { line ->
                val separator = line.indexOf(':')
                if (separator > 0) {
                    val name = line.substring(0, separator).trim()
                    val value = line.substring(separator + 1).trim()
                    if (name.isNotBlank() && value.isNotBlank()) put(name, value)
                }
            }
        }
    }

    private fun sendCustomWebhookTest(
        url: String,
        headersValue: String,
        methodValue: String,
        contentTypeValue: String,
        template: String,
        title: String,
        content: String,
        time: String,
        config: MultiForwardConfig,
        successMode: String = "http",
        successField: String = "",
        successValue: String = "",
    ) {
        val successRule = WebhookSuccessRule(successMode, successField, successValue)
        successRule.validate()
        val normalizedUrl = url.trim()
        val allowPrivateHttp = normalizedUrl.startsWith("http://", ignoreCase = true)
        val method = methodValue.trim().uppercase().ifBlank { "POST" }
        require(method in setOf("GET", "POST", "PUT")) { "请求方式仅支持 GET、POST 或 PUT" }
        val contentType = contentTypeValue.trim().ifBlank { "application/json" }
        fun percentEncoded(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        fun formEncoded(value: String): String = URLEncoder.encode(value, "UTF-8")
        fun encoded(value: String): String = when {
            method == "GET" -> percentEncoded(value)
            contentType.contains("json", ignoreCase = true) -> JSONObject.quote(value).removeSurrounding("\"")
            contentType.contains("x-www-form-urlencoded", ignoreCase = true) -> formEncoded(value)
            else -> value
        }
        val simText = config.simOneLabel.ifBlank { "SIM1 · 中国移动（模拟）" }
        val receiverText = config.simOneNumber.ifBlank { "13800138000（模拟）" }
        val renderedBaseUrl = WebhookTemplateRenderer.render(
            normalizedUrl,
            mapOf(
                "title" to percentEncoded(title), "msg" to percentEncoded(content),
                "from" to percentEncoded("10086"), "time" to percentEncoded(time),
                "sim" to percentEncoded(simText), "sim_slot" to percentEncoded("SIM1"),
                "receiver" to percentEncoded(receiverText)
            )
        )
        ForwardingUrlPolicy.requireAllowed(renderedBaseUrl, allowPrivateHttp)
        val effectiveTemplate = if (method == "GET" &&
            (template.isBlank() || template.trim() == MultiForwardConfig.DEFAULT_CUSTOM_WEBHOOK_BODY)
        ) {
            ""
        } else {
            template.ifBlank { MultiForwardConfig.DEFAULT_CUSTOM_WEBHOOK_BODY }
        }
        val body = if (effectiveTemplate.isBlank()) "" else WebhookTemplateRenderer.render(
            effectiveTemplate,
            mapOf(
                "title" to encoded(title), "msg" to encoded(content),
                "from" to encoded("10086"), "time" to encoded(time),
                "sim" to encoded(simText), "sim_slot" to encoded("SIM1"),
                "receiver" to encoded(receiverText)
            )
        )
        val requestUrl = if (method == "GET" && body.isNotBlank()) {
            WebhookRequestUrl.appendQuery(renderedBaseUrl, body).also {
                ForwardingUrlPolicy.requireAllowed(it, allowPrivateHttp)
            }
        } else renderedBaseUrl
        val customHeaders = LinkedHashMap<String, String>()
        customHeaders["Accept"] = "application/json, text/plain, */*"
        parseCustomHeaders(headersValue).forEach { (name, value) -> customHeaders[name] = value }
        val effectiveContentType = customHeaders.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value
            ?: "$contentType; charset=utf-8"
        val res = ForwardingHttpClient.executeRaw(
            url = requestUrl,
            method = method,
            bodyText = if (method != "GET") body else null,
            contentType = effectiveContentType,
            headers = customHeaders,
            connectTimeoutMs = 8_000,
            readTimeoutMs = 8_000,
        )
        successRule.requireAccepted(res.statusCode, res.body)
    }

    private fun sendWebSocketTest(serverUrl: String, token: String, title: String, content: String) {
        require(serverUrl.isNotBlank()) { "WebSocket 地址不能为空" }
        val payload = JSONObject()
            .put("title", title)
            .put("content", content)
            .put("token", token)
            .put("time", System.currentTimeMillis())
        if (serverUrl.startsWith("http://") || serverUrl.startsWith("https://")) {
            ForwardingUrlPolicy.requireAllowed(serverUrl, serverUrl.startsWith("http://"))
            postJson(serverUrl, payload)
            return
        }
        require(serverUrl.startsWith("ws://") || serverUrl.startsWith("wss://")) { "WebSocket 地址格式错误" }
        val policyUrl = if (serverUrl.startsWith("wss://")) {
            "https://${serverUrl.removePrefix("wss://")}"
        } else {
            "http://${serverUrl.removePrefix("ws://")}"
        }
        ForwardingUrlPolicy.requireAllowed(policyUrl, serverUrl.startsWith("ws://"))
        val openLatch = CountDownLatch(1)
        val closeLatch = CountDownLatch(1)
        val sent = AtomicBoolean(false)
        val closedCleanly = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val client = ForwardingHttpClient.webSocketClient(connectTimeoutSec = 8L, readTimeoutSec = 10L)
        val request = Request.Builder().url(serverUrl).apply {
            if (token.isNotBlank()) {
                header("Authorization", "Bearer ${token.trim()}")
                header("X-Token", token.trim())
            }
        }.build()
        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val queued = webSocket.send(payload.toString())
                sent.set(queued)
                openLatch.countDown()
                if (!queued) {
                    webSocket.cancel()
                    closeLatch.countDown()
                    return
                }
                webSocket.close(1000, "test sent")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
                closedCleanly.set(true)
                closeLatch.countDown()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                closedCleanly.set(true)
                closeLatch.countDown()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!closedCleanly.get()) {
                    failure.compareAndSet(null, t)
                }
                openLatch.countDown()
                closeLatch.countDown()
            }
        })
        val connected = openLatch.await(8, TimeUnit.SECONDS)
        if (!connected) {
            ws.cancel()
            failure.get()?.let { throw it }
            error("WebSocket 连接超时")
        }
        failure.get()?.let { throw it }
        check(sent.get()) { "WebSocket 测试消息发送失败" }
        val closeCompleted = closeLatch.await(3, TimeUnit.SECONDS)
        if (!closeCompleted) {
            val remaining = ws.queueSize()
            ws.cancel()
            failure.get()?.let { throw it }
            check(remaining == 0L) { "WebSocket 测试消息发送超时" }
        } else {
            failure.get()?.let { throw it }
        }
    }

    private fun sendEmailTest(
        host: String, port: Int, user: String, password: String,
        recipientsText: String, subject: String, content: String,
        security: Int = if (port == 587) MultiForwardConfig.EMAIL_SECURITY_STARTTLS else MultiForwardConfig.EMAIL_SECURITY_SSL
    ) = SmtpSender.send(host, port, security, user, password, recipientsText, subject, content)

    private fun postText(urlString: String, body: String, headers: Map<String, String> = emptyMap()) {
        val merged = LinkedHashMap<String, String>()
        merged["Accept"] = "application/json"
        headers.forEach { (k, v) -> merged[k] = v }
        val res = ForwardingHttpClient.executeRaw(
            url = urlString,
            method = "POST",
            bodyText = body,
            contentType = "text/plain; charset=utf-8",
            headers = merged,
            connectTimeoutMs = 8_000,
            readTimeoutMs = 8_000,
        )
        check(res.statusCode in 200..299) { "ntfy HTTP ${res.statusCode}: ${res.body.take(200)}" }
    }

    private fun getJson(urlString: String): JSONObject =
        ForwardingHttpClient.requestJson(
            url = urlString,
            method = "GET",
            payload = null,
            connectTimeoutMs = 8_000,
            readTimeoutMs = 8_000,
        )
}
