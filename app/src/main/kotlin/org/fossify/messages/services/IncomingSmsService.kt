package org.fossify.messages.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Telephony
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.security.MessageDigest
import java.util.concurrent.Executors
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.isNumberBlocked
import org.fossify.commons.helpers.ContactLookupResult
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.models.PhoneNumber
import org.fossify.commons.models.SimpleContact
import org.fossify.messages.R
import org.fossify.messages.activities.MainActivity
import org.fossify.messages.autoreply.AutoReplyProcessor
import org.fossify.messages.extensions.config
import org.fossify.messages.extensions.conversationsDB
import org.fossify.messages.extensions.getMessagesDB
import org.fossify.messages.extensions.getNameAndPhotoFromPhoneNumber
import org.fossify.messages.extensions.getNameFromAddress
import org.fossify.messages.extensions.getNotificationBitmap
import org.fossify.messages.extensions.getOptionalPrivateContactsCursor as getMyContactsCursor
import org.fossify.messages.extensions.getSmsThreadId
import org.fossify.messages.extensions.getThreadId
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.extensions.showReceivedMessageNotification
import org.fossify.messages.extensions.syncThreadToLocal
import org.fossify.messages.forwarding.ForwardingChannelInstance
import org.fossify.messages.forwarding.ForwardingChannels
import org.fossify.messages.forwarding.ForwardingHistoryStore
import org.fossify.messages.forwarding.ForwardingMessageFormatter
import org.fossify.messages.forwarding.ForwardingRuleDecision
import org.fossify.messages.forwarding.ForwardingRuleEngine
import org.fossify.messages.forwarding.ForwardingRulesConfig
import org.fossify.messages.forwarding.MultiChannelForwardWorker
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.PushPlusConfig
import org.fossify.messages.helpers.ReceiverUtils.isMessageFilteredOut
import org.fossify.messages.helpers.ShadowHmacHelper
import org.fossify.messages.helpers.ShadowRepository
import org.fossify.messages.helpers.refreshConversations
import org.fossify.messages.helpers.refreshMessages
import org.fossify.messages.helpers.stripInvisibleAndTrim
import org.fossify.messages.messaging.IncomingSmsUiSyncWorker
import org.fossify.messages.messaging.ReceivingSubscriptionReader
import org.fossify.messages.messaging.SmsIngressIdentity
import org.fossify.messages.messaging.SmsIngressJournal
import org.fossify.messages.messaging.SmsRecoveryWorker
import org.fossify.messages.messaging.SmsRoleDiagnostics
import org.fossify.messages.models.Message
import org.fossify.messages.models.MessageOperation
import org.fossify.messages.remote.RemoteSmsCommandProcessor
import org.json.JSONArray
import org.json.JSONObject

/**
 * Serial foreground owner for incoming SMS processing. The service remains runnable while the
 * screen is off, verifies provider persistence before notifying or forwarding, and asks Android to
 * redeliver an interrupted intent.
 */
open class IncomingSmsService : Service() {
    /**
     * 本次服务实例是否真的拿到了前台身份。
     *
     * 系统的"接受 FGS 启动"与"允许展示前台通知"是两步：`startForegroundService()` 成功只代表 第一步通过，`startForeground()`
     * 仍可能被拒（见 [onCreate]）。false 时进程只是普通后台进程， 随时可能被回收，因此处理完必须再补一次补偿扫描。
     */
    @Volatile
    private var foregroundStarted = false
    private val activeTasks = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile
    private var lastStartId = 0

