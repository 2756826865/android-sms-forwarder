package org.fossify.messages.remote

import android.content.Context
import android.util.Log
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.remote.repository.RemoteSourceConnectionState
import org.fossify.messages.remote.repository.RemoteSourceRepository
import org.fossify.messages.remote.repository.RemoteSourceType
import org.json.JSONObject

class TelegramRemotePoller(
    private val context: Context,
    private val sourceInstanceId: String? = null,
    private val onStatus: (String) -> Unit,
    private val isCurrent: () -> Boolean = { true },
    isOffline: () -> Boolean = { false },
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()
    private val networkWakeup = ReconnectWakeup(isOffline)
    private val running = AtomicBoolean(false)
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var botUsername: String? = null
    private var lastGetMeAttemptAt = 0L
    private val whitelistReplies = BotWhitelistReplyLimiter()
    private var lastUpdateId = 0L
    private val offsetPrefs = context.getSharedPreferences(PREFS_OFFSET, Context.MODE_PRIVATE)

    private fun offsetKey(): String = "tg_offset_${sourceInstanceId ?: "default"}"

    fun start() {
        if (!running.compareAndSet(false, true)) return
        lastUpdateId = offsetPrefs.getLong(offsetKey(), 0L)
        Thread {
            onStatus("已启动 Telegram Bot 长轮询 (offset=$lastUpdateId)…")
            val backoff = PollRetryDelay()
            while (running.get() && isCurrent()) {
                val retryAfter = try {
                    pollUpdates()
                } catch (_: InterruptedException) {
                    break
                } catch (e: Exception) {
                    if (!running.get() || !isCurrent()) break
                    Log.e(TAG, "TG poll error", e)
                    val err = "轮询异常：${e.message ?: e.javaClass.simpleName}"
                    onStatus(err)
                    sourceInstanceId?.let { id ->
                        RemoteSourceRepository.getInstance(context)
                            .updateConnectionState(id, RemoteSourceConnectionState.ERROR, errorMessage = err)
                    }
                    0L
                }
                if (!running.get() || !isCurrent()) break
                val waitMs = backoff.afterPoll(retryAfter)
                try {
                    // A network change may shorten local backoff, never a server rate limit.
                    if (retryAfter != null && retryAfter > 0) Thread.sleep(waitMs)
                    else if (waitMs > 0) networkWakeup.await(waitMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }.apply {
            name = "tg-remote-poller-${sourceInstanceId ?: "def"}"
            isDaemon = true
            workerThread = this
            start()
        }
    }

    fun onNetworkChanged() {
        if (!running.get()) return
        http.dispatcher.cancelAll()
        networkWakeup.signal()
    }

    fun stop() {
        running.set(false)
        networkWakeup.signal()
        workerThread?.interrupt()
        workerThread = null
        http.dispatcher.cancelAll()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private var webhookChecked = false

    private fun ensureBotUsernameResolved(baseUrl: String, token: String) {
        if (!botUsername.isNullOrBlank()) return
        val now = System.currentTimeMillis()
        if (now - lastGetMeAttemptAt < 30_000L) return
        lastGetMeAttemptAt = now
        runCatching {
            val meRequest = Request.Builder().url("$baseUrl/bot$token/getMe").build()
            http.newCall(meRequest).execute().use { meResp ->
                val meBody = meResp.body?.string().orEmpty()
                if (meResp.isSuccessful && meBody.isNotBlank()) {
                    val username = JSONObject(meBody).optJSONObject("result")
                        ?.optString("username")
                        ?.trim()
                        ?.removePrefix("@")
                        .orEmpty()
                    if (username.isNotBlank()) {
                        botUsername = username
                    }
                }
            }
        }.onFailure {
            Log.w(TAG, "Failed to resolve Telegram bot username via getMe: ${it.message}")
        }
    }

    private fun checkWebhookConflict(baseUrl: String, token: String, instanceId: String): Boolean {
        if (!webhookChecked) {
            try {
                val url = "$baseUrl/bot$token/getWebhookInfo"
                val request = Request.Builder().url(url).build()
                http.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful && body.isNotBlank()) {
                        val json = JSONObject(body)
                        if (json.optBoolean("ok", false)) {
                            val result = json.optJSONObject("result")
                            val currentWebhookUrl = result?.optString("url").orEmpty()
                            if (currentWebhookUrl.isNotBlank()) {
                                Log.w(TAG, "Telegram Bot has existing webhook configured. Long polling conflicts with active webhook.")
                                val tip = "检测到已配置外部 Webhook，Telegram 不允许同时长轮询，请先在 Telegram 解除 Webhook"
                                onStatus(tip)
                                if (instanceId.isNotBlank()) {
                                    RemoteSourceRepository.getInstance(context)
                                        .updateConnectionState(instanceId, RemoteSourceConnectionState.ERROR, errorMessage = tip)
                                }
                                return false
                            }
                            webhookChecked = true
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to check webhook info: ${e.message}")
            }
        }
        ensureBotUsernameResolved(baseUrl, token)
        return true
    }

    enum class UpdateProcessResult {
        CONSUMED,
        IGNORED_PERMANENTLY,
        RETRYABLE_FAILURE
    }

    /** Null on success, otherwise the server minimum delay in seconds (zero for local backoff). */
    private fun pollUpdates(): Long? {
        val repo = RemoteSourceRepository.getInstance(context)
        val instance = sourceInstanceId?.let { repo.getSourceById(it) }
        if (instance == null || !instance.enabled) {
            networkWakeup.await(5_000)
            return null
        }

        val token = instance.optString("botToken")
        if (token.isBlank()) {
            onStatus("缺少 Telegram Bot Token")
            if (isCurrent())
                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.CONFIG_REQUIRED)
            networkWakeup.await(10_000)
            return null
        }

        val rawHost = instance.optString("customHost")
        val baseUrl = normalizeTelegramBaseUrl(rawHost)
        if (!org.fossify.messages.forwarding.ForwardingUrlPolicy.isAllowed(baseUrl, allowPrivateHttp = true)) {
            val err = "Telegram 反代地址必须使用 HTTPS（局域网除外）"
            onStatus(err)
            if (isCurrent()) {
                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.ERROR, errorMessage = err)
            }
            networkWakeup.await(15_000)
            return null
        }

        if (!checkWebhookConflict(baseUrl, token, instance.id)) {
            networkWakeup.await(15_000)
            return null
        }

        val url = "$baseUrl/bot$token/getUpdates?offset=${lastUpdateId + 1}&timeout=25"

        val request = Request.Builder().url(url).build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful || body.isBlank()) {
                val err = "HTTP ${response.code}: ${response.message}"
                onStatus(err)
                if (isCurrent())
                    repo.updateConnectionState(instance.id, RemoteSourceConnectionState.ERROR, errorCode = response.code, errorMessage = err)
                val error = runCatching { JSONObject(body) }.getOrNull()
                return retryAfterSeconds(response, error)
            }
            val json = JSONObject(body)
            if (!json.optBoolean("ok", false)) {
                val desc = json.optString("description")
                val err = "TG API 错误：$desc"
                onStatus(err)
                if (isCurrent())
                    repo.updateConnectionState(instance.id, RemoteSourceConnectionState.ERROR, errorMessage = err)
                return retryAfterSeconds(response, json)
            }

            if (isCurrent())
                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.READY)

            val result = json.optJSONArray("result") ?: return 0L
            for (i in 0 until result.length()) {
                if (!running.get()) return null
                val update = result.optJSONObject(i) ?: continue
                val updateId = update.optLong("update_id", 0L)
                val processResult = processUpdate(update, baseUrl, token, instance.id)
                if ((processResult == UpdateProcessResult.CONSUMED || processResult == UpdateProcessResult.IGNORED_PERMANENTLY) && updateId > lastUpdateId) {
                    lastUpdateId = updateId
                    offsetPrefs.edit().putLong(offsetKey(), lastUpdateId).apply()
                } else if (processResult == UpdateProcessResult.RETRYABLE_FAILURE) {
                    Log.w(TAG, "Update $updateId encountered retryable failure; offset remaining at $lastUpdateId")
                    return 0L
                }
            }
        }
        return null
    }

    private fun retryAfterSeconds(response: okhttp3.Response, json: JSONObject?): Long =
        maxOf(
            response.header("Retry-After")?.trim()?.toLongOrNull() ?: 0L,
            json?.optJSONObject("parameters")?.optLong("retry_after", 0L) ?: 0L,
            0L,
        )

    /**
     * Computes the end index of the leading mention + command token prefix so `@mention` inside the SMS body
     * (e.g. `/发信 13800138000 请联系 @someone`) is NEVER misclassified as a bot mention.
     */
    private fun computeCommandPrefixEnd(text: String): Int {
        var idx = 0
        val n = text.length
        while (idx < n && text[idx].isWhitespace()) idx++
        while (idx < n && text[idx] == '@') {
            while (idx < n && !text[idx].isWhitespace()) idx++
            while (idx < n && text[idx].isWhitespace()) idx++
        }
        while (idx < n && !text[idx].isWhitespace()) idx++
        return idx.coerceIn(0, n)
    }

    private fun processUpdate(update: JSONObject, baseUrl: String, token: String, activeInstanceId: String): UpdateProcessResult {
        val message = update.optJSONObject("message") ?: update.optJSONObject("channel_post")
        if (message == null) {
            return UpdateProcessResult.IGNORED_PERMANENTLY
        }
        val text = message.optString("text").trim()
        if (text.isBlank()) {
            return UpdateProcessResult.IGNORED_PERMANENTLY
        }

        val from = message.optJSONObject("from")
        val chat = message.optJSONObject("chat")
        val senderId = from?.optLong("id", 0L)?.toString() ?: ""
        val chatId = chat?.optLong("id", 0L)?.toString() ?: ""
        val messageId = message.optLong("message_id", 0L).toString()
        val username = from?.optString("username").orEmpty()
        val entities = message.optJSONArray("entities")
        if (botUsername.isNullOrBlank()) {
            ensureBotUsernameResolved(baseUrl, token)
        }
        val expectedBot = botUsername
        val prefixEnd = computeCommandPrefixEnd(text)
        val prefixSlice = text.substring(0, prefixEnd)

        val hasEntityMention = (0 until (entities?.length() ?: 0)).any { idx ->
            val ent = entities?.optJSONObject(idx) ?: return@any false
            val entType = ent.optString("type")
            val offset = ent.optInt("offset", -1)
            val len = ent.optInt("length", 0)
            // Only accept mentions located within the leading command/mention header, NEVER inside the SMS body!
            if (offset < 0 || len <= 0 || offset >= prefixEnd || offset + len > text.length) {
                return@any false
            }
            val slice = text.substring(offset, offset + len)
            when (entType) {
                "mention" -> {
                    val mentionedName = slice.removePrefix("@")
                    if (!expectedBot.isNullOrBlank()) {
                        mentionedName.equals(expectedBot, ignoreCase = true)
                    } else {
                        true
                    }
                }
                "bot_command" -> {
                    val atIdx = slice.indexOf('@')
                    if (atIdx < 0) false
                    else if (!expectedBot.isNullOrBlank()) {
                        slice.substring(atIdx + 1).equals(expectedBot, ignoreCase = true)
                    } else {
                        true
                    }
                }
                else -> false
            }
        }
        val hasTextMention = if (!expectedBot.isNullOrBlank()) {
            Regex("(?:^|\\s|/)@${Regex.escape(expectedBot)}(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
                .containsMatchIn(prefixSlice) ||
                Regex("@${Regex.escape(expectedBot)}$", RegexOption.IGNORE_CASE).containsMatchIn(prefixSlice)
        } else {
            TG_MENTION_REGEX.containsMatchIn(prefixSlice)
        }
        val isMentioned = hasEntityMention || hasTextMention

        val identityKind = DingTalkWhitelistRequest.parseKind(text)
        if (identityKind != null) {
            if (chatId == "0" || messageId == "0" || chat?.optString("type") !in setOf("private", "group", "supergroup"))
                return UpdateProcessResult.IGNORED_PERMANENTLY
            val instance = RemoteSourceRepository.getInstance(context).getSourceById(activeInstanceId)
                ?: return UpdateProcessResult.IGNORED_PERMANENTLY
            if (!instance.enabled || instance.optString("botToken") != token || !instance.hasValidCredentials())
                return UpdateProcessResult.IGNORED_PERMANENTLY
            val isGroup = chat?.optString("type") in setOf("group", "supergroup")
            val request = BotWhitelistRequest("tg-$chatId-$messageId", identityKind, "Telegram",
                senderId.takeUnless { it == "0" }.orEmpty(), "user_id", chatId, "chat_id", isGroup, isMentioned, chatId)
            if (whitelistReplies.claim(activeInstanceId, request)) {
                val accepted = sendReply(context, chatId, request.replyText(), activeInstanceId)
                MultiForwardConfig(context).appendTelegramRemoteLog("白名单 ID 申请：" +
                    if (accepted) "回复已受理；未修改授权" else "回复未确认；未修改授权")
            }
            return UpdateProcessResult.CONSUMED
        }

        val msgDateSec = message.optLong("date", 0L)
        val messageReceivedAt = if (msgDateSec > 0L) msgDateSec * 1000L else System.currentTimeMillis()
        val groupId = if (chatId != senderId) chatId else ""
        val sourceMsgKey = "tg-$chatId-$messageId"
        val envelope = RemoteCommandEnvelope(
            sourceType = RemoteSourceType.TELEGRAM,
            sourceInstanceId = activeInstanceId,
            sourceMessageKey = sourceMsgKey,
            senderId = senderId.ifBlank { chatId },
            senderName = username,
            groupId = groupId,
            rawContent = text,
            isMentioned = isMentioned,
            receivedAt = messageReceivedAt,
            subscriptionId = -1,
            extraMeta = mapOf(
                "chatId" to chatId,
                "messageId" to messageId,
                "receiptTarget" to chatId
            )
        )

        if (!isCurrent()) return UpdateProcessResult.RETRYABLE_FAILURE
        val config = MultiForwardConfig(context)
        return try {
            when (val result = RemoteCommandProcessor.process(context, envelope)) {
                is RemoteProcessResult.Success -> {
                    if (result.commandId == "query") {
                        config.appendTelegramRemoteLog("已执行远程状态查询指令 (Chat: $chatId)")
                    } else {
                        config.appendTelegramRemoteLog("收到指令并加入队列 -> ${result.target} (Chat: $chatId)")
                        sendReply(context, chatId, "已接收发信指令 -> ${result.target}", activeInstanceId)
                    }
                    UpdateProcessResult.CONSUMED
                }
                is RemoteProcessResult.Duplicate -> {
                    config.appendTelegramRemoteLog("抑制重复指令 (Chat: $chatId)")
                    UpdateProcessResult.IGNORED_PERMANENTLY
                }
                is RemoteProcessResult.Rejected -> {
                    val reasonText = result.detail.ifBlank { result.reason }
                    config.appendTelegramRemoteLog("指令被拒绝：$reasonText (Chat: $chatId)")
                    if (whitelistReplies.claimRejection(
                            sourceId = activeInstanceId,
                            messageId = sourceMsgKey,
                            groupId = groupId,
                            userId = senderId.ifBlank { chatId },
                            replyTarget = chatId,
                        )
                    ) {
                        sendReply(context, chatId, "指令已被拒绝：$reasonText", activeInstanceId)
                    }
                    UpdateProcessResult.IGNORED_PERMANENTLY
                }
                is RemoteProcessResult.Ignored -> {
                    UpdateProcessResult.IGNORED_PERMANENTLY
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error processing telegram update", e)
            UpdateProcessResult.RETRYABLE_FAILURE
        }
    }

    companion object {
        private const val TAG = "TelegramRemotePoller"
        private const val PREFS_OFFSET = "tg_remote_offset"
        private val TG_MENTION_REGEX = Regex("@[A-Za-z0-9_]{3,}")
        private val replyClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
        }

        private fun normalizeTelegramBaseUrl(rawHost: String?): String =
            rawHost?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() }?.let {
                if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it"
            } ?: "https://api.telegram.org"

        fun sendReply(context: Context, chatId: String, text: String, sourceInstanceId: String): Boolean {
            if (chatId.isBlank() || text.isBlank() || sourceInstanceId.isBlank()) return false
            val repo = RemoteSourceRepository.getInstance(context)
            val instance = repo.getSourceById(sourceInstanceId) ?: return false
            val token = instance.optString("botToken").ifBlank { null } ?: return false

            return try {
                val baseUrl = normalizeTelegramBaseUrl(instance.optString("customHost"))
                org.fossify.messages.forwarding.ForwardingUrlPolicy.requireAllowed(baseUrl, allowPrivateHttp = true)
                val payload = JSONObject()
                    .put("chat_id", chatId)
                    .put("text", text)
                val request = Request.Builder()
                    .url("$baseUrl/bot$token/sendMessage")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                replyClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    val isOk = response.isSuccessful && JSONObject(body).optBoolean("ok", false)
                    if (!isOk) {
                        Log.w(TAG, "Telegram sendReply failed: HTTP ${response.code}, body: $body")
                    }
                    isOk
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Telegram sendReply error", e)
                false
            }
        }

        private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
