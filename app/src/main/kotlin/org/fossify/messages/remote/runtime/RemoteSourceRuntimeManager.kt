package org.fossify.messages.remote.runtime

import android.content.Context
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.remote.BotWhitelistReplyLimiter
import org.fossify.messages.remote.BotWhitelistRequest
import org.fossify.messages.remote.DingTalkStreamClient
import org.fossify.messages.remote.EmailRemoteCommandPoller
import org.fossify.messages.remote.FeishuStreamClient
import org.fossify.messages.remote.RemoteControlPendingReceipt
import org.fossify.messages.remote.TelegramRemotePoller
import org.fossify.messages.remote.WeComStreamClient
import org.fossify.messages.remote.WebSocketRemoteClient
import org.fossify.messages.remote.repository.RemoteSourceConnectionState
import org.fossify.messages.remote.repository.RemoteSourceInstance
import org.fossify.messages.remote.repository.RemoteSourceRepository
import org.fossify.messages.remote.repository.RemoteSourceType

/**
 * 远程指令来源唯一运行时管理器
 */
class RemoteSourceRuntimeManager private constructor(private val appContext: Context) {
    private val networkMonitor = RemoteNetworkMonitor(appContext) { networkChanged() }

    @Synchronized
    private fun networkChanged() {
        var needsResync = false
        for (handle in runningHandles.values.toList()) {
            if (handle is RuntimeHandle.WeCom && handle.client.isStopped) {
                needsResync = true
                continue
            }
            if (!isHandleActive(handle)) continue
            when (handle) {
                is RuntimeHandle.Telegram -> handle.poller.onNetworkChanged()
                is RuntimeHandle.WebSocket -> handle.client.onNetworkChanged()
                is RuntimeHandle.Email -> handle.poller.onNetworkChanged()
                is RuntimeHandle.DingTalk -> handle.client.onNetworkChanged()
                is RuntimeHandle.WeCom -> handle.client.onNetworkChanged()
                is RuntimeHandle.Mqtt -> handle.client.onNetworkChanged()
                // Feishu's SDK owns automatic reconnect; do not start a competing SDK connection.
                is RuntimeHandle.Feishu -> Unit
                is RuntimeHandle.Passive -> Unit
            }
        }
        if (needsResync) {
            sync(startForegroundServices = false)
        }
    }