    private fun finishStart(startId: Int) {
        synchronized(this) {
            if (startId > lastStartId) lastStartId = startId
            if (activeTasks.decrementAndGet() <= 0) {
                stopSelfResult(lastStartId)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // FGS「半程失败」防护：startForegroundService() 已被系统接受（enqueue() 因此返回 true，
        // 接收侧的降级路径不会执行），但 startForeground() 本身仍可能抛异常——
        //   · Android 14+：specialUse 类型未获批准 → SecurityException /
        //     InvalidForegroundServiceTypeException
        //   · 部分 OEM：在 startForeground() 处再做一次后台启动 / 通知权限校验
        // 异常若穿出 onCreate，服务直接崩溃、intent 永远不会被 processIncoming 消费，
        // 而接收侧已经认为"交给前台服务了" → 短信彻底丢失且无任何兜底。
        // 因此这里吞掉异常、记日志、继续走 processIncoming（尽力而为），并立刻入队一次补偿扫描。
        foregroundStarted = try {
            startInForeground()
            true
        } catch (error: Throwable) {
            Log.e(TAG, "startForeground failed; continuing without foreground status", error)
            runCatching {
                PushPlusConfig(applicationContext).lastReceiverStatus =
                    "广播已到达，前台通知启动失败（降级处理）：${error.message ?: error.javaClass.simpleName}"
                SmsRecoveryWorker.enqueueNow(applicationContext)
            }.onFailure { enqueueError ->
                Log.w(TAG, "minimal: recovery enqueue after startForeground failure failed", enqueueError)
            }
            false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(this) {
            activeTasks.incrementAndGet()
            if (startId > lastStartId) lastStartId = startId
        }
        // Every startForegroundService() call sets r.fgRequired on Android 12+; re-assert
        // startForeground() before any early stopSelfResult() so rapid dual-action broadcasts
        // (SMS_DELIVER + SMS_RECEIVED) never trigger ForegroundServiceDidNotStartInTimeException.
        if (runCatching { startInForeground(); true }.getOrDefault(false)) {
            foregroundStarted = true
        }
        if (intent == null) {
            finishStart(startId)
            return START_NOT_STICKY
        }

        try {
            serviceExecutor.execute {
                var wakeLock: PowerManager.WakeLock? = null
                try {
                    wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                    wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
                    processReceipt(intent)
                } catch (error: Throwable) {
                    Log.e(TAG, "incoming SMS processing failed", error)
                    PushPlusConfig(applicationContext).lastReceiverStatus =
                        "广播已到达，处理失败：${error.message ?: error.javaClass.simpleName}"
                    runCatching { processMinimal(applicationContext, intent) }
                        .onFailure { Log.e(TAG, "minimal fallback after processing failure failed", it) }
                    runCatching { SmsRecoveryWorker.enqueueNow(applicationContext) }
                        .onFailure { err -> Log.w(TAG, "recovery enqueue failed", err) }
                } finally {
                    try {
                        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
                            .onFailure { Log.w(TAG, "wake lock release failed", it) }
                        if (!foregroundStarted) {
                            runCatching { SmsRecoveryWorker.enqueueNow(applicationContext) }
                                .onFailure { Log.w(TAG, "completion recovery registration failed", it) }
                        }
                    } finally {
                        finishStart(startId)
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            val appCtx = applicationContext
            try {
                fallbackScheduler.execute {
                    try {
                        runCatching { processMinimal(appCtx, intent) }
                        runCatching { SmsRecoveryWorker.enqueueNow(appCtx) }
                    } finally {
                        finishStart(startId)
                    }
                }
            } catch (_: Throwable) {
                finishStart(startId)
            }
            return START_NOT_STICKY
        }
        return START_REDELIVER_INTENT
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun processReceipt(source: Intent) =
        synchronized(SmsIngressJournal.processLock) {
            val journal = SmsIngressJournal(this)
            val intent = journal.stage(source)
            val receipt = journal.receipt(intent) ?: error("missing_ingress_receipt")
            if (receipt.done) return@synchronized
            processIncoming(intent)
        }

    private fun processIncoming(intent: Intent) {
        if (!SmsRoleDiagnostics.observe(this, "receive:${intent.action}")) {
            processMinimal(this, intent)
            return
        }
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (parts.isEmpty()) {
            Log.w(TAG, "${intent.action} contained no SMS parts")
            return
        }

        val address = parts.last().originatingAddress.orEmpty()
        if (address.isBlank()) {
            Log.w(TAG, "incoming SMS has no originating address")
            return
        }

        val body = buildString { parts.forEach { append(it.messageBody.orEmpty()) } }
        val sentAt = parts.minOfOrNull { it.timestampMillis }
            ?.takeIf { it > 0L }
            ?: (SmsIngressJournal(this).receipt(intent)?.receivedAt
                    ?: System.currentTimeMillis())
        val receivedAt =
            SmsIngressJournal(this).receipt(intent)?.receivedAt ?: System.currentTimeMillis()
        val subscriptionId = resolveSubscriptionId(this, intent)
        Log.d(TAG, "subscriptionId resolved: $subscriptionId from ${intent.action}")

        // 1A: Initialize Shadow Operation (Fail-open, non-blocking)
        val operationId = java.util.UUID.randomUUID().toString()
        ShadowRepository.recordOperation(
            this,
            MessageOperation(
                operationId = operationId,
                direction = "INCOMING",
                source = "BROADCAST",
                addressHmac = ShadowHmacHelper.calculateHmac(address, normalize = true),
                bodyHmac = ShadowHmacHelper.calculateHmac(body, normalize = true),
                bodyLength = body.length,
                subscriptionId = subscriptionId,
                pduCount = parts.size,
                messageTimestamp = sentAt,
                receivedAt = receivedAt
            )
        )
        ShadowRepository.recordStep(this, operationId, "OPERATION_CREATED", "SUCCESS")
        ShadowRepository.recordStep(this, operationId, "RECEIVER_ARRIVED", "SUCCESS")
        ShadowRepository.recordStep(this, operationId, "PDU_PARSED", "SUCCESS")

        val fingerprint =
            SmsIngressJournal(this).receipt(intent)?.key
                ?: fingerprint(address, body, sentAt, subscriptionId)
        if (wasPersisted(this, fingerprint) && SmsIngressJournal(this).receipt(intent) == null) {
            Log.i(TAG, "duplicate ${intent.action} ignored after successful persistence")
            ShadowRepository.recordStep(this, operationId, "DUPLICATE_CHECK", "SKIPPED", "Already persisted")
            return
        }

        val receiverStatus = PushPlusConfig(applicationContext)
        receiverStatus.lastReceiverStatus =
            "已收到${intent.action?.substringAfterLast('.').orEmpty()}，正在写入短信库"

        // P2-D：三路径统一语义——「过滤」只决定是否转发/通知，不决定是否入库。
        // 这里不再提前 return：被过滤的短信仍会写系统短信库 + 本地 Room（用户看得到），
        // 只是跳过转发、通知、远程指令与自动回复。
        // 之所以不再"完全不落库"：那会让同一条被过滤短信在正常模式下从系统短信库消失、
        // 在降级模式下却留存（历史行为分歧）；更糟的是"短信凭空消失"正是本项目 P0 的症状，
        // 用户无法区分"被我自己过滤了"和"短信丢了"。
        val requestedThreadId = getThreadId(address)
        val insertedMessageId = persistWithRetry(this, address, parts.last().pseudoSubject.orEmpty(),
            body, receivedAt, sentAt, requestedThreadId, subscriptionId,
                intent.getStringExtra(SmsIngressJournal.EXTRA_EVENT),
            )
        check(insertedMessageId > 0L) { "默认短信身份已变化，改用只读接收" }

        val resolvedThreadId = getSmsThreadId(insertedMessageId)
            .takeIf { it > 0L }
            ?: requestedThreadId.takeIf { it > 0L }
            ?: error("短信已写入，但无法取得 thread_id")

        ShadowRepository.updateOperation(this, operationId) {
            it.copy(
                providerMessageId = insertedMessageId,
                threadId = resolvedThreadId,
                providerInsertedAt = System.currentTimeMillis()
            )
        }

        // Only a verified provider insert can suppress a second delivery action.
        markPersisted(this, fingerprint)
        SmsRecoveryWorker.markObserved(applicationContext, receivedAt)
        Log.i(
            TAG,
            "SMS persisted: id=$insertedMessageId thread=$resolvedThreadId action=${intent.action}",
        )

        runCatching {
            writeLocalMessageMinimal(
                this,
                address,
                body,
                receivedAt,
                insertedMessageId,
                resolvedThreadId,
                subscriptionId,
                parts.last().status,
                intent.getStringExtra(SmsIngressJournal.EXTRA_EVENT),
            )
        }
            .onFailure {
                IncomingSmsUiSyncWorker.enqueue(
                    applicationContext,
                    address,
                    body,
                    receivedAt,
                    subscriptionId,
                    fingerprint,
                    insertedMessageId,
                )
            }
        val filteredOut = isFiltered(address, body)
        if (filteredOut) {
            Log.i(
                TAG,
                "incoming SMS from $address was filtered by user rules; persisting without forwarding",
            )
            ShadowRepository.recordStep(this, operationId, "FILTER_MATCHED", "OBSERVED")
        }

        if (!filteredOut) {
            SmsIngressJournal(this).receipt(intent)?.let { receipt ->
                org.fossify.messages.messaging.SmsIngressAlerts(this).enqueue(
                    receipt.key, insertedMessageId, address, body, resolvedThreadId)
            }
        }


        val ingress = SmsIngressIdentity(this).broadcast(address, body, sentAt, receivedAt,
            subscriptionId, fingerprint, insertedMessageId)
        val uniqueId = ingress.workId
        if (filteredOut) {
            // 关键：命中过滤时在转发历史中登记为 skipped。
            // 这样 SmsRecoveryWorker 扫描到此消息时（已经在 Room 里），
            // 能直接在 forwardedMessageIds 中看到记录，将其识别为"已由 FULL 路径判定过滤"，
            // 从而彻底防止 blockUnknownNumbers 等过滤被恢复扫描击穿并错误补发！
            runCatching {
                ForwardingHistoryStore(applicationContext).registerSkipped(
                    workId = uniqueId,
                    channel = "system",
                    sender = address,
                    body = body,
                    receivedAt = receivedAt,
                    subscriptionId = subscriptionId,
                    detail = "用户规则拦截（含陌生人/黑名单/关键词），不予转发"
                )
            }
        }

        val eventKey = intent.getStringExtra(SmsIngressJournal.EXTRA_EVENT)
        if (eventKey != null && !SmsIngressJournal(this).routingAllowed(eventKey)) return
        val rulesConfig = ForwardingRulesConfig(applicationContext)
        val ingressSimSnapshot =
            org.fossify.messages.messaging.SmsIngressSnapshots(this).snapshotForWork(uniqueId)
        val simSlotIndex =
            SmsIngressJournal(this).receipt(intent)?.slot?.takeIf { it >= 0 }
                ?: ingressSimSnapshot?.slotIndex?.takeIf { it >= 0 }
                ?: org.fossify.messages.messaging.ReceivingSubscriptionReader.slotForSubscription(
                    this,
                    subscriptionId,
                )

        val multiConfig = MultiForwardConfig(applicationContext)
        val allConfiguredInstances = runCatching {
            org.fossify.messages.forwarding.repository.ChannelRepository
                .getInstance(applicationContext)
                .getInstances()
        }.getOrElse { multiConfig.channelInstances() }
        val enabledForwardChannels = buildSet {
            if (receiverStatus.enabled) add(ForwardingChannels.PUSHPLUS)
            addAll(multiConfig.enabledChannelIds())
            allConfiguredInstances.filter { it.enabled && it.hasDispatchConfiguration() }
                .forEach { add(it.channelType) }
        }
        // 命中过滤的短信不跑规则求值：它根本不会走到转发阶段，求值结果无人消费（下游
        // `lastDecision` 写入、`registerSkipped`、转发入队全都被 `!filteredOut` 守卫）。
        // 同时也不该写 `lastDecision`——那是"为什么没转发"的**转发规则**视图，而被过滤的短信
        // 没转发的原因是用户过滤规则（黑名单/关键词），写一条"转发规则未允许：X渠道"既误导用户，
        // 又会覆盖掉上一条非过滤短信的真实决策。
        val ruleDecision = if (!filteredOut && rulesConfig.enabled) {
            ForwardingRuleEngine(
                rules = rulesConfig.rules,
                instancesById = allConfiguredInstances.associateBy { it.id },
                clock = { receivedAt },
            ).evaluate(
                sender = address,
                body = body,
                subscriptionId = subscriptionId,
                channelCandidates = rulesConfig.channelCandidatesForScope(enabledForwardChannels),
                simSlotIndex = simSlotIndex,
                resolveContent = { rule, action, text ->
                    val template = action.customTemplate.takeIf { action.templateMode == org.fossify.messages.forwarding.RuleTemplateMode.CUSTOM }
                        ?: rule.customTemplate.takeIf(String::isNotBlank)
                    if (template != null) {
                        ForwardingMessageFormatter.renderRuleTemplate(
                            this,
                            template,
                            address,
                            text,
                            sentAt,
                            subscriptionId,
                            simSnapshot = ingressSimSnapshot,
                        )
                    } else {
                        ForwardingMessageFormatter.format(
                            this,
                            address,
                            text,
                            sentAt,
                            subscriptionId,
                            simSnapshot = ingressSimSnapshot,
                        ).content
                    }
                }
            )
        } else {
            null
        }
        // ruleDecision 在 filteredOut 时恒为 null，这里无需再判 filteredOut
        if (ruleDecision?.blockedChannels?.isNotEmpty() == true) {
            val decisionTime = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date())
            val blockedNames = ruleDecision.blockedChannels
                .map(ForwardingChannels::displayName)
                .joinToString("、")
            rulesConfig.lastDecision = "$decisionTime · $address · $blockedNames · ${ruleDecision.reason}"
        }

        val remoteCommandAllowed = !rulesConfig.affectsRemoteCommands() ||
            !rulesConfig.enabled ||
            rulesConfig.rules.none { it.enabled } ||
            ruleDecision?.matchedRules?.isNotEmpty() == true
        
        // 命中过滤的短信不消费远程指令：过滤语义 = "用户不想让这条短信产生任何副作用"，
        // 这与改动前的行为一致（此前 filtered 直接 return，根本走不到这里）。
        ShadowRepository.recordStep(this, operationId, "REMOTE_COMMAND_OBSERVED", "STARTED")
        val remoteCommandConsumed = if (filteredOut) {
            false
        } else {
            RemoteSmsCommandProcessor.tryConsume(
                context = this,
                sender = address,
                body = body,
                subscriptionId = subscriptionId,
                messageTimestamp = sentAt,
                messageId = insertedMessageId,
                allowExecution = remoteCommandAllowed,
            )
        }
        if (remoteCommandConsumed) {
            ShadowRepository.recordStep(this, operationId, "REMOTE_COMMAND_OBSERVED", "SUCCESS", "Consumed")
        }

        ShadowRepository.recordStep(this, operationId, "FORWARDING_OBSERVED", "STARTED")
        val alreadyForwardedByNotification = consumeNotificationForwardMatch(
            body = body,
            sender = address,
            subscriptionId = subscriptionId,
        )
        if (!filteredOut && !remoteCommandConsumed && alreadyForwardedByNotification) {
            recordNotificationAlreadyForwarded(
                context = applicationContext,
                workId = uniqueId,
                sender = address,
                body = body,
                receivedAt = receivedAt,
                subscriptionId = subscriptionId,
            )
        }
        val hasAnyForwardTarget = multiConfig.anyEnabled() ||
            receiverStatus.enabled ||
            enabledForwardChannels.isNotEmpty()
        val forwardingTemporarilyPaused = !filteredOut && !remoteCommandConsumed &&
            org.fossify.messages.forwarding.ForwardingPauseController.isPaused(applicationContext)
        if (forwardingTemporarilyPaused) {
            recordNotificationAlreadyForwarded(
                context = applicationContext,
                workId = uniqueId,
                sender = address,
                body = body,
                receivedAt = receivedAt,
                subscriptionId = subscriptionId,
                customDetail = "处于临时暂停自动转发时段，已仅保存在本机收件箱",
            )
        }
        val burstPermittedTargets = if (!filteredOut && !remoteCommandConsumed &&
            !alreadyForwardedByNotification && !forwardingTemporarilyPaused && hasAnyForwardTarget
        ) {
            org.fossify.messages.forwarding.BurstFloodProtector.resolvePermittedNetworkTargetKeys(
                context = applicationContext,
                ruleDecision = ruleDecision,
            )
        } else {
            emptySet()
        }
        val foldedIntoBurstDigest = burstPermittedTargets.isNotEmpty() &&
            org.fossify.messages.forwarding.BurstFloodProtector.interceptIfFlooding(
                context = applicationContext,
                enabled = multiConfig.burstProtectionEnabled,
                thresholdIn30s = multiConfig.burstThresholdCount,
                sender = address,
                body = body,
                receivedAt = receivedAt,
                targetKeys = burstPermittedTargets,
            )
        if (foldedIntoBurstDigest) {
            recordNotificationAlreadyForwarded(
                context = applicationContext,
                workId = uniqueId,
                sender = address,
                body = body,
                receivedAt = receivedAt,
                subscriptionId = subscriptionId,
                customDetail = "命中防短信轰炸保护，已自动合并入 15 秒摘要卡片推送",
            )
        }
        if (!filteredOut && !remoteCommandConsumed && !alreadyForwardedByNotification &&
            !forwardingTemporarilyPaused && !foldedIntoBurstDigest
        ) {
            val history = ForwardingHistoryStore(applicationContext)
            if (ruleDecision != null) {
                // 1. 记录规则跳过渠道
                ruleDecision.blockedChannels
                    .intersect(enabledForwardChannels)
                    .forEach { channel ->
                        history.registerSkipped(
                            workId = uniqueId,
                            channel = channel,
                            sender = address,
                            body = body,
                            receivedAt = receivedAt,
                            subscriptionId = subscriptionId,
                            detail = "转发规则未允许：${ruleDecision.reason}",
                        )
                    }

                // 2. 实例级靶向投递
                if (ruleDecision.targets.isNotEmpty()) {
                    ruleDecision.targets.forEach { target ->
                        val targetKey = target.instanceId.ifBlank { target.channelType }
                        ShadowRepository.recordDelivery(this, operationId, targetKey, "QUEUED")
                        MultiChannelForwardWorker.enqueueSingle(
                            context = this,
                            sender = address,
                            body = target.renderedContent,
                            receivedAt = receivedAt,
                            subscriptionId = subscriptionId,
                            uniqueId = "$uniqueId-${target.ruleId.take(8)}-${target.actionId.take(8)}",
                            targetChannel = target.channelType,
                            allowedChannels = if (target.instanceId.isNotBlank()) setOf(target.instanceId) else setOf(target.channelType),
                            isTest = false,
                            operationId = operationId,
                            targetInstanceId = target.instanceId,
                            ruleId = target.ruleId,
                            actionId = target.actionId,
                            bodyAlreadyRendered = true,
                            allowSimLabelPrefix = target.allowSimLabelPrefix,
                            threadId = resolvedThreadId,
                            originalSim = ingressSimSnapshot,
                            rawBody = body,
                        )
                    }
                } else {
                    Log.i(TAG, "rules enabled but matched 0 targets: ${ruleDecision.reason}")
                }
                enqueueStandaloneSmsDirectIfOutOfRuleScope(
                    context = this,
                    address = address,
                    body = body,
                    receivedAt = receivedAt,
                    subscriptionId = subscriptionId,
                    uniqueId = uniqueId,
                    operationId = operationId,
                    threadId = resolvedThreadId,
                    originalSim = ingressSimSnapshot,
                    rulesConfig = rulesConfig,
                )
            } else if (hasAnyForwardTarget) {
                // 规则未启用时仍按实例逐一投递，不能把同类型多个实例压缩成一个类型。
                enqueueForwardingFallback(
                    context = this,
                    address = address,
                    body = body,
                    receivedAt = receivedAt,
                    subscriptionId = subscriptionId,
                    uniqueId = uniqueId,
                    operationId = operationId,
                    threadId = resolvedThreadId,
                    originalSim = ingressSimSnapshot,
                )
            }
        }

        eventKey?.let { SmsIngressJournal(this).phase(it, "forwarding_decision_registered") }

        // Automatic SMS reply engine evaluation
        if (!filteredOut && !remoteCommandConsumed) {
            runCatching {
                val autoReplyResult = AutoReplyProcessor.processIncoming(
                    context = this,
                    senderNumber = address,
                    messageBody = body,
                    incomingSubId = subscriptionId,
                    sourceId = fingerprint
                )
                if (autoReplyResult is AutoReplyProcessor.Result.Executed) {
                    ShadowRepository.recordStep(this, operationId, "AUTO_REPLY", "QUEUED", "Rule: ${autoReplyResult.ruleName}")
                }
            }.onFailure { e ->
                Log.e(TAG, "AutoReply evaluation error", e)
            }
        }

        receiverStatus.lastReceiverStatus = if (filteredOut) {
            "已接收并写入短信库（命中过滤规则，未转发/未通知），短信ID：$insertedMessageId，发送方：$address"
        } else {
            "已接收并写入短信库，短信ID：$insertedMessageId，发送方：$address"
        }

        ShadowRepository.recordStep(this, operationId, "LEGACY_PIPELINE_RETURNED", "SUCCESS")
        SmsIngressJournal(this).receipt(intent)?.let {
            SmsIngressJournal(this).phase(it.key, "processing_completed")
            SmsIngressJournal(this).complete(it.key)
        }
    }

    private fun isFiltered(address: String, body: String): Boolean =
        isFilteredForReceive(this, address, body)

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.keep_alive_channel_name),
                    NotificationManager.IMPORTANCE_MIN,
                ).apply {
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                },
            )
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_messenger)
            .setContentTitle(getString(R.string.keep_alive_notification_title))
            .setContentText(getString(R.string.incoming_sms_processing))
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    NOTIFICATION_ID,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "IncomingSmsService"
        private const val CHANNEL_ID = "incoming_sms_processing"
        private const val NOTIFICATION_ID = 19082
        private const val WAKE_LOCK_TAG = "smsforwarder:incoming-service"
        private const val WAKE_LOCK_TIMEOUT_MS = 60_000L
        private const val DUPLICATE_PREFS = "sms_receiver_state"
        private const val KEY_LAST_FINGERPRINT = "last_fingerprint"
        private const val KEY_RECENT_FINGERPRINTS = "recent_fingerprints"
        private const val MAX_RECENT_FINGERPRINTS = 100
        private const val DUPLICATE_WINDOW_MS = 24 * 60 * 60 * 1000L
        /** 普通接收阶段预算；持久化恢复重放不受此门限限制。 */
        private const val MINIMAL_BUDGET_MS = 8_000L
        private val duplicateLock = Any()

        /**
         * Hands the protected SMS broadcast to the foreground service.
         *
         * @return true when Android accepted the foreground-service start; false when the platform
         *   or OEM refused it (Android 12+ background-start restriction, OEM freeze…). Only
         *   [IllegalStateException] (the parent of ForegroundServiceStartNotAllowedException, so it
         *   covers API 31+ as well as bare OEM throws without any API-level class loading) and
         *   [SecurityException] are swallowed; anything else keeps propagating so real bugs stay
         *   visible.
         */
        fun enqueue(context: Context, source: Intent): Boolean {
            val serviceIntent = Intent(context, IncomingSmsService::class.java).apply {
                action = source.action
                replaceExtras(source)
            }
            return try {
                ContextCompat.startForegroundService(context, serviceIntent)
                true
            } catch (e: IllegalStateException) {
                Log.e(TAG, "foreground service start not allowed; caller must fall back", e)
                false
            } catch (e: SecurityException) {
                Log.e(TAG, "foreground service start denied; caller must fall back", e)
                false
            }
        }

        /**
         * Serial degraded processing over a durable ingress receipt. Provider uncertainty is
         * reconciled before any insert; basic Room data precedes contact enrichment. Filtering
         * matches FULL, and alerts use a separate durable publication outbox. Ordinary intake
         * limits expensive phases to a short budget; Worker replay finishes those phases without
         * reusing that budget. Original queue/submission/billing owners remain authoritative.
         */
        fun processMinimal(context: Context, source: Intent) =
            synchronized(SmsIngressJournal.processLock) {
                val journal = SmsIngressJournal(context)
                val staged = journal.stage(source)
                if (journal.receipt(staged)?.done == true) return@synchronized
                processMinimalOwned(context, staged)
            }

        // Retain the legacy pipeline's structural debt while adding a durable serial owner; do not
        // replace its queue/guards.
        @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
        private fun processMinimalOwned(context: Context, source: Intent) {
            val appContext = context.applicationContext
            val startedAt = System.currentTimeMillis()
            val recovery = source.getBooleanExtra(SmsIngressJournal.EXTRA_REPLAY, false)
            try {
                val parts = Telephony.Sms.Intents.getMessagesFromIntent(source)
                if (parts.isEmpty()) {
                    Log.w(TAG, "minimal: ${source.action} contained no SMS parts")
                    return
                }
                val address = parts.last().originatingAddress.orEmpty()
                if (address.isBlank()) {
                    Log.w(TAG, "minimal: incoming SMS has no originating address")
                    return
                }
                val body = buildString { parts.forEach { append(it.messageBody.orEmpty()) } }
                val sentAt = parts.minOfOrNull { it.timestampMillis }
                    ?.takeIf { it > 0L }
                    ?: (SmsIngressJournal(appContext).receipt(source)?.receivedAt
                            ?: System.currentTimeMillis())
                val receipt = SmsIngressJournal(appContext).receipt(source)
                val receivedAt = receipt?.receivedAt ?: System.currentTimeMillis()
                val subscriptionId = resolveSubscriptionId(appContext, source)
                val fingerprint = receipt?.key ?: fingerprint(address, body, sentAt, subscriptionId)

                // 2a. 幂等：SMS_DELIVER 与 SMS_RECEIVED 可能双发，已入库则直接停止。
                if (wasPersisted(appContext, fingerprint) && receipt == null) {
                    Log.i(TAG, "minimal: duplicate ${source.action} ignored after successful persistence")
                    return
                }

                // 廉价过滤（微秒级，不查联系人）。命中时仍然写库保证不丢，只是不转发。
                var filteredOut = isFilteredCheap(appContext, address, body)
                if (filteredOut) {
                    Log.i(TAG, "minimal: $address matched user filter; will persist but skip forwarding")
                }

                // 1. 写系统短信库
                val ownsSms = SmsRoleDiagnostics.observe(appContext, "minimal:${source.action}")
                val requestedThreadId = if (ownsSms) appContext.getThreadId(address) else 0L
                val insertedMessageId = try {
                    persistWithRetry(
                        context = appContext,
                        address = address,
                        subject = parts.last().pseudoSubject.orEmpty(),
                        body = body,
                        receivedAt = receivedAt,
                        sentAt = sentAt,
                        threadId = requestedThreadId,
                        subscriptionId = subscriptionId,
                            eventKey = receipt?.key,
                        )
                } catch (e: Exception) {
                    Log.e(TAG, "minimal: SMS provider insert failed", e)
                    PushPlusConfig(appContext).lastReceiverStatus =
                        "广播已到达，前台服务不可用且短信库写入失败：${e.message ?: e.javaClass.simpleName}"
                    SmsRecoveryWorker.enqueueNow(appContext)
                    -1L
                }

                if (insertedMessageId < 0L) {
                    // UI repair must not depend on the forwarding identity database succeeding.
                    IncomingSmsUiSyncWorker.enqueue(
                        appContext, address, body, receivedAt, subscriptionId, fingerprint,
                        insertedMessageId,
                    )
                    // Keep PII in memory only: after giving the system SMS app a short window
                    // to write to Telephony Provider, persist a local-only fallback if hidden.
                    scheduleLocalFallbackSms(
                        context = appContext,
                        rawSender = address,
                        body = body,
                        receivedAt = receivedAt,
                        subscriptionId = subscriptionId,
                        status = parts.last().status,
                    )
                }
                val ingress = SmsIngressIdentity(appContext).broadcast(address, body,
                    parts.minOf { it.timestampMillis }.coerceAtLeast(0L), receivedAt, subscriptionId,
                    fingerprint, insertedMessageId)
                if (!ownsSms) {
                    PushPlusConfig(appContext).lastReceiverStatus = "非默认短信模式：跳过系统写库，按广播转发"
                    SmsRecoveryWorker.enqueueNow(appContext)
                }
                if (insertedMessageId < 0L) {
                    // Do not claim a routing failure until Provider persistence was attempted.
                    val routingAllowed =
                        receipt?.let { SmsIngressJournal(appContext).routingAllowed(it.key) } != false
                    filteredOut = isFilteredForReceive(appContext, address, body)
                    if (!filteredOut && receipt != null) {
                        org.fossify.messages.messaging.SmsIngressAlerts(appContext)
                            .enqueue(receipt.key, insertedMessageId, address, body, 0L)
                    }
                    // Provider 写入失败时转发是最后一份拷贝：SmsRecoveryWorker 扫的是 Provider，
                    // 没写进去的消息它不会发现，因此这里仍然必须入队转发（除非被用户规则拦截）。
                    val alreadyByNotify = consumeNotificationForwardMatch(
                        body = body,
                        sender = address,
                        subscriptionId = subscriptionId,
                    )
                    if (!filteredOut && routingAllowed && alreadyByNotify) {
                        recordNotificationAlreadyForwarded(
                            context = appContext,
                            workId = ingress.workId,
                            sender = address,
                            body = body,
                            receivedAt = ingress.receivedAt,
                            subscriptionId = subscriptionId,
                        )
                    } else if (!filteredOut && routingAllowed &&
                        org.fossify.messages.forwarding.ForwardingPauseController.isPaused(appContext, ingress.receivedAt)
                    ) {
                        recordNotificationAlreadyForwarded(
                            context = appContext,
                            workId = ingress.workId,
                            sender = address,
                            body = body,
                            receivedAt = ingress.receivedAt,
                            subscriptionId = subscriptionId,
                            customDetail = "自动转发处于临时暂停窗口，已跳过外发（本地短信照常处理）",
                        )
                    } else if (!filteredOut && routingAllowed) {
                        enqueueForwardingFallback(
                            context = appContext,
                            address = address,
                            body = body,
                            receivedAt = ingress.receivedAt,
                            subscriptionId = subscriptionId,
                            uniqueId = ingress.workId,
                            operationId = null,
                            ruleDecision = evaluateCheapRules(
                                appContext,
                                address,
                                body,
                                subscriptionId,
                                ingress.receivedAt,
                                explicitSlotIndex = receipt?.slot,
                            ),
                        )
                    }
                    if (!ownsSms && routingAllowed)
                        receipt?.let { SmsIngressJournal(appContext).complete(it.key)
                    }
                    return
                }

                // 2b. 只有确认写入成功后才登记指纹，抑制第二次投递。
                markPersisted(appContext, fingerprint)
                SmsRecoveryWorker.markObserved(appContext, receivedAt)
                Log.i(TAG, "minimal: SMS persisted id=$insertedMessageId action=${source.action}")

                val resolvedMinimalThreadId = appContext.getSmsThreadId(insertedMessageId)
                    .takeIf { it > 0L }
                    ?: requestedThreadId

                // 3. 本地 Room + 会话同步（不做联系人查询，姓名直接用号码兜底）
                if (org.fossify.messages.messaging.RecoveryExecutionPolicy.mayContinue(
                        recovery, System.currentTimeMillis() - startedAt, MINIMAL_BUDGET_MS)) {
                    runCatching {
                        writeLocalMessageMinimal(
                            context = appContext,
                            address = address,
                            body = body,
                            date = receivedAt,
                            messageId = insertedMessageId,
                            threadId = resolvedMinimalThreadId,
                            subscriptionId = subscriptionId,
                            status = parts.last().status,
                            eventKey = receipt?.key,
                        )
                    }.onFailure { error ->
                        Log.e(TAG, "minimal: local refresh failed (non-fatal)", error)
                        IncomingSmsUiSyncWorker.enqueue(appContext, address, body, receivedAt, subscriptionId, fingerprint,
                                insertedMessageId,
                            )
                    }
                } else {
                    Log.w(TAG, "minimal: skipped local sync, budget exhausted after ${System.currentTimeMillis() - startedAt}ms")
                    IncomingSmsUiSyncWorker.enqueue(appContext, address, body, receivedAt, subscriptionId, fingerprint,
                        insertedMessageId,
                    )
                }

                // Basic Provider/Room storage precedes routing verification. A broken
                // forwarding configuration cannot suppress receipt persistence.
                val routingAllowed =
                    receipt?.let { SmsIngressJournal(appContext).routingAllowed(it.key) } != false
                filteredOut = isFilteredForReceive(appContext, address, body)
                if (!filteredOut && receipt != null) {
                    org.fossify.messages.messaging.SmsIngressAlerts(appContext).enqueue(
                        receipt.key, insertedMessageId, address, body, resolvedMinimalThreadId)
                }

                // Ordinary intake may defer an expensive phase; durable Worker replay must finish
                // it instead of repeatedly deferring behind its own Provider ownership marker.
                // Always consume paired notification credit even if filteredOut, preventing stale 60s credit leaks.
                val alreadyByNotifyPersisted = consumeNotificationForwardMatch(
                    body = body,
                    sender = address,
                    subscriptionId = subscriptionId,
                )
                var budgetBlockedForwarding = false
                if (filteredOut) {
                    Log.i(TAG, "minimal: skipped forwarding for filtered sender $address (id=$insertedMessageId)")
                } else if (!routingAllowed) {
                    budgetBlockedForwarding = true
                } else if (alreadyByNotifyPersisted) {
                    recordNotificationAlreadyForwarded(
                        context = appContext,
                        workId = ingress.workId,
                        sender = address,
                        body = body,
                        receivedAt = ingress.receivedAt,
                        subscriptionId = subscriptionId,
                    )
                } else if (org.fossify.messages.forwarding.ForwardingPauseController.isPaused(appContext, ingress.receivedAt)) {
                    recordNotificationAlreadyForwarded(
                        context = appContext,
                        workId = ingress.workId,
                        sender = address,
                        body = body,
                        receivedAt = ingress.receivedAt,
                        subscriptionId = subscriptionId,
                        customDetail = "自动转发处于临时暂停窗口，已跳过外发（本地已完整入库）",
                    )
                } else if (!org.fossify.messages.messaging.RecoveryExecutionPolicy.mayContinue(
                        recovery, System.currentTimeMillis() - startedAt, MINIMAL_BUDGET_MS)) {
                    Log.w(
                        TAG,
                        "minimal: skipped forwarding (id=$insertedMessageId), budget exhausted " +
                            "after ${System.currentTimeMillis() - startedAt}ms",
                    )
                    budgetBlockedForwarding = true
                    runCatching { SmsRecoveryWorker.enqueueNow(appContext) }
                        .onFailure { error -> Log.w(TAG, "minimal: recovery enqueue failed", error) }
                } else {
                    enqueueForwardingFallback(
                        context = appContext,
                        address = address,
                        body = body,
                        receivedAt = ingress.receivedAt,
                        subscriptionId = subscriptionId,
                        uniqueId = ingress.workId,
                        operationId = null,
                        // P1-B：降级期间也必须应用用户的渠道白名单，否则"屏蔽某渠道"会失效。
                        ruleDecision = evaluateCheapRules(
                            appContext,
                            address,
                            body,
                            subscriptionId,
                            ingress.receivedAt,
                            explicitSlotIndex = receipt?.slot,
                        ),
                        threadId = resolvedMinimalThreadId,
                    )
                }

                if (
                    !budgetBlockedForwarding &&
                        appContext.messagesDB.getMessageWithId(insertedMessageId) != null
                )
                    receipt?.let { SmsIngressJournal(appContext).complete(it.key)
                }

                PushPlusConfig(appContext).lastReceiverStatus = when {
                    filteredOut ->
                        "已接收并写入短信库（降级路径，命中过滤未转发），短信ID：$insertedMessageId，发送方：$address"
                        !routingAllowed -> "已接收并写入短信库，配置已变化，旧事件转发已暂停待核对"
                        budgetBlockedForwarding ->
                        "已接收并写入短信库（降级路径，预算耗尽未即时转发，已排入补偿扫描），" +
                            "短信ID：$insertedMessageId，发送方：$address"
                    else ->
                        "已接收并写入短信库（降级路径），短信ID：$insertedMessageId，发送方：$address"
                }
            } catch (error: Throwable) {
                // 兜底：绝不把异常抛回 onReceive，否则广播未被消费 = 短信永久丢失。
                Log.e(TAG, "minimal: degraded handling failed", error)
                runCatching {
                    PushPlusConfig(appContext).lastReceiverStatus =
                        "广播已到达，降级处理失败：${error.message ?: error.javaClass.simpleName}"
                    SmsRecoveryWorker.enqueueNow(appContext)
                }
            }
        }

        /** Shared receive filter. All paths persist basic local data before contact lookups. */
        fun isFilteredForReceive(context: Context, address: String, body: String): Boolean {
            if (isFilteredCheap(context, address, body)) return true
            val isWhitelisted = context.config.isNumberWhitelisted(address)
            if (!isWhitelisted && context.baseConfig.blockUnknownNumbers) {
                val result = runCatching {
                    context
                        .getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
                        .use { privateCursor ->
                            SimpleContactsHelper(context).existsSync(address, privateCursor)
                        }
                }
                    .getOrNull()
                if (result == ContactLookupResult.NotFound) return true
            }
            return false
        }

        fun isFilteredCheap(context: Context, address: String, body: String): Boolean {
            if (context.config.isNumberWhitelisted(address)) return false
            if (context.config.isNumberBlacklisted(address)) return true
            if (isMessageFilteredOut(context, body)) return true
            return context.isNumberBlocked(address)
        }

        /**
         * 降级路径的"廉价规则子集"：只求值**渠道白名单 + 实例白名单**，不渲染模板、不查联系人。
         *
         * 规则求值本身是纯内存字符串匹配（不传 `resolveContent` 时引擎不会渲染模板）， 真正昂贵的是模板渲染与联系人查询，因此这个子集可以安全地放进 goAsync
         * 预算内。
         *
         * 与 FULL 路径的差别：FULL 会用 `resolveContent` 逐目标渲染自定义模板并按 `ruleDecision.targets`
         * 精准投递；降级路径不做模板渲染，只按 [ForwardingRuleDecision.allowedChannels] /
         * [ForwardingRuleDecision.allowedInstanceIds] 对启用渠道做白名单过滤，投递正文仍走默认格式化。
         *
         * @return null = 规则未启用 / 求值失败（不限制渠道，与改动前行为一致）； 非 null = 只允许该决策允许的渠道类型与实例。
         */
        fun evaluateCheapRules(
            context: Context,
            address: String,
            body: String,
            subscriptionId: Int,
            receivedAt: Long = System.currentTimeMillis(),
            explicitSlotIndex: Int? = null,
        ): ForwardingRuleDecision? {
            val rulesConfig = runCatching { ForwardingRulesConfig(context) }.getOrNull() ?: return null
            if (!rulesConfig.enabled) return null
            val allInstances = runCatching {
                org.fossify.messages.forwarding.repository.ChannelRepository
                    .getInstance(context)
                    .getInstances()
            }.getOrElse { runCatching { MultiForwardConfig(context).channelInstances() }.getOrDefault(emptyList()) }
            val enabledChannels = runCatching {
                buildSet {
                    if (PushPlusConfig(context).enabled) add(ForwardingChannels.PUSHPLUS)
                    addAll(MultiForwardConfig(context).enabledChannelIds())
                    allInstances.filter { it.enabled && it.hasDispatchConfiguration() }
                        .forEach { add(it.channelType) }
                }
            }.getOrDefault(emptySet())
            val simSlotIndex = explicitSlotIndex?.takeIf { it >= 0 }
                ?: ReceivingSubscriptionReader.slotForSubscription(context, subscriptionId)
            return runCatching {
                ForwardingRuleEngine(
                    rules = rulesConfig.rules,
                    instancesById = allInstances.associateBy { it.id },
                    clock = { receivedAt },
                ).evaluate(
                    sender = address,
                    body = body,
                    subscriptionId = subscriptionId,
                    channelCandidates = rulesConfig.channelCandidatesForScope(enabledChannels),
                    simSlotIndex = simSlotIndex,
                    resolveContent = { rule, action, text ->
                        val template = action.customTemplate
                            .takeIf { action.templateMode == org.fossify.messages.forwarding.RuleTemplateMode.CUSTOM }
                            ?: rule.customTemplate.takeIf(String::isNotBlank)
                        if (template != null) ForwardingMessageFormatter.renderRuleTemplate(
                            context, template, address, text, receivedAt, subscriptionId)
                        else ForwardingMessageFormatter.format(context, address, text, receivedAt, subscriptionId).content
                    },
                )
            }.onFailure { error ->
                Log.e(TAG, "minimal: cheap rule subset evaluation failed", error)
            }.getOrNull()
        }

        /** 按实例逐一入队转发，并兼容尚未转换成实例的旧版渠道配置。 FULL 与 MINIMAL 两条路径共用，避免实现漂移。 */
        fun enqueueForwardingFallback(
            context: Context,
            address: String,
            body: String,
            receivedAt: Long,
            subscriptionId: Int,
            uniqueId: String,
            operationId: String?,
            /**
             * 降级路径的廉价规则子集（见 [evaluateCheapRules]）。 null = 规则未启用 / 未求值 → 不限制渠道（与改动前行为一致）； 非 null =
             * 只允许 [ForwardingRuleDecision.allowedChannels] 内的渠道类型， 以及
             * [ForwardingRuleDecision.allowedInstanceIds] 内的实例。
             */
            ruleDecision: ForwardingRuleDecision? = null,
            threadId: Long = 0L,
            originalSim: org.fossify.messages.forwarding.ForwardingSimSnapshot? = null,
            allowedInstanceIdsOverride: Set<String>? = null,
        ): Int {
            if (ruleDecision != null) {
                var enqueued = 0
                ruleDecision.targets.forEach { target ->
                    if (allowedInstanceIdsOverride != null &&
                        target.instanceId.isNotBlank() &&
                        target.instanceId !in allowedInstanceIdsOverride
                    ) {
                        return@forEach
                    }
                    MultiChannelForwardWorker.enqueueSingle(
                        originalSim = originalSim,
                        context = context, sender = address,
                        body = target.renderedContent, receivedAt = receivedAt, subscriptionId = subscriptionId,
                        uniqueId = "$uniqueId-${target.ruleId.take(8)}-${target.actionId.take(8)}",
                        targetChannel = target.channelType,
                        allowedChannels = setOf(target.instanceId.ifBlank { target.channelType }),
                        isTest = false, operationId = operationId, targetInstanceId = target.instanceId,
                        ruleId = target.ruleId, actionId = target.actionId, bodyAlreadyRendered = true,
                        allowSimLabelPrefix = target.allowSimLabelPrefix, threadId = threadId,
                        rawBody = body)
                    enqueued++
                }
                if (enqueueStandaloneSmsDirectIfOutOfRuleScope(
                    context = context,
                    address = address,
                    body = body,
                    receivedAt = receivedAt,
                    subscriptionId = subscriptionId,
                    uniqueId = uniqueId,
                    operationId = operationId,
                    threadId = threadId,
                    originalSim = originalSim,
                    rulesConfig = runCatching { ForwardingRulesConfig(context) }.getOrNull(),
                )) {
                    enqueued++
                }
                return enqueued
            }
            val multiConfig = MultiForwardConfig(context)
            val pushPlusEnabled = PushPlusConfig(context).enabled
            val enabledInstances: List<ForwardingChannelInstance> = runCatching {
                org.fossify.messages.forwarding.repository.ChannelRepository
                    .getInstance(context)
                    .getEnabledInstances()
            }.onFailure { error ->
                Log.e(TAG, "forwarding: channel instances unavailable", error)
            }.getOrDefault(emptyList())

            val allowedInstances = if (allowedInstanceIdsOverride != null) {
                enabledInstances.filter { it.id in allowedInstanceIdsOverride }
            } else {
                enabledInstances
            }

            var enqueued = 0
            allowedInstances.forEach { instance ->
                operationId?.let { ShadowRepository.recordDelivery(context, it, instance.id, "QUEUED") }
                MultiChannelForwardWorker.enqueueSingle(
                    originalSim = originalSim,
                    context = context,
                    sender = address,
                    body = body,
                    receivedAt = receivedAt,
                    subscriptionId = subscriptionId,
                    uniqueId = "$uniqueId-${instance.id}",
                    targetChannel = instance.channelType,
                    allowedChannels = setOf(instance.id),
                    isTest = false,
                    operationId = operationId,
                    targetInstanceId = instance.id,
                    threadId = threadId,
                    rawBody = body,
                )
                enqueued++
            }

            // 兼容尚未转换成实例的旧版配置；同类型已有实例时避免重复发送。
            // instanceTypes 用"全部启用实例"（而非 allowedInstances）计算，这样被规则屏蔽的实例
            // 其同类型 legacy 通道也会一并被排除，不会绕过实例级屏蔽。
            val instanceTypes = enabledInstances.map { it.channelType }.toSet()
            val legacyChannels = if (allowedInstanceIdsOverride != null) {
                emptySet()
            } else {
                (multiConfig.enabledChannelIds() +
                    if (pushPlusEnabled) setOf(ForwardingChannels.PUSHPLUS) else emptySet())
                    .toSet() - instanceTypes
            }
            legacyChannels.forEach { channel ->
                operationId?.let { ShadowRepository.recordDelivery(context, it, channel, "QUEUED") }
                MultiChannelForwardWorker.enqueueSingle(
                    originalSim = originalSim,
                    context = context,
                    sender = address,
                    body = body,
                    receivedAt = receivedAt,
                    subscriptionId = subscriptionId,
                    uniqueId = "$uniqueId-legacy-$channel",
                    targetChannel = channel,
                    allowedChannels = setOf(channel),
                    isTest = false,
                    operationId = operationId,
                    threadId = threadId,
                    rawBody = body,
                )
                enqueued++
            }
            return enqueued
        }

        fun enqueueStandaloneSmsDirectIfOutOfRuleScope(
            context: Context,
            address: String,
            body: String,
            receivedAt: Long,
            subscriptionId: Int,
            uniqueId: String,
            operationId: String?,
            threadId: Long = 0L,
            originalSim: org.fossify.messages.forwarding.ForwardingSimSnapshot? = null,
            rulesConfig: ForwardingRulesConfig? = runCatching { ForwardingRulesConfig(context) }.getOrNull(),
        ): Boolean {
            if (rulesConfig == null || !rulesConfig.enabled ||
                rulesConfig.scope != ForwardingRulesConfig.SCOPE_FORWARDING_ONLY
            ) {
                return false
            }
            // Any SMS_DIRECT instance explicitly bound to a rule is governed by that rule's conditions
            // and MUST NOT fire unconditionally on non-matching/spam SMS!
            val allRules = rulesConfig.rules
            val ruleBoundSmsDirectIds = buildSet {
                for (rule in allRules) {
                    rule.targetInstanceIds.filter(String::isNotBlank).forEach(::add)
                    rule.actions.forEach { action ->
                        if (action.channelType == ForwardingChannels.SMS_DIRECT && action.targetInstanceId.isNotBlank()) {
                            add(action.targetInstanceId)
                        }
                    }
                }
            }
            val hasRuleBoundLegacySmsDirect = allRules.any { rule ->
                ForwardingChannels.SMS_DIRECT in rule.channels ||
                    rule.actions.any { it.channelType == ForwardingChannels.SMS_DIRECT && it.targetInstanceId.isBlank() }
            }
            val enabledInstances = runCatching {
                org.fossify.messages.forwarding.repository.ChannelRepository
                    .getInstance(context)
                    .getEnabledInstances()
            }.getOrDefault(emptyList())
            val smsDirectInstances = enabledInstances
                .filter { it.channelType == ForwardingChannels.SMS_DIRECT && it.id !in ruleBoundSmsDirectIds }
            var dispatched = false
            smsDirectInstances.forEach { instance ->
                operationId?.let { ShadowRepository.recordDelivery(context, it, instance.id, "QUEUED") }
                MultiChannelForwardWorker.enqueueSingle(
                    originalSim = originalSim,
                    context = context,
                    sender = address,
                    body = body,
                    receivedAt = receivedAt,
                    subscriptionId = subscriptionId,
                    uniqueId = "$uniqueId-${instance.id}",
                    targetChannel = ForwardingChannels.SMS_DIRECT,
                    allowedChannels = setOf(instance.id),
                    isTest = false,
                    operationId = operationId,
                    targetInstanceId = instance.id,
                    threadId = threadId,
                    rawBody = body,
                )
                dispatched = true
            }
            val hasAnySmsDirectInstance = enabledInstances.any { it.channelType == ForwardingChannels.SMS_DIRECT }
            if (!hasAnySmsDirectInstance && !hasRuleBoundLegacySmsDirect &&
                MultiForwardConfig(context).isChannelEnabled(ForwardingChannels.SMS_DIRECT)
            ) {
                operationId?.let { ShadowRepository.recordDelivery(context, it, ForwardingChannels.SMS_DIRECT, "QUEUED") }
                MultiChannelForwardWorker.enqueueSingle(
                    originalSim = originalSim,
                    context = context,
                    sender = address,
                    body = body,
                    receivedAt = receivedAt,
                    subscriptionId = subscriptionId,
                    uniqueId = "$uniqueId-legacy-${ForwardingChannels.SMS_DIRECT}",
                    targetChannel = ForwardingChannels.SMS_DIRECT,
                    allowedChannels = setOf(ForwardingChannels.SMS_DIRECT),
                    isTest = false,
                    operationId = operationId,
                    threadId = threadId,
                    rawBody = body,
                )
                dispatched = true
            }
            return dispatched
        }

        fun rawBodyDigest16(cleanBody: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(cleanBody.toByteArray(Charsets.UTF_8))
                .take(8)
                .joinToString("") { "%02x".format(it) }

        private fun writeLocalMessageMinimal(
            context: Context,
            address: String,
            body: String,
            date: Long,
            messageId: Long,
            threadId: Long,
            subscriptionId: Int,
            status: Int,
            eventKey: String? = null,
        ) {
            check(threadId > 0L) { "provider_thread_not_ready" }
            val participant = SimpleContact(
                rawId = 0,
                contactId = 0,
                name = address,
                photoUri = "",
                phoneNumbers = arrayListOf(
                    PhoneNumber(value = address, type = 0, label = "", normalizedNumber = address),
                ),
                birthdays = ArrayList(),
                anniversaries = ArrayList(),
            )
            val providerRead = runCatching {
                context.contentResolver
                    .query(
                        android.content.ContentUris.withAppendedId(
                            Telephony.Sms.CONTENT_URI,
                            messageId,
                        ),
                        arrayOf(Telephony.Sms.READ),
                        null,
                        null,
                        null,
                    )
                    ?.use { if (it.moveToFirst()) it.getInt(0) == 1 else null }
            }
                .getOrNull()
            val message = Message(
                id = messageId,
                body = body,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                status = status,
                participants = arrayListOf(participant),
                date = (date / 1000).toInt(),
                read =
                        providerRead
                            ?: context.messagesDB.getMessageWithKey(messageId, false)?.read
                            ?: false,
                threadId = threadId,
                isMMS = false,
                attachment = null,
                senderPhoneNumber = address,
                senderName = address,
                senderPhotoUri = "",
                subscriptionId = subscriptionId,
            )
            context.getMessagesDB().runInTransaction {
                org.fossify.messages.helpers.ConversationRefreshRevision.changed()
                val previous = context.messagesDB.getMessageWithKey(messageId, false)
                if (previous == null && messageId < SYNTHETIC_MESSAGE_BASE) {
                    val matchedSyn = context.messagesDB.getSyntheticMessagesBetween(
                        SYNTHETIC_MESSAGE_BASE, message.date - 2, message.date + 2,
                    ).singleOrNull { message.matchesLocalSms(it) }
                    if (matchedSyn != null) {
                        context.messagesDB.deleteByKey(matchedSyn.id, false)
                        if (matchedSyn.threadId != threadId && !context.messagesDB.hasThreadMessages(matchedSyn.threadId)) {
                            context.conversationsDB.deleteThreadId(matchedSyn.threadId)
                        }
                    }
                }
                context.messagesDB.insertOrUpdate(
                    message.copy(read = providerRead ?: previous?.read ?: message.read)
                )
                val old = context.conversationsDB.getConversationWithThreadId(threadId)
                val latest = context.messagesDB.getLatestNonRecycledMessage(threadId) ?: message
                val unread = context.messagesDB.countUnreadNonRecycledInboxMessages(threadId)
                context.conversationsDB.insertOrUpdate(
                    old?.copy(
                        snippet = latest.body,
                        date = latest.date,
                        read = unread == 0,
                        unreadCount = unread,
                        isScheduled = false,
                    )
                        ?: org.fossify.messages.models.Conversation(
                            threadId = threadId,
                            snippet = latest.body,
                            date = latest.date,
                            read = unread == 0,
                            title = address,
                            photoUri = "",
                            isGroupConversation = false,
                            phoneNumber = address,
                            unreadCount = unread,
                        )
                )
            }
            eventKey?.let { SmsIngressJournal(context).phase(it, "local_committed") }
            refreshMessages()
            refreshConversations()
            eventKey?.let { SmsIngressJournal(context).phase(it, "refresh_published") }
            runCatching {
                org.fossify.messages.messaging.SmsContactEnrichmentWorker.enqueue(context, messageId)
            }.onFailure { Log.w(TAG, "contact enrichment deferred", it) }
        }

        fun resolveSubscriptionId(context: Context, intent: Intent): Int =
            SmsIngressJournal(context).receipt(intent)?.sub
                ?: (ReceivingSubscriptionReader.read(context, intent).confirmedSubscriptionId ?: -1)

        fun persistWithRetry(
            context: Context,
            address: String,
            subject: String,
            body: String,
            receivedAt: Long,
            sentAt: Long,
            threadId: Long,
            subscriptionId: Int,
            eventKey: String? = null,
        ): Long =
            org.fossify.messages.messaging.SmsProviderPersistence.persistWithRetry(
                context,
                address,
                subject,
                body,
                receivedAt,
                sentAt,
                threadId,
                subscriptionId,
                eventKey,
            )

        fun wasPersisted(context: Context, fingerprint: String): Boolean = synchronized(duplicateLock) {
            val prefs = context.getSharedPreferences(DUPLICATE_PREFS, Context.MODE_PRIVATE)
            val rawEntries = decodePersistedFingerprints(
                prefs.getString(KEY_RECENT_FINGERPRINTS, "[]").orEmpty(),
            )
            val now = System.currentTimeMillis()
            val entries = rawEntries.filter { now - it.second in 0L..DUPLICATE_WINDOW_MS }
            if (entries.size != rawEntries.size) persistFingerprints(prefs, entries)
            prefs.getString(KEY_LAST_FINGERPRINT, null) == fingerprint || entries.any { it.first == fingerprint }
        }

        fun markPersisted(context: Context, fingerprint: String) = synchronized(duplicateLock) {
            val prefs = context.getSharedPreferences(DUPLICATE_PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val entries = decodePersistedFingerprints(
                prefs.getString(KEY_RECENT_FINGERPRINTS, "[]").orEmpty(),
            ).filter { now - it.second in 0L..DUPLICATE_WINDOW_MS }
                .filterNot { it.first == fingerprint }
                .plus(fingerprint to now)
                .takeLast(MAX_RECENT_FINGERPRINTS)
            persistFingerprints(prefs, entries)
            prefs.edit().remove(KEY_LAST_FINGERPRINT).commit()
        }

        private fun decodePersistedFingerprints(value: String): List<Pair<String, Long>> = runCatching {
            val array = JSONArray(value)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val entry = item.optString("value")
                    val timestamp = item.optLong("timestamp")
                    if (entry.isNotBlank() && timestamp > 0L) add(entry to timestamp)
                }
            }
        }.getOrDefault(emptyList())

        private fun persistFingerprints(
            prefs: android.content.SharedPreferences,
            entries: List<Pair<String, Long>>,
        ) {
            val encoded = JSONArray().apply {
                entries.forEach { (value, timestamp) ->
                    put(JSONObject().put("value", value).put("timestamp", timestamp))
                }
            }.toString()
            prefs.edit().putString(KEY_RECENT_FINGERPRINTS, encoded).commit()
        }

        fun fingerprint(
            address: String,
            body: String,
            sentAt: Long,
            subscriptionId: Int,
        ): String {
            val raw = "$address\u0000$body\u0000$sentAt\u0000$subscriptionId"
            return MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }

        data class LocalFallbackSmsResult(
            val write: LocalWrite,
            val resolvedAddress: String,
            val providerMessageId: Long,
            val threadId: Long,
            val subscriptionId: Int,
            val localMessageId: Long = providerMessageId,
        )

        private data class CrossPathToken(
            val timestamp: Long,
            val senderTail: String,
            val subscriptionId: Int,
        )

        private val unmatchedBroadcastTokens = HashMap<String, java.util.ArrayDeque<CrossPathToken>>()
        private val unmatchedNotificationTokens = HashMap<String, java.util.ArrayDeque<CrossPathToken>>()
        private val pairedBroadcastCredits = HashMap<String, java.util.ArrayDeque<CrossPathToken>>()
        private val recentBroadcastSignatures = HashMap<String, Pair<String, Long>>()
        private val notifyFallbackSeq = java.util.concurrent.atomic.AtomicLong(0L)
        private val forwardingClaimLock = Any()

        private fun normalizeSenderTail(sender: String): String = senderKey(sender)

        private fun compatibleCrossPathTokens(a: CrossPathToken, b: CrossPathToken): Boolean {
            if (a.subscriptionId != b.subscriptionId) {
                return false
            }
            if (a.senderTail.isNotEmpty() && b.senderTail.isNotEmpty() && a.senderTail != b.senderTail) {
                return false
            }
            return true
        }

        private fun removeFirstCompatible(
            queue: java.util.ArrayDeque<CrossPathToken>?,
            probe: CrossPathToken,
        ): CrossPathToken? {
            if (queue == null || queue.isEmpty()) return null
            val it = queue.iterator()
            while (it.hasNext()) {
                val candidate = it.next()
                if (compatibleCrossPathTokens(candidate, probe)) {
                    it.remove()
                    return candidate
                }
            }
            return null
        }

        private fun removeLastCompatible(
            queue: java.util.ArrayDeque<CrossPathToken>?,
            probe: CrossPathToken,
        ): Boolean {
            if (queue == null || queue.isEmpty()) return false
            val it = queue.descendingIterator()
            while (it.hasNext()) {
                val candidate = it.next()
                if (compatibleCrossPathTokens(candidate, probe)) {
                    it.remove()
                    return true
                }
            }
            return false
        }

        private val serviceExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "incoming-sms-service-worker").apply {
                isDaemon = true
                setUncaughtExceptionHandler { thread, throwable ->
                    Log.e(TAG, "Uncaught exception on thread ${thread.name}", throwable)
                }
            }
        }
        private val fallbackScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "sms-fallback-scheduler").apply {
                isDaemon = true
                setUncaughtExceptionHandler { thread, throwable ->
                    Log.e(TAG, "Uncaught exception on thread ${thread.name}", throwable)
                }
            }
        }

        private fun pruneCrossPathTokensLocked(nowMs: Long) {
            fun pruneDequeMap(map: HashMap<String, java.util.ArrayDeque<CrossPathToken>>, windowMs: Long) {
                val it = map.entries.iterator()
                while (it.hasNext()) {
                    val q = it.next().value
                    while (q.isNotEmpty() && kotlin.math.abs(nowMs - q.peekFirst()!!.timestamp) > windowMs) {
                        q.removeFirst()
                    }
                    if (q.isEmpty()) it.remove()
                }
                if (map.size > 500) map.clear()
            }
            pruneDequeMap(unmatchedBroadcastTokens, BROADCAST_DEDUPE_WINDOW_MS)
            pruneDequeMap(unmatchedNotificationTokens, BROADCAST_DEDUPE_WINDOW_MS)
            pruneDequeMap(pairedBroadcastCredits, BROADCAST_RETENTION_MS)
            if (recentBroadcastSignatures.size > BROADCAST_CACHE_PRUNE_THRESHOLD) {
                val sigIt = recentBroadcastSignatures.entries.iterator()
                while (sigIt.hasNext()) {
                    if (kotlin.math.abs(nowMs - sigIt.next().value.second) > BROADCAST_DEDUPE_WINDOW_MS) {
                        sigIt.remove()
                    }
                }
                if (recentBroadcastSignatures.size > 500) recentBroadcastSignatures.clear()
            }
        }

        fun onSmsBroadcastReceived(
            action: String,
            sender: String,
            body: String,
            sentAt: Long,
            timestamp: Long = System.currentTimeMillis(),
            subscriptionId: Int = -1,
        ) {
            val clean = body.stripInvisibleAndTrim()
            if (clean.isBlank()) return
            val token = CrossPathToken(timestamp, normalizeSenderTail(sender), subscriptionId)
            synchronized(forwardingClaimLock) {
                pruneCrossPathTokensLocked(timestamp)
                val sig = "${sender.trim()}\u0000$clean\u0000$sentAt\u0000$subscriptionId"
                val prevSig = recentBroadcastSignatures[sig]
                if (prevSig != null && prevSig.first != action &&
                    kotlin.math.abs(timestamp - prevSig.second) <= SAME_PDU_DUAL_ACTION_WINDOW_MS
                ) {
                    return
                }
                recentBroadcastSignatures[sig] = action to timestamp
                val notifQueue = unmatchedNotificationTokens[clean]
                val matchedNotif = removeFirstCompatible(notifQueue, token)
                if (matchedNotif != null) {
                    if (notifQueue != null && notifQueue.isEmpty()) unmatchedNotificationTokens.remove(clean)
                    pairedBroadcastCredits.getOrPut(clean) { java.util.ArrayDeque() }.addLast(token)
                } else {
                    unmatchedBroadcastTokens.getOrPut(clean) { java.util.ArrayDeque() }.addLast(token)
                }
            }
        }

        fun markHandledByBroadcast(body: String, timestamp: Long) {
            onSmsBroadcastReceived(
                action = "legacy",
                sender = "",
                body = body,
                sentAt = timestamp,
                timestamp = timestamp,
            )
        }

        fun wasRecentlyHandledByBroadcast(
            body: String,
            timestamp: Long,
            windowMs: Long = BROADCAST_DEDUPE_WINDOW_MS,
            sender: String = "",
            subscriptionId: Int = -1,
        ): Boolean {
            val clean = body.stripInvisibleAndTrim()
            if (clean.isBlank()) return false
            val probe = CrossPathToken(timestamp, normalizeSenderTail(sender), subscriptionId)
            synchronized(forwardingClaimLock) {
                pruneCrossPathTokensLocked(timestamp)
                val q = unmatchedBroadcastTokens[clean] ?: return false
                return q.any {
                    kotlin.math.abs(timestamp - it.timestamp) <= windowMs && compatibleCrossPathTokens(it, probe)
                }
            }
        }

        fun claimNotificationSmsForward(
            body: String,
            timestamp: Long,
            sender: String = "",
            subscriptionId: Int = -1,
        ): Boolean {
            val clean = body.stripInvisibleAndTrim()
            if (clean.isBlank()) return false
            val token = CrossPathToken(timestamp, normalizeSenderTail(sender), subscriptionId)
            synchronized(forwardingClaimLock) {
                pruneCrossPathTokensLocked(timestamp)
                val bcastQueue = unmatchedBroadcastTokens[clean]
                val matchedBcast = removeFirstCompatible(bcastQueue, token)
                if (matchedBcast != null) {
                    if (bcastQueue != null && bcastQueue.isEmpty()) unmatchedBroadcastTokens.remove(clean)
                    return false
                }
                unmatchedNotificationTokens.getOrPut(clean) { java.util.ArrayDeque() }.addLast(token)
                return true
            }
        }

        fun releaseNotificationSmsForward(
            body: String,
            sender: String = "",
            subscriptionId: Int = -1,
        ) {
            val clean = body.stripInvisibleAndTrim()
            if (clean.isBlank()) return
            val probe = CrossPathToken(0L, normalizeSenderTail(sender), subscriptionId)
            synchronized(forwardingClaimLock) {
                val notifQueue = unmatchedNotificationTokens[clean]
                if (removeLastCompatible(notifQueue, probe)) {
                    if (notifQueue != null && notifQueue.isEmpty()) unmatchedNotificationTokens.remove(clean)
                    return
                }
                val paired = pairedBroadcastCredits[clean]
                if (removeLastCompatible(paired, probe)) {
                    if (paired != null && paired.isEmpty()) pairedBroadcastCredits.remove(clean)
                }
            }
        }

        fun consumeNotificationForwardMatch(
            body: String,
            nowMs: Long = System.currentTimeMillis(),
            sender: String = "",
            subscriptionId: Int = -1,
        ): Boolean {
            val clean = body.stripInvisibleAndTrim()
            if (clean.isBlank()) return false
            val probe = CrossPathToken(nowMs, normalizeSenderTail(sender), subscriptionId)
            synchronized(forwardingClaimLock) {
                pruneCrossPathTokensLocked(nowMs)
                val paired = pairedBroadcastCredits[clean]
                if (removeFirstCompatible(paired, probe) != null) {
                    if (paired != null && paired.isEmpty()) pairedBroadcastCredits.remove(clean)
                    return true
                }
                val notifQueue = unmatchedNotificationTokens[clean]
                if (removeFirstCompatible(notifQueue, probe) != null) {
                    if (notifQueue != null && notifQueue.isEmpty()) unmatchedNotificationTokens.remove(clean)
                    val bcastQueue = unmatchedBroadcastTokens[clean]
                    if (removeFirstCompatible(bcastQueue, probe) != null) {
                        if (bcastQueue != null && bcastQueue.isEmpty()) unmatchedBroadcastTokens.remove(clean)
                    }
                    return true
                }
                return false
            }
        }

        private fun recordNotificationAlreadyForwarded(
            context: Context,
            workId: String,
            sender: String,
            body: String,
            receivedAt: Long,
            subscriptionId: Int,
            customDetail: String = "已由系统短信通知零延迟通道转发，跳过重复投递",
        ) {
            runCatching {
                ForwardingHistoryStore(context).registerSkipped(
                    workId = workId,
                    channel = "system",
                    sender = sender,
                    body = body,
                    receivedAt = receivedAt,
                    subscriptionId = subscriptionId,
                    detail = customDetail,
                )
                if (workId.startsWith("sms-") && workId.length > 4) {
                    org.fossify.messages.messaging.SmsForwardingProof(context).record(workId)
                }
            }
        }

        fun forwardFromNotificationFallback(
            context: Context,
            rawSender: String,
            body: String,
            receivedAt: Long,
            subscriptionId: Int,
            dedupeNowMs: Long = System.currentTimeMillis(),
            providerMessageId: Long = -1L,
            threadId: Long = 0L,
            allowedNotificationInstanceIds: Set<String>? = null,
        ): Boolean {
            val appContext = context.applicationContext
            val cleanBody = body.stripInvisibleAndTrim()
            val sender = rawSender.trim().ifBlank { "未知号码" }
            if (cleanBody.isBlank()) return false
            val multiConfig = MultiForwardConfig(appContext)
            val pushPlusEnabled = PushPlusConfig(appContext).enabled
            val rulesConfig = ForwardingRulesConfig(appContext)
            val hasEnabledInstances = runCatching {
                org.fossify.messages.forwarding.repository.ChannelRepository
                    .getInstance(appContext)
                    .getEnabledInstances()
                    .isNotEmpty()
            }.getOrDefault(false)
            if (!multiConfig.anyEnabled() && !pushPlusEnabled && !hasEnabledInstances) {
                return false
            }
            if (org.fossify.messages.forwarding.ForwardingPauseController.isPaused(appContext, dedupeNowMs)) {
                if (providerMessageId > 0L && providerMessageId < SYNTHETIC_MESSAGE_BASE) {
                    val pausedId = "sms-$providerMessageId"
                    runCatching {
                        ForwardingHistoryStore(appContext).registerSkipped(
                            workId = pausedId,
                            channel = "system",
                            sender = sender,
                            body = cleanBody,
                            receivedAt = receivedAt,
                            subscriptionId = subscriptionId,
                            detail = "自动转发处于临时暂停窗口，已跳过外发（本地已完整入库）",
                        )
                        org.fossify.messages.messaging.SmsForwardingProof(appContext).record(pausedId)
                    }
                }
                return false
            }
            if (!claimNotificationSmsForward(cleanBody, dedupeNowMs, sender = sender, subscriptionId = subscriptionId)) {
                Log.i(TAG, "Skip notification SMS fallback forward (already paired with broadcast)")
                return true
            }
            val uniqueId = if (providerMessageId > 0L && providerMessageId < SYNTHETIC_MESSAGE_BASE) {
                "sms-$providerMessageId"
            } else {
                "sms-notify-$receivedAt-${rawBodyDigest16(cleanBody)}-${notifyFallbackSeq.incrementAndGet()}"
            }
            val hasDigitSender = sender.any { it.isDigit() }
            if (isFilteredForReceive(appContext, sender, cleanBody)) {
                Log.i(TAG, "Notification fallback SMS from $sender matched user filter; skip forwarding")
                if (!hasDigitSender || providerMessageId <= 0L) {
                    // Notification title lacked a real phone number; release claim so broadcast/provider
                    // with the real sender address can evaluate whitelist/contact rules accurately.
                    releaseNotificationSmsForward(cleanBody, sender = sender, subscriptionId = subscriptionId)
                    return false
                }
                runCatching {
                    ForwardingHistoryStore(appContext).registerSkipped(
                        workId = uniqueId,
                        channel = "system",
                        sender = sender,
                        body = cleanBody,
                        receivedAt = receivedAt,
                        subscriptionId = subscriptionId,
                        detail = "用户规则拦截（含陌生人/黑名单/关键词），不予转发",
                    )
                    if (uniqueId.startsWith("sms-") && !uniqueId.startsWith("sms-notify-")) {
                        org.fossify.messages.messaging.SmsForwardingProof(appContext).record(uniqueId)
                    }
                }
                return true
            }
            val ruleDecision = evaluateCheapRules(appContext, sender, cleanBody, subscriptionId, receivedAt)
            val remoteCommandAllowed = !rulesConfig.affectsRemoteCommands() ||
                !rulesConfig.enabled ||
                rulesConfig.rules.none { it.enabled } ||
                ruleDecision?.matchedRules?.isNotEmpty() == true
            val smsCmdCfg = org.fossify.messages.remote.RemoteSmsCommandConfig(appContext)
            val looksLikeRemoteSmsCmd = smsCmdCfg.enabled &&
                org.fossify.messages.remote.RemoteSmsCommand.parse(cleanBody, smsCmdCfg.customPrefix) != null
            if (!hasDigitSender && looksLikeRemoteSmsCmd) {
                // Notification only has a contact display name; defer to broadcast so phone-number
                // whitelist authorization can succeed cleanly.
                releaseNotificationSmsForward(cleanBody, sender = sender, subscriptionId = subscriptionId)
                return false
            }
            val consumedAsRemoteCmd = runCatching {
                val cmdConsumed = if (hasDigitSender) {
                    RemoteSmsCommandProcessor.tryConsume(
                        context = appContext,
                        sender = sender,
                        body = cleanBody,
                        subscriptionId = subscriptionId,
                        messageTimestamp = receivedAt,
                        messageId = providerMessageId.takeIf { it > 0L } ?: -1L,
                        allowExecution = remoteCommandAllowed,
                    )
                } else {
                    false
                }
                cmdConsumed || looksLikeRemoteSmsCmd
            }.getOrDefault(false)
            if (consumedAsRemoteCmd) {
                runCatching {
                    ForwardingHistoryStore(appContext).registerSkipped(
                        workId = uniqueId,
                        channel = "system",
                        sender = sender,
                        body = cleanBody,
                        receivedAt = receivedAt,
                        subscriptionId = subscriptionId,
                        detail = "识别为远程发信指令，跳过外部渠道转发",
                    )
                    if (uniqueId.startsWith("sms-") && !uniqueId.startsWith("sms-notify-")) {
                        org.fossify.messages.messaging.SmsForwardingProof(appContext).record(uniqueId)
                    }
                }
                return true
            }
            if (rulesConfig.enabled && ruleDecision != null && ruleDecision.targets.isEmpty()) {
                val dispatchedStandaloneSmsDirect = enqueueStandaloneSmsDirectIfOutOfRuleScope(
                    context = appContext,
                    address = sender,
                    body = cleanBody,
                    receivedAt = receivedAt,
                    subscriptionId = subscriptionId,
                    uniqueId = uniqueId,
                    operationId = null,
                    threadId = threadId,
                    rulesConfig = rulesConfig,
                )
                Log.i(TAG, "Notification fallback SMS matched 0 rule targets: ${ruleDecision.reason}")
                if (!dispatchedStandaloneSmsDirect) {
                    // Notification may lack real phone number or SIM slot; release claim and omit
                    // SmsForwardingProof so broadcast/recovery with authoritative metadata can evaluate.
                    releaseNotificationSmsForward(cleanBody, sender = sender, subscriptionId = subscriptionId)
                    return false
                }
                if (uniqueId.startsWith("sms-") && !uniqueId.startsWith("sms-notify-")) {
                    runCatching { org.fossify.messages.messaging.SmsForwardingProof(appContext).record(uniqueId) }
                }
                return true
            }
            val enqueuedCount = enqueueForwardingFallback(
                context = appContext,
                address = sender,
                body = cleanBody,
                receivedAt = receivedAt,
                subscriptionId = subscriptionId,
                uniqueId = uniqueId,
                operationId = null,
                ruleDecision = ruleDecision,
                threadId = threadId,
                allowedInstanceIdsOverride = allowedNotificationInstanceIds,
            )
            if (enqueuedCount <= 0) {
                releaseNotificationSmsForward(cleanBody, sender = sender, subscriptionId = subscriptionId)
                return false
            }
            if (uniqueId.startsWith("sms-") && !uniqueId.startsWith("sms-notify-")) {
                runCatching { org.fossify.messages.messaging.SmsForwardingProof(appContext).record(uniqueId) }
            }
            return true
        }

        fun scheduleLocalFallbackSms(
            context: Context,
            rawSender: String,
            body: String,
            receivedAt: Long,
            subscriptionId: Int = -1,
            status: Int = Telephony.Sms.STATUS_NONE,
        ) {
            val appContext = context.applicationContext
            fallbackScheduler.schedule(
                {
                    runCatching {
                        ensureLocalFallbackSmsPersisted(
                            context = appContext,
                            rawSender = rawSender,
                            body = body,
                            receivedAt = receivedAt,
                            subscriptionId = subscriptionId,
                            status = status,
                        )
                    }.onFailure { error ->
                        Log.w(TAG, "scheduled local fallback failed: ${error.javaClass.simpleName}")
                    }
                },
                LOCAL_FALLBACK_DELAY_MS,
                java.util.concurrent.TimeUnit.MILLISECONDS,
            )
        }

        /**
         * Local fallback copy for SMS that the system provider refused or hid
         * (non-default role, OEM verification-code protection, system SMS notification).
         * Must run off the main thread.
         *
         * Dedupe order:
         * 1. Match sender, SIM and normalized body within a bounded time window.
         * 2. If provider has the real row, import that exact row (id, threadId, address, date) into Room.
         * 3. Otherwise (provider refused/hid it), resolve/synthesize threadId and messageId and insert into Room.
         */
        fun ensureLocalFallbackSmsPersisted(
            context: Context,
            rawSender: String,
            body: String,
            receivedAt: Long,
            subscriptionId: Int = -1,
            status: Int = Telephony.Sms.STATUS_NONE,
            structured: Boolean = false,
        ): LocalFallbackSmsResult? {
            check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                "local_fallback_on_main_thread"
            }
            val address = rawSender.trim()
            val cleanBody = body.stripInvisibleAndTrim()
            if (address.isBlank() || cleanBody.isBlank()) return null
            val appContext = context.applicationContext
            synchronized(localFallbackLock) {
                val matchedConv = findMatchingConversation(appContext, address)
                val effectiveAddress = if (
                    matchedConv != null &&
                    matchedConv.phoneNumber.isNotBlank() &&
                    address.any { !it.isDigit() && it != '+' && it != ' ' && it != '-' }
                ) {
                    matchedConv.phoneNumber
                } else {
                    address
                }
                val providerRow = findInboxMessageFromProvider(
                    appContext, cleanBody, receivedAt, effectiveAddress, subscriptionId, structured
                )
                if (providerRow != null) {
                    val resolvedAddress = providerRow.address.ifBlank { address }
                    val resolvedThreadId = providerRow.threadId.takeIf { it > 0L }
                        ?: resolveThreadId(appContext, resolvedAddress)
                    val resolvedSubId = if (
                        providerRow.subscriptionId !=
                        android.telephony.SubscriptionManager.INVALID_SUBSCRIPTION_ID
                    ) {
                        providerRow.subscriptionId
                    } else {
                        subscriptionId
                    }
                    val existing = appContext.messagesDB.getMessageWithKey(providerRow.id, false) != null
                    val outcome = localWriteOutcome(existing, {
                        appContext.messagesDB.getMessageWithKey(providerRow.id, false) != null
                    }) {
                        writeLocalMessageMinimal(
                            context = appContext,
                            address = resolvedAddress,
                            body = providerRow.body.ifBlank { body },
                            date = providerRow.dateMillis,
                            messageId = providerRow.id,
                            threadId = resolvedThreadId,
                            subscriptionId = resolvedSubId,
                            status = providerRow.status,
                        )
                    }
                    if (outcome == LocalWrite.FAILED) Log.w(TAG, "provider import write failed")
                    return LocalFallbackSmsResult(
                        write = outcome,
                        resolvedAddress = resolvedAddress,
                        providerMessageId = providerRow.id,
                        threadId = resolvedThreadId,
                        subscriptionId = resolvedSubId,
                    )
                }

                val threadId = matchedConv?.threadId?.takeIf { it > 0L }
                    ?: resolveThreadId(appContext, effectiveAddress)

                val fromSeconds = ((receivedAt - SYNTHETIC_DEDUPE_WINDOW_MS) / MILLIS_PER_SECOND).toInt()
                val toSeconds = ((receivedAt + SYNTHETIC_DEDUPE_WINDOW_MS) / MILLIS_PER_SECOND).toInt()
                val alreadyInRoom = !structured && runCatching {
                    appContext.messagesDB.getInboxSmsBetween(fromSeconds, toSeconds).any {
                        sameSmsSource(effectiveAddress, subscriptionId, it.senderPhoneNumber, it.subscriptionId) &&
                            it.body.stripInvisibleAndTrim() == cleanBody
                    }
                }.getOrDefault(false)
                if (alreadyInRoom) {
                    return LocalFallbackSmsResult(
                        write = LocalWrite.EXISTING,
                        resolvedAddress = effectiveAddress,
                        providerMessageId = -1L,
                        threadId = threadId,
                        subscriptionId = subscriptionId,
                    )
                }

                val messageId = SYNTHETIC_MESSAGE_BASE + (System.nanoTime() and SYNTHETIC_MESSAGE_MASK)
                val outcome = localWriteOutcome(false, {
                    appContext.messagesDB.getMessageWithKey(messageId, false) != null
                }) {
                    writeLocalMessageMinimal(
                        context = appContext,
                        address = effectiveAddress,
                        body = body,
                        date = receivedAt,
                        messageId = messageId,
                        threadId = threadId,
                        subscriptionId = subscriptionId,
                        status = status,
                    )
                }
                if (outcome == LocalWrite.FAILED) Log.w(TAG, "local fallback write failed")
                return LocalFallbackSmsResult(
                    write = outcome,
                    localMessageId = messageId,
                    resolvedAddress = effectiveAddress,
                    providerMessageId = -1L,
                    threadId = threadId,
                    subscriptionId = subscriptionId,
                )
            }
        }

        private fun findMatchingConversation(
            context: Context,
            address: String,
        ): org.fossify.messages.models.Conversation? {
            val trimmed = address.trim()
            val withPrefix = if (trimmed.startsWith("+86")) trimmed else "+86$trimmed"
            val withoutPrefix = if (trimmed.startsWith("+86")) trimmed.removePrefix("+86") else trimmed
            return runCatching {
                context.conversationsDB.findConversationBySenderOrTitle(
                    sender = trimmed,
                    withPrefix = withPrefix,
                    withoutPrefix = withoutPrefix
                )
            }.getOrNull()
        }

        fun resolveOrSynthesizeThreadId(context: Context, address: String): Long =
            resolveThreadId(context, address)

        private fun resolveThreadId(context: Context, address: String): Long {
            val trimmed = address.trim()
            val roomThreadId = findMatchingConversation(context, trimmed)?.threadId?.takeIf { it > 0L }
            if (roomThreadId != null) return roomThreadId

            val looksLikePhone = trimmed.any { it.isDigit() } &&
                trimmed.all { it.isDigit() || it == '+' || it == ' ' || it == '-' || it == '(' || it == ')' }
            if (looksLikePhone) {
                val systemThreadId = runCatching { context.getThreadId(trimmed) }.getOrNull()?.takeIf { it > 0L }
                if (systemThreadId != null) return systemThreadId
            }

            return SYNTHETIC_THREAD_BASE + (trimmed.hashCode().toLong() and SYNTHETIC_THREAD_MASK)
        }

        private data class ProviderSmsRow(
            val id: Long,
            val threadId: Long,
            val address: String,
            val body: String,
            val dateMillis: Long,
            val subscriptionId: Int,
            val status: Int,
        )

        private fun findInboxMessageFromProvider(
            context: Context,
            cleanBody: String,
            receivedAt: Long,
            sender: String,
            subscriptionId: Int,
            structured: Boolean,
        ): ProviderSmsRow? {
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_SMS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) return null
            return runCatching {
                val projection = arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.SUBSCRIPTION_ID,
                    Telephony.Sms.STATUS,
                )
                val minMs = receivedAt - FALLBACK_DEDUPE_WINDOW_MS
                val maxMs = receivedAt + FALLBACK_DEDUPE_WINDOW_MS
                val minSec = minMs / MILLIS_PER_SECOND
                val maxSec = maxMs / MILLIS_PER_SECOND
                context.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    projection,
                    "${Telephony.Sms.TYPE}=? AND (" +
                        "(${Telephony.Sms.DATE} BETWEEN ? AND ?) OR " +
                        "(${Telephony.Sms.DATE} BETWEEN ? AND ?))",
                    arrayOf(
                        Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                        minMs.toString(),
                        maxMs.toString(),
                        minSec.toString(),
                        maxSec.toString(),
                    ),
                    "${Telephony.Sms.DATE} DESC",
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndex(Telephony.Sms._ID)
                    val threadCol = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                    val addrCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                    val bodyCol = cursor.getColumnIndex(Telephony.Sms.BODY)
                    val dateCol = cursor.getColumnIndex(Telephony.Sms.DATE)
                    val subCol = cursor.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)
                    val statusCol = cursor.getColumnIndex(Telephony.Sms.STATUS)
                    val matches = mutableListOf<ProviderSmsRow>()

                    while (cursor.moveToNext()) {
                        val body = if (bodyCol >= 0) cursor.getString(bodyCol).orEmpty() else ""
                        if (body.stripInvisibleAndTrim() == cleanBody) {
                            val id = if (idCol >= 0) cursor.getLong(idCol) else 0L
                            val threadId = if (threadCol >= 0) cursor.getLong(threadCol) else 0L
                            val address = if (addrCol >= 0) cursor.getString(addrCol).orEmpty() else ""
                            val date = if (dateCol >= 0) cursor.getLong(dateCol) else receivedAt
                            val dateMillis = if (date in 1..9999999999L) date * 1000L else date
                            val defaultSubId = android.telephony.SubscriptionManager.INVALID_SUBSCRIPTION_ID
                            val subId = if (subCol >= 0 && !cursor.isNull(subCol)) cursor.getInt(subCol) else defaultSubId
                            val status = if (statusCol >= 0) cursor.getInt(statusCol) else Telephony.Sms.STATUS_NONE
                            val row = ProviderSmsRow(
                                id = id,
                                threadId = threadId,
                                address = address,
                                body = body,
                                dateMillis = dateMillis,
                                subscriptionId = subId,
                                status = status,
                            )
                            if (id > 0 && sameSmsSource(sender, subscriptionId, address, subId) &&
                                (!structured || dateMillis == receivedAt)) matches += row
                        }
                    }
                    matches.uniqueNearest(receivedAt) { it.dateMillis }?.takeIf {
                        // A previously imported row outside the broadcast window may be an older repeat.
                        kotlin.math.abs(it.dateMillis - receivedAt) <= BROADCAST_DEDUPE_WINDOW_MS ||
                            context.messagesDB.getMessageWithKey(it.id, false) == null
                    }
                }
            }.getOrNull()
        }

        private val localFallbackLock = Any()
        private const val MILLIS_PER_SECOND = 1000L
        private const val BROADCAST_CACHE_PRUNE_THRESHOLD = 200
        private const val BROADCAST_RETENTION_MS = 60_000L
        private const val BROADCAST_DEDUPE_WINDOW_MS = 8_000L
        private const val SAME_PDU_DUAL_ACTION_WINDOW_MS = 2_500L
        private const val LOCAL_FALLBACK_DELAY_MS = 2_500L
        private const val FALLBACK_DEDUPE_WINDOW_MS = 120_000L
        private const val SYNTHETIC_DEDUPE_WINDOW_MS = 20_000L
        const val SYNTHETIC_THREAD_BASE = 9_000_000_000_000L
        private const val SYNTHETIC_THREAD_MASK = 0x3FFFFFFFL
        const val SYNTHETIC_MESSAGE_BASE = 8_000_000_000_000L
        private const val SYNTHETIC_MESSAGE_MASK = 0xFFFFFFFFFFL
    }
}
