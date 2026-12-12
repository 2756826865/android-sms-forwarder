package org.fossify.messages.remote

import android.util.Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

class DingTalkStreamClient(
    private val clientId: String,
    private val clientSecret: String,
    private val customPrefix: String = "",
    private val onCommand: (DingTalkRemoteCommand) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onWhitelistRequest: (DingTalkWhitelistRequest) -> Unit,
    isOffline: () -> Boolean = { false },
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private var webSocket: WebSocket? = null
    private val connectionGeneration = java.util.concurrent.atomic.AtomicLong()
    private val networkWakeup = ReconnectWakeup(isOffline)
    private val running = AtomicBoolean(false)

    fun start() {
        if (!running.compareAndSet(false, true)) return
        connectLoop()
    }

    fun onNetworkChanged() {
        if (!running.get()) return
        webSocket?.cancel()
        networkWakeup.signal()
    }

    fun stop() {
        running.set(false)
        connectionGeneration.incrementAndGet()
        networkWakeup.signal()
        webSocket?.close(1000, "client stop")
        webSocket?.cancel()
        webSocket = null
        http.dispatcher.cancelAll()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun connectLoop() {
        Thread {
            val backoff = StreamReconnectBackoff()
            while (running.get()) {
                backoff.beginAttempt()
                try {
                    onStatus("正在连接 DingTalk Stream…")
                    openAndListen(backoff)
                } catch (error: Throwable) {
                    Log.e(TAG, "DingTalk stream connection failed", error)
                    if (running.get()) {
                        val errorMsg = error.message ?: error.javaClass.simpleName
                        val tip = if (errorMsg.contains("connection abort", ignoreCase = true)) {
                            "连接被终止 · 建议排查：①钉钉机器人是否开启【Stream模式】；②是否有其他设备登录同个 Client ID"
                        } else {
                            "连接失败：$errorMsg"
                        }
                        onStatus(tip)
                    }
                }
                if (running.get()) {
                    try {
                        networkWakeup.await(backoff.nextDelayMillis())
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }.apply {
            name = "dingtalk-stream"
            isDaemon = true
            start()
        }
    }

    private fun openAndListen(backoff: StreamReconnectBackoff) {
        val connectionToken = connectionGeneration.incrementAndGet()
        webSocket?.close(1000, "reconnecting")
        webSocket = null
        val openResult = openConnection()
        val endpoint = openResult.getString("endpoint")
        val ticket = openResult.getString("ticket")
        val wsUrl = buildWebSocketUrl(endpoint, ticket)
        val latch = java.util.concurrent.CountDownLatch(1)
        val request = Request.Builder().url(wsUrl).build()
        webSocket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!running.get() || connectionGeneration.get() != connectionToken) {
                    return
                }
                if (running.get()) {
                    backoff.onConnected()
                    onStatus("已连接 · 等待机器人消息")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!running.get() || connectionGeneration.get() != connectionToken) {
                    return
                }
                if (running.get()) {
                    handleMessage(webSocket, text)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (!running.get() || connectionGeneration.get() != connectionToken) {
                    return
                }
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!running.get() || connectionGeneration.get() != connectionToken) {
                    latch.countDown()
                    return
                }
                if (running.get()) {
                    onStatus("连接已断开：$reason")
                }
                latch.countDown()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!running.get() || connectionGeneration.get() != connectionToken) {
                    latch.countDown()
                    return
                }
                if (running.get()) {
                    val msg = t.message ?: t.javaClass.simpleName
                    val tip = if (msg.contains("connection abort", ignoreCase = true)) {
                        "连接被服务端终止 · 请检查钉钉开放平台后台【消息接收模式】是否已选为【Stream模式】"
                    } else {
                        "连接异常：$msg"
                    }
                    onStatus(tip)
                }
                latch.countDown()
            }
        })
        latch.await()
    }

    private fun openConnection(): JSONObject {
        val payload = JSONObject()
            .put("clientId", clientId)
            .put("clientSecret", clientSecret)
            .put(
                "subscriptions",
                JSONArray().put(
                    JSONObject()
                        .put("topic", BOT_MESSAGE_TOPIC)
                        .put("type", "CALLBACK"),
                ),
            )
            .put("ua", "android-sms-forwarder/1.2.7")
        val request = Request.Builder()
            .url(OPEN_CONNECTION_URL)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .build()
        val boundedClient = http.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
        boundedClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            check(response.isSuccessful && body.isNotBlank()) {
                "注册连接失败 HTTP ${response.code}: $body"
            }
            return JSONObject(body)
        }
    }

    private fun handleMessage(webSocket: WebSocket, raw: String) {
        if (!running.get()) return
        val envelope = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val type = envelope.optString("type")
        val headers = envelope.optJSONObject("headers") ?: JSONObject()
        val topic = headers.optString("topic")
        val messageId = headers.optString("messageId")

        when {
            type == "SYSTEM" && topic == "ping" -> {
                val pingData = runCatching {
                    JSONObject(envelope.optString("data"))
                }.getOrDefault(JSONObject())
                reply(webSocket, messageId, pingData)
            }
            type == "SYSTEM" && topic == "disconnect" -> {
                onStatus("服务端请求重连")
                webSocket.close(1000, "server disconnect")
            }
            type == "CALLBACK" && topic == BOT_MESSAGE_TOPIC -> {
                val dataText = envelope.optString("data")
                val data = runCatching { JSONObject(dataText) }.getOrNull() ?: JSONObject()
                val content = data.optJSONObject("text")?.optString("content").orEmpty().trim()
                val commandMessageId = messageId
                    .ifBlank { data.optString("msgId") }
                    .ifBlank { data.optString("messageId") }
                val senderId = data.optString("senderStaffId").ifBlank { data.optString("senderId") }
                val senderNick = data.optString("senderNick")
                val conversationId = data.optString("conversationId")
                val conversationType = data.optString("conversationType")
                val sessionWebhook = data.optString("sessionWebhook")
                val isInAtList = data.optBoolean("isInAtList", false)
                val rawCreateAt = data.optLong("createAt", 0L)
                val createdAt = when {
                    rawCreateAt >= 1_000_000_000_000L -> rawCreateAt
                    rawCreateAt > 0L -> rawCreateAt * 1000L
                    else -> 0L
                }
                val cleanContent = RemoteSmsCommand.stripLeadingMentionBeforePrefix(content, customPrefix)

                val identityKind = DingTalkWhitelistRequest.parseKind(cleanContent)
                    ?: DingTalkWhitelistRequest.parseKind(content)
                if (identityKind != null) {
                    reply(webSocket, messageId, JSONObject().put("response", JSONObject.NULL))
                    onWhitelistRequest(
                        DingTalkWhitelistRequest(
                            messageId = commandMessageId,
                            kind = identityKind,
                            senderStaffId = data.optString("senderStaffId"),
                            senderId = data.optString("senderId"),
                            conversationId = conversationId,
                            isGroup = conversationType == "2",
                            isMentioned = isInAtList,
                            sessionWebhook = sessionWebhook,
                        )
                    )
                    return
                }

                // ACK stream frame promptly so HTTP query/receipt reply never triggers DingTalk callback timeout
                reply(webSocket, messageId, JSONObject().put("response", JSONObject.NULL))

                val parsedCmd = RemoteSmsCommand.parse(cleanContent, customPrefix)
                    ?: RemoteSmsCommand.parse(content, customPrefix)
                val isQuery = parsedCmd == null && (
                    RemoteQueryExecutor.parseQuery(cleanContent, customPrefix) != null ||
                        RemoteQueryExecutor.parseQuery(content, customPrefix) != null
                    )
                if (parsedCmd != null || isQuery) {
                    if (commandMessageId.isBlank()) {
                        onStatus("忽略缺少 messageId 的钉钉远程指令")
                    } else {
                        onCommand(
                            DingTalkRemoteCommand(
                                messageId = commandMessageId,
                                command = parsedCmd ?: RemoteSmsCommand("", ""),
                                rawContent = cleanContent,
                                senderId = senderId,
                                senderNick = senderNick,
                                conversationId = conversationId,
                                conversationType = conversationType,
                                sessionWebhook = sessionWebhook,
                                isMentioned = isInAtList,
                                createdAt = createdAt,
                            )
                        )
                    }
                }
            }
        }
    }

    private fun reply(webSocket: WebSocket, messageId: String, payload: JSONObject) {
        val response = JSONObject()
            .put("code", 200)
            .put("message", "OK")
            .put(
                "headers",
                JSONObject()
                    .put("messageId", messageId)
                    .put("contentType", "application/json"),
            )
            .put("data", payload.toString())
        webSocket.send(response.toString())
    }

    private fun buildWebSocketUrl(endpoint: String, ticket: String): String {
        val separator = if (endpoint.contains('?')) '&' else '?'
        return "$endpoint${separator}ticket=${java.net.URLEncoder.encode(ticket, Charsets.UTF_8.name())}"
    }

    fun sendReply(sessionWebhook: String, content: String): Boolean {
        val uri = runCatching { java.net.URI(sessionWebhook) }.getOrNull() ?: return false
        val host = uri.host.orEmpty().lowercase()
        // sessionWebhook 来自远端事件载荷，仍需限制为钉钉官方 HTTPS 域名，避免被滥用为 SSRF。
        if (uri.scheme != "https" || (host != "dingtalk.com" && !host.endsWith(".dingtalk.com"))) return false
        val payload = JSONObject()
            .put("msgtype", "text")
            .put("text", JSONObject().put("content", content))
        val request = Request.Builder()
            .url(sessionWebhook)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return runCatching {
            http.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build().newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    response.isSuccessful && runCatching {
                        JSONObject(body).optInt("errcode", -1) == 0
                    }.getOrDefault(false)
                }
        }.onFailure { Log.e(TAG, "DingTalk reply failed", it) }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "DingTalkStreamClient"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val OPEN_CONNECTION_URL = "https://api.dingtalk.com/v1.0/gateway/connections/open"
        private const val BOT_MESSAGE_TOPIC = "/v1.0/im/bot/messages/get"
    }
}

data class DingTalkRemoteCommand(
    val messageId: String,
    val command: RemoteSmsCommand = RemoteSmsCommand("", ""),
    val rawContent: String = "",
    val senderId: String = "",
    val senderNick: String = "",
    val conversationId: String = "",
    val conversationType: String = "",
    val sessionWebhook: String = "",
    val isMentioned: Boolean = false,
    val createdAt: Long = 0L,
)