    private val whitelistReplies = BotWhitelistReplyLimiter()
    private val whitelistReplyExecutor = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 30, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(32),
        java.util.concurrent.ThreadFactory { task -> Thread(task, "bot-whitelist-reply").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    private val botCommandExecutor = java.util.concurrent.ThreadPoolExecutor(
        1, 4, 30, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(64),
        java.util.concurrent.ThreadFactory { task -> Thread(task, "bot-remote-cmd").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    data class WeComPushResult(
        val isSuccess: Boolean,
        val code: String,
        val message: String,
        val weComErrorCode: Int? = null,
    )

    sealed class RuntimeHandle {
        abstract val instanceId: String
        abstract val configFingerprint: String
        val isStopped = java.util.concurrent.atomic.AtomicBoolean(false)
        abstract fun stop()

        data class Passive(
            override val instanceId: String,
            override val configFingerprint: String,
        ) : RuntimeHandle() {
            override fun stop() = Unit
        }

        data class Telegram(
            override val instanceId: String,
            override val configFingerprint: String,
            val poller: TelegramRemotePoller
        ) : RuntimeHandle() {
            override fun stop() = poller.stop()
        }

        data class WebSocket(
            override val instanceId: String,
            override val configFingerprint: String,
            val client: WebSocketRemoteClient
        ) : RuntimeHandle() {
            override fun stop() = client.stop()
        }

        data class DingTalk(
            override val instanceId: String,
            override val configFingerprint: String,
            val client: DingTalkStreamClient
        ) : RuntimeHandle() {
            override fun stop() = client.stop()
        }

        data class Feishu(
            override val instanceId: String,
            override val configFingerprint: String,
            val client: FeishuStreamClient
        ) : RuntimeHandle() {
            override fun stop() = client.stop()
        }

        data class WeCom(
            override val instanceId: String,
            override val configFingerprint: String,
            val client: WeComStreamClient
        ) : RuntimeHandle() {
            override fun stop() = client.stop()
        }

        data class Email(
            override val instanceId: String,
            override val configFingerprint: String,
            val poller: EmailRemoteCommandPoller
        ) : RuntimeHandle() {
            override fun stop() = poller.stop()
        }

        data class Mqtt(
            override val instanceId: String,
            override val configFingerprint: String,
            val client: org.fossify.messages.forwarding.MqttRemoteClient
        ) : RuntimeHandle() {
            override fun stop() = client.stop()
        }
    }

    private val runningHandles = ConcurrentHashMap<String, RuntimeHandle>()

    private fun computeConfigFingerprint(instance: RemoteSourceInstance): String {
        return "${instance.type.name}#${instance.configJson}#${instance.customCommandPrefix}#" +
            "${instance.whitelistEnabled}#" +
            "${instance.authorizedUsers.sorted().joinToString(",")}#" +
            "${instance.authorizedGroups.sorted().joinToString(",")}#" +
            "${instance.requireMention}#${instance.defaultSimMode}#" +
            "${instance.quietHoursEnabled}#${instance.quietHoursStart}#${instance.quietHoursEnd}#" +
            "${instance.hourlyLimit}#${instance.dailyLimit}"
    }

    @Synchronized
    fun sync(startForegroundServices: Boolean = true) {
        val repo = RemoteSourceRepository.getInstance(appContext)
        val enabledSources = repo.getEnabledSources()
        val runnableSources = enabledSources.filter { it.hasValidCredentials() }
        val runnableMap = runnableSources.associateBy { it.id }

        enabledSources.filterNot { it.hasValidCredentials() }.forEach { instance ->
            repo.updateConnectionState(
                instance.id,
                RemoteSourceConnectionState.CONFIG_REQUIRED,
                errorMessage = "来源配置不完整"
            )
        }

        // 1. 检查已运行的实例：如果已禁用/删除、底层长连接已因踢线停止，或者配置发生变更，则先停止旧实例
        runningHandles.entries.toList().forEach { (runningId, handle) ->
            val currentInstance = runnableMap[runningId]
            val clientSelfStopped = (handle is RuntimeHandle.WeCom && handle.client.isStopped) || handle.isStopped.get()
            if (currentInstance == null) {
                stopSource(runningId)
            } else if (clientSelfStopped) {
                Log.i(TAG, "Client for instance $runningId stopped internally, cleaning up for restart...")
                stopSource(runningId)
            } else if (handle.configFingerprint != computeConfigFingerprint(currentInstance)) {
                Log.i(TAG, "Config changed for instance $runningId, stopping for reload...")
                stopSource(runningId)
            }
        }

        // 2. 启动新启用或需要重建的实例
        enabledSources.forEach { instance ->
            if (!runningHandles.containsKey(instance.id) && instance.hasValidCredentials()) {
                startSource(instance)
            }
        }

        // 3. 联动前台守护服务状态 (仅依据 Repository 事实源)
        networkMonitor.update(runnableSources.any { it.type != RemoteSourceType.SMS })
        if (startForegroundServices) syncForegroundServices()
    }

    @Synchronized
    fun startSource(instance: RemoteSourceInstance) {
        if (!instance.enabled || !instance.hasValidCredentials()) return
        stopSource(instance.id)

        val repo = RemoteSourceRepository.getInstance(appContext)
        repo.updateConnectionState(instance.id, RemoteSourceConnectionState.CONNECTING)

        val fingerprint = computeConfigFingerprint(instance)

        when (instance.type) {
            RemoteSourceType.SMS -> {
                runningHandles[instance.id] = RuntimeHandle.Passive(instance.id, fingerprint)
                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.READY)
            }
            RemoteSourceType.TELEGRAM -> {
                var handleRef: RuntimeHandle.Telegram? = null
                val poller = TelegramRemotePoller(
                    isOffline = networkMonitor::isOffline,
                    context = appContext,
                    sourceInstanceId = instance.id,
                    isCurrent = { handleRef?.let(::isHandleActive) == true },
                    onStatus = { status ->
                        if (handleRef?.let(::isHandleActive) != true)
                            return@TelegramRemotePoller
                        MultiForwardConfig(appContext).appendTelegramRemoteLog("[${instance.name}] $status")
                    }
                )
                val handle = RuntimeHandle.Telegram(instance.id, fingerprint, poller)
                handleRef = handle
                runningHandles[instance.id] = handle
                poller.start()
            }
            RemoteSourceType.WEBSOCKET -> {
                var handleRef: RuntimeHandle.WebSocket? = null
                val client = WebSocketRemoteClient(
                    isOffline = networkMonitor::isOffline,
                    context = appContext,
                    sourceInstanceId = instance.id,
                    onStatus = { status ->
                        val currentHandle = handleRef ?: return@WebSocketRemoteClient
                        if (!isHandleActive(currentHandle)) return@WebSocketRemoteClient
                        MultiForwardConfig(appContext).appendWebSocketRemoteLog("[${instance.name}] $status")
                    }
                )
                val handle = RuntimeHandle.WebSocket(instance.id, fingerprint, client)
                handleRef = handle
                runningHandles[instance.id] = handle
                client.start()
            }
            RemoteSourceType.DINGTALK -> {
                val clientId = instance.optString("clientId")
                val clientSecret = instance.optString("clientSecret")
                if (clientId.isNotBlank() && clientSecret.isNotBlank()) {
                    var handleRef: RuntimeHandle.DingTalk? = null
                    val client = DingTalkStreamClient(
                        isOffline = networkMonitor::isOffline,
                        clientId = clientId,
                        clientSecret = clientSecret,
                        customPrefix = instance.customCommandPrefix,
                        onCommand = { cmd ->
                            val currentHandle = handleRef ?: return@DingTalkStreamClient
                            if (!isHandleActive(currentHandle)) return@DingTalkStreamClient
                            dispatchBotCommandAsync {
                                if (!isHandleActive(currentHandle)) return@dispatchBotCommandAsync
                                val groupId = cmd.conversationId.takeIf { cmd.conversationType == "2" }.orEmpty()
                                val envelope = org.fossify.messages.remote.RemoteCommandEnvelope(
                                    sourceType = RemoteSourceType.DINGTALK,
                                    sourceInstanceId = instance.id,
                                    sourceMessageKey = cmd.messageId,
                                    senderId = cmd.senderId,
                                    senderName = cmd.senderNick,
                                    groupId = groupId,
                                    rawContent = cmd.rawContent,
                                    isMentioned = cmd.isMentioned,
                                    receivedAt = cmd.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    extraMeta = mapOf("receiptTarget" to cmd.sessionWebhook)
                                )
                                val result = org.fossify.messages.remote.RemoteCommandProcessor.process(appContext, envelope)
                                handleBotCommandOutcome(currentHandle, instance.name, cmd.messageId, groupId, cmd.senderId, cmd.sessionWebhook, result)
                            }
                        },
                        onStatus = { status ->
                            val currentHandle = handleRef ?: return@DingTalkStreamClient
                            if (!isHandleActive(currentHandle)) return@DingTalkStreamClient
                            MultiForwardConfig(appContext).appendDingTalkRemoteLog("[${instance.name}] $status")
                            if (status.contains("连接成功") || status.contains("已连接") || status.contains("就绪")) {
                                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.READY)
                            } else if (status.contains("正在连接") || status.contains("已断开")) {
                                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.CONNECTING)
                            } else if (status.contains("失败") || status.contains("异常") || status.contains("终止")) {
                                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.ERROR, errorMessage = status)
                            }
                        },
                        onWhitelistRequest = { request ->
                            val currentHandle = handleRef ?: return@DingTalkStreamClient
                            replyToWhitelistRequest(currentHandle, request.asBotRequest())
                        }
                    )
                    val handle = RuntimeHandle.DingTalk(instance.id, fingerprint, client)
                    handleRef = handle
                    runningHandles[instance.id] = handle
                    client.start()
                }
            }
            RemoteSourceType.FEISHU -> {
                val appId = instance.optString("appId")
                val appSecret = instance.optString("appSecret")
                if (appId.isNotBlank() && appSecret.isNotBlank()) {
                    var handleRef: RuntimeHandle.Feishu? = null
                    val client = FeishuStreamClient(
                        appId = appId,
                        appSecret = appSecret,
                        customPrefix = instance.customCommandPrefix,
                        onCommand = { cmd ->
                            val currentHandle = handleRef ?: return@FeishuStreamClient
                            if (!isHandleActive(currentHandle)) return@FeishuStreamClient
                            dispatchBotCommandAsync {
                                if (!isHandleActive(currentHandle)) return@dispatchBotCommandAsync
                                val receiptTarget = if (cmd.chatId.isNotBlank()) {
                                    "chat_id:${cmd.chatId}"
                                } else {
                                    "${cmd.senderIdType}:${cmd.senderId}"
                                }
                                val groupId = cmd.chatId.takeIf { cmd.chatType == "group" }.orEmpty()
                                val envelope = org.fossify.messages.remote.RemoteCommandEnvelope(
                                    sourceType = RemoteSourceType.FEISHU,
                                    sourceInstanceId = instance.id,
                                    sourceMessageKey = cmd.messageId,
                                    senderId = cmd.senderId,
                                    groupId = groupId,
                                    rawContent = cmd.rawContent,
                                    isMentioned = cmd.isMentioned,
                                    receivedAt = cmd.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    extraMeta = mapOf("receiptTarget" to receiptTarget)
                                )
                                val result = org.fossify.messages.remote.RemoteCommandProcessor.process(appContext, envelope)
                                handleBotCommandOutcome(currentHandle, instance.name, cmd.messageId, groupId, cmd.senderId, receiptTarget, result)
                            }
                        },
                        onStatus = { status ->
                            val currentHandle = handleRef ?: return@FeishuStreamClient
                            if (!isHandleActive(currentHandle)) return@FeishuStreamClient
                            MultiForwardConfig(appContext).appendFeishuRemoteLog("[${instance.name}] $status")
                            if (status.contains("已就绪") || status.contains("已连接")) {
                                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.READY)
                            } else if (status.contains("正在连接") || status.contains("正在重连")) {
                                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.CONNECTING)
                            } else if (status.contains("失败") || status.contains("异常")) {
                                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.ERROR, errorMessage = status)
                            }
                        },
                        onWhitelistRequest = { request ->
                            val currentHandle = handleRef ?: return@FeishuStreamClient
                            replyToWhitelistRequest(currentHandle, request)
                        }
                    )
                    val handle = RuntimeHandle.Feishu(instance.id, fingerprint, client)
                    handleRef = handle
                    runningHandles[instance.id] = handle
                    client.start()
                }
            }
            RemoteSourceType.WECOM -> {
                val botId = instance.optString("botId")
                val secret = instance.optString("secret")
                if (botId.isNotBlank() && secret.isNotBlank()) {
                    var handleRef: RuntimeHandle.WeCom? = null
                    val client = WeComStreamClient(
                        isOffline = networkMonitor::isOffline,
                        botId = botId,
                        secret = secret,
                        customPrefix = instance.customCommandPrefix,
                        onCommand = { cmd ->
                            val currentHandle = handleRef ?: return@WeComStreamClient
                            if (!isHandleActive(currentHandle)) return@WeComStreamClient
                            // Execute off the WebSocket reader thread so WeCom PendingAck replies never block onMessage!
                            dispatchBotCommandAsync {
                                if (!isHandleActive(currentHandle)) return@dispatchBotCommandAsync
                                val groupId = cmd.chatId.takeIf { cmd.chatType == "group" }.orEmpty()
                                val envelope = org.fossify.messages.remote.RemoteCommandEnvelope(
                                    sourceType = RemoteSourceType.WECOM,
                                    sourceInstanceId = instance.id,
                                    sourceMessageKey = cmd.msgId,
                                    senderId = cmd.senderId,
                                    groupId = groupId,
                                    rawContent = cmd.rawContent,
                                    isMentioned = cmd.isMentioned,
                                    receivedAt = cmd.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    extraMeta = mapOf(
                                        "receiptTarget" to cmd.reqId
                                    )
                                )
                                val result = org.fossify.messages.remote.RemoteCommandProcessor.process(appContext, envelope)
                                handleBotCommandOutcome(currentHandle, instance.name, cmd.msgId, groupId, cmd.senderId, cmd.reqId, result)
                            }
                        },
                        onStatus = { status ->
                            val currentHandle = handleRef ?: return@WeComStreamClient
                            if (currentHandle.isStopped.get() || runningHandles[currentHandle.instanceId] !== currentHandle) {
                                return@WeComStreamClient
                            }
                            if (status.startsWith("收到消息 -> ")) {
                                val captured = if (status.contains("群聊 Chat ID: ")) {
                                    status.substringAfter("群聊 Chat ID: ").substringBefore(" ").trim()
                                } else if (status.contains("单聊 User ID: ")) {
                                    status.substringAfter("单聊 User ID: ").substringBefore(" ").trim()
                                } else ""
                                if (captured.isNotBlank()) {
                                    MultiForwardConfig(appContext).lastCapturedWeComChatId = captured
                                }
                            }
                            MultiForwardConfig(appContext).appendWeComRemoteLog("[${instance.name}] $status")
                            if (status.contains("已就绪") || status.contains("已连接")) {
                                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.READY)
                            } else if (status.contains("失败") || status.contains("异常") || status.contains("断开")) {
                                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.ERROR, errorMessage = status)
                            }
                        },
                        onWhitelistRequest = { request ->
                            val currentHandle = handleRef ?: return@WeComStreamClient
                            replyToWhitelistRequest(currentHandle, request)
                        }
                    )
                    val handle = RuntimeHandle.WeCom(instance.id, fingerprint, client)
                    handleRef = handle
                    runningHandles[instance.id] = handle
                    client.start()
                }
            }
            RemoteSourceType.EMAIL -> {
                var handleRef: RuntimeHandle.Email? = null
                val poller = EmailRemoteCommandPoller(
                    appContext,
                    isOffline = networkMonitor::isOffline,
                    sourceInstanceId = instance.id,
                    isCurrent = { handleRef?.let(::isHandleActive) == true },
                )
                val handle = RuntimeHandle.Email(instance.id, fingerprint, poller)
                handleRef = handle
                runningHandles[instance.id] = handle
                poller.start(intervalMs = 60_000L, onStatus = { status ->
                    val currentHandle = handleRef ?: return@start
                    if (!isHandleActive(currentHandle)) return@start
                    MultiForwardConfig(appContext).appendEmailRemoteLog("[${instance.name}] $status")
                })
            }
            RemoteSourceType.MQTT -> {
                val brokerUrl = instance.optString("brokerUrl")
                val cmdTopic = instance.optString("commandTopic")
                if (brokerUrl.isNotBlank() && cmdTopic.isNotBlank()) {
                    val client = org.fossify.messages.forwarding.MqttRemoteClient(
                        context = appContext,
                        sourceInstanceId = instance.id,
                        brokerUrl = brokerUrl,
                        commandTopic = cmdTopic,
                        replyTopic = instance.optString("replyTopic"),
                        username = instance.optString("username"),
                        password = instance.optString("password"),
                        qos = instance.optInt("qos", 1),
                        // Only no default route counts as offline; unvalidated LAN brokers still work.
                        isOffline = networkMonitor::isOffline,
                    )
                    val handle = RuntimeHandle.Mqtt(instance.id, fingerprint, client)
                    runningHandles[instance.id] = handle
                    client.start()
                }
            }
        }
    }

    private fun dispatchBotCommandAsync(task: () -> Unit) {
        try {
            botCommandExecutor.execute(task)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            Log.w(TAG, "远程机器人指令执行队列已满，已忽略溢出请求")
        }
    }

    private fun handleBotCommandOutcome(
        handle: RuntimeHandle,
        instanceName: String,
        messageId: String,
        groupId: String,
        senderId: String,
        replyTarget: String,
        result: org.fossify.messages.remote.RemoteProcessResult,
    ) {
        val config = MultiForwardConfig(appContext)
        val logLine: String?
        val replyText: String?
        when (result) {
            is org.fossify.messages.remote.RemoteProcessResult.Success -> {
                logLine = if (result.commandId == "query") {
                    "[$instanceName] 已执行状态查询指令"
                } else {
                    "[$instanceName] 收到指令并加入队列 -> ${result.target}"
                }
                replyText = null
            }
            is org.fossify.messages.remote.RemoteProcessResult.Duplicate -> {
                logLine = "[$instanceName] 抑制重复指令"
                replyText = null
            }
            is org.fossify.messages.remote.RemoteProcessResult.Rejected -> {
                val reasonText = result.detail.ifBlank { result.reason }
                logLine = "[$instanceName] 指令被拒绝：$reasonText"
                replyText = "指令已被拒绝：$reasonText"
            }
            is org.fossify.messages.remote.RemoteProcessResult.Ignored -> {
                logLine = null
                replyText = null
            }
        }
        if (logLine != null) {
            when (handle) {
                is RuntimeHandle.DingTalk -> config.appendDingTalkRemoteLog(logLine)
                is RuntimeHandle.Feishu -> config.appendFeishuRemoteLog(logLine)
                is RuntimeHandle.WeCom -> config.appendWeComRemoteLog(logLine)
                else -> Unit
            }
        }
        if (!replyText.isNullOrBlank() && replyTarget.isNotBlank() &&
            whitelistReplies.claimRejection(
                sourceId = handle.instanceId,
                messageId = messageId,
                groupId = groupId,
                userId = senderId,
                replyTarget = replyTarget,
            )
        ) {
            try {
                whitelistReplyExecutor.execute {
                    if (!isHandleActive(handle)) return@execute
                    when (handle) {
                        is RuntimeHandle.DingTalk -> handle.client.sendReply(replyTarget, replyText)
                        is RuntimeHandle.Feishu -> handle.client.sendReply(replyTarget, replyText)
                        is RuntimeHandle.WeCom -> handle.client.sendReply(replyTarget, replyText)
                        else -> false
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                Log.w(TAG, "远程拒绝提示回复队列已满，已忽略")
            }
        }
    }

    private fun replyToWhitelistRequest(handle: RuntimeHandle, request: BotWhitelistRequest) {
        val repo = RemoteSourceRepository.getInstance(appContext)
        val current = repo.getSourceById(handle.instanceId) ?: return
        if (!isHandleActive(handle) || !current.enabled || !current.hasValidCredentials() ||
            computeConfigFingerprint(current) != handle.configFingerprint) return
        if (!whitelistReplies.claim(handle.instanceId, request)) return
        try {
            whitelistReplyExecutor.execute {
                val latest = repo.getSourceById(handle.instanceId) ?: return@execute
                if (!isHandleActive(handle) || !latest.enabled || !latest.hasValidCredentials() ||
                    computeConfigFingerprint(latest) != handle.configFingerprint) return@execute
                val accepted = when (handle) {
                    is RuntimeHandle.DingTalk -> handle.client.sendReply(request.replyTarget, request.replyText())
                    is RuntimeHandle.Feishu -> handle.client.sendReply(request.replyTarget, request.replyText())
                    is RuntimeHandle.WeCom -> handle.client.sendReply(request.replyTarget, request.replyText())
                    else -> false
                }
                val line = "[${latest.name}] 白名单 ID 申请：" +
                    if (accepted) "回复已提交；未修改授权" else "回复未确认；请检查会话和网络"
                val config = MultiForwardConfig(appContext)
                when (handle) {
                    is RuntimeHandle.DingTalk -> config.appendDingTalkRemoteLog(line)
                    is RuntimeHandle.Feishu -> config.appendFeishuRemoteLog(line)
                    is RuntimeHandle.WeCom -> config.appendWeComRemoteLog(line)
                    else -> Unit
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            Log.w(TAG, "白名单 ID 回复队列已满，已忽略请求")
        }
    }

    private fun isHandleActive(handle: RuntimeHandle): Boolean {
        if (handle is RuntimeHandle.WeCom && handle.client.isStopped) return false
        return !handle.isStopped.get() && runningHandles[handle.instanceId] === handle
    }

    @Synchronized
    fun stopSource(instanceId: String) {
        val handle = runningHandles.remove(instanceId)
        handle?.isStopped?.set(true)
        try {
            handle?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping runtime handle for $instanceId", e)
        }
        val repo = RemoteSourceRepository.getInstance(appContext)
        val current = repo.getSourceById(instanceId)
        if (current != null && !current.enabled) {
            repo.updateConnectionState(instanceId, RemoteSourceConnectionState.DISABLED)
        }
    }

    fun sendDirectReceipt(pending: RemoteControlPendingReceipt, status: String, body: String): Boolean {
        val sourceInstanceId = pending.sourceInstanceId
        if (sourceInstanceId.isBlank()) return false

        val repo = RemoteSourceRepository.getInstance(appContext)
        val instance = repo.getSourceById(sourceInstanceId) ?: return false

        return when (instance.type) {
            RemoteSourceType.TELEGRAM -> {
                TelegramRemotePoller.sendReply(appContext, pending.requester, "【短信远程指令回执】\n$body", sourceInstanceId)
            }
            RemoteSourceType.WEBSOCKET -> {
                val wsCommandId = pending.externalCommandId.ifBlank { pending.commandId }
                WebSocketRemoteClient.sendReceiptOverSocket(wsCommandId, status, body, sourceInstanceId)
            }
            RemoteSourceType.DINGTALK -> {
                val handle = runningHandles[sourceInstanceId] as? RuntimeHandle.DingTalk ?: return false
                handle.client.sendReply(pending.requester, "【短信远程指令回执】\n$body")
            }
            RemoteSourceType.FEISHU -> {
                val handle = runningHandles[sourceInstanceId] as? RuntimeHandle.Feishu ?: return false
                handle.client.sendReply(pending.requester, "【短信远程指令回执】\n$body")
            }
            RemoteSourceType.WECOM -> {
                val handle = runningHandles[sourceInstanceId] as? RuntimeHandle.WeCom ?: return false
                handle.client.sendReply(pending.requester, "【短信远程指令回执】\n$body")
            }
            RemoteSourceType.MQTT -> {
                val handle = runningHandles[sourceInstanceId] as? RuntimeHandle.Mqtt ?: return false
                handle.client.sendReply("【短信远程指令回执】\n$body")
            }
            RemoteSourceType.SMS,
            RemoteSourceType.EMAIL -> false
        }
    }

    private fun syncForegroundServices() {
        org.fossify.messages.services.SmsKeepAliveService.ensureStarted(appContext)
    }

    fun sendWeComPush(sourceInstanceId: String, chatId: String, content: String): WeComPushResult {
        if (sourceInstanceId.isBlank()) {
            return WeComPushResult(false, "source_missing", "推送通道尚未关联企业微信远程来源")
        }
        if (chatId.isBlank()) {
            return WeComPushResult(false, "chat_id_missing", "会话 ID 不能为空")
        }
        val source = RemoteSourceRepository.getInstance(appContext).getSourceById(sourceInstanceId)
            ?: return WeComPushResult(false, "source_not_found", "关联的企业微信远程来源已不存在")
        if (source.type != RemoteSourceType.WECOM) {
            return WeComPushResult(false, "source_type_invalid", "关联来源不是企业微信长连接")
        }
        if (!source.enabled) {
            return WeComPushResult(false, "source_disabled", "关联的企业微信远程来源已停用")
        }
        val handle = runningHandles[sourceInstanceId] as? RuntimeHandle.WeCom
            ?: return WeComPushResult(
                false,
                if (source.connectionState == RemoteSourceConnectionState.CONNECTING) "connecting" else "disconnected",
                if (source.connectionState == RemoteSourceConnectionState.CONNECTING) "企业微信长连接正在连接，请稍后重试"
                else source.lastErrorMessage.ifBlank { "企业微信长连接尚未运行" },
            )
        if (!isHandleActive(handle) || !handle.client.isReady()) {
            return WeComPushResult(false, "connecting", "企业微信长连接尚未完成连接与鉴权")
        }
        val result = handle.client.push(chatId.trim(), content)
        return WeComPushResult(result.isSuccess, result.code, result.message, result.weComErrorCode)
    }

    companion object {
        private const val TAG = "RemoteSourceRuntime"

        fun activeSourceIds(): Set<String> =
            INSTANCE?.runningHandles
                ?.filterValues { !it.isStopped.get() && !(it is RuntimeHandle.WeCom && it.client.isStopped) }
                ?.keys?.toSet().orEmpty()

        private val restoringAfterServiceRestart = AtomicBoolean(false)

        fun restoreAfterServiceRestart(context: Context) {
            if (!restoringAfterServiceRestart.compareAndSet(false, true)) return
            val appContext = context.applicationContext
            Thread {
                try {
                    getInstance(appContext).sync(startForegroundServices = false)
                } catch (error: Exception) {
                    Log.e(TAG, "Remote source restore failed", error)
                } finally {
                    restoringAfterServiceRestart.set(false)
                }
            }.apply {
                name = "remote-source-restore"
                start()
            }
        }

        @Volatile
        private var INSTANCE: RemoteSourceRuntimeManager? = null

        fun getInstance(context: Context): RemoteSourceRuntimeManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: RemoteSourceRuntimeManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
