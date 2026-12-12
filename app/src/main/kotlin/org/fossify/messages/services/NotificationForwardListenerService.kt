package org.fossify.messages.services

import org.fossify.messages.extensions.messagesDB
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import org.fossify.messages.forwarding.MultiChannelForwardWorker
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.NotificationForwardConfig
import org.fossify.messages.forwarding.repository.ChannelRepository
import org.fossify.messages.helpers.extractNotificationText
import org.fossify.messages.helpers.stripInvisibleAndTrim
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 纯旁路通知栏消息监听服务。
 *
 * 核心机制：
 * 1. 严格过滤自身发出的通知，杜绝死循环；
 * 2. 过滤常驻/媒体/下载类通知；
 * 3. 严格遵循用户勾选的应用白名单；
 * 4. 5 秒内内容指纹防抖，避免微信等即时通讯软件连续刷新通知触发轰炸；
 * 5. 异步投递给 MultiChannelForwardWorker，不阻塞系统通知总线。
 */
class NotificationForwardListenerService : NotificationListenerService() {

    private fun receiptExpiry(value: Any?): Long = when (value) {
        is Long -> value
        is String -> value.substringBefore(':').toLongOrNull() ?: 0L
        else -> 0L
    }

    private fun acceptSms(config: NotificationForwardConfig, source: String) =
        config.enabled && (config.saveSystemSms || config.forwardSystemSms) &&
            source in config.targetPackageNames && !(config.skipSystemSmsWhenDefault &&
            org.fossify.messages.helpers.DeviceCompatHelper.isDefaultSmsApp(applicationContext))

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        sbn ?: return

        val packageName = sbn.packageName.orEmpty()
        // 1. 严格防御：杜绝自身通知循环转发
        if (packageName.isBlank() || packageName == this.packageName) return

        val notification = sbn.notification ?: return

        // 2. 过滤常驻与系统后台无意义通知（如音乐播放控制、下载进度、前台常驻服务、通知组汇总摘要）
        val isSystemSmsPackage = NotificationForwardConfig.isSystemSmsPackage(applicationContext, packageName)
        val config = NotificationForwardConfig(applicationContext)
        if (!config.enabled) return
        if (isSystemSmsPackage) {
            if (!acceptSms(config, packageName)) return
            SmsNotificationStats.POSTED.record()
        } else if (packageName !in config.targetPackageNames && config.getRouteForPackage(packageName) == null) return
        val flags = notification.flags
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
            if (isSystemSmsPackage) SmsNotificationStats.SUMMARY.record()
            return
        }
        val isOngoing = (flags and (
            Notification.FLAG_ONGOING_EVENT or
                Notification.FLAG_FOREGROUND_SERVICE or
                Notification.FLAG_NO_CLEAR
            )) != 0
        val isNonMessageCategory = notification.category in NON_MESSAGE_CATEGORIES

        // 3. 系统短信的结构化通知按消息处理，其他应用沿用单条提取。
        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString().orEmpty().stripInvisibleAndTrim()
        val now = System.currentTimeMillis()


        if (isSystemSmsPackage && (isOngoing || isNonMessageCategory)) {
            return
        }

        val resolvedSubId = if (isSystemSmsPackage) {
            org.fossify.messages.messaging.ReceivingSubscriptionReader.resolveFromBundle(
                applicationContext,
                extras
            )
        } else {
            android.telephony.SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }

        val style = if (isSystemSmsPackage) androidx.core.app.NotificationCompat.MessagingStyle
            .extractMessagingStyleFromNotification(notification) else null
        if (style != null && style.messages.isNotEmpty()) {
            val self = style.user
            val items = style.messages.map { message ->
                val person = message.person
                val name = person?.name?.toString().orEmpty().stripInvisibleAndTrim()
                val outgoing = when {
                    person == null -> true
                    self.key != null && person.key != null -> self.key == person.key
                    self.uri != null && person.uri != null -> self.uri == person.uri
                    else -> name.isNotBlank() && name == self.name?.toString()?.stripInvisibleAndTrim()
                }
                val phone = person?.uri?.takeIf { it.startsWith("tel:", true) }?.drop(4)?.trim()
                val sender = phone.orEmpty().ifBlank { name }.takeUnless { it in GENERIC_SMS_TITLES }.orEmpty()
                SmsNotice(sender, message.text?.toString().orEmpty().stripInvisibleAndTrim(), message.timestamp, outgoing)
            }
            val batch = freshSmsBatch(items, sbn.postTime, now, STALE_SMS_NOTIFICATION_MAX_AGE_MS)
            if (batch.isEmpty() && items.all { it.body.isBlank() }) SmsNotificationStats.EMPTY.record()
            if (batch.size < items.size) SmsNotificationStats.FILTERED_BATCH.record()
            batch.forEach {
                handleMessage(sbn, config, title, it.body, it.sender, true, isOngoing, resolvedSubId, now, it.timestamp)
            }
            return
        }
        handleMessage(sbn, config, title, extractCleanText(notification, extras),
            extractNotificationSender(notification, title), isSystemSmsPackage, isOngoing, resolvedSubId, now)
    }

    private fun handleMessage(
        sbn: StatusBarNotification, config: NotificationForwardConfig, title: String, text: String,
        extractedSender: String, isSystemSmsPackage: Boolean, isOngoing: Boolean, resolvedSubId: Int,
        now: Long, timestamp: Long? = null,
    ) {
        val packageName = sbn.packageName.orEmpty()
        val notification = sbn.notification
        // 通知必须具备有效正文内容，防止系统“信息”或即时通讯软件发出的无正文摘要/占位通知触发空消息或单个空格转发
        if (text.isBlank()) {
            if (isSystemSmsPackage) SmsNotificationStats.EMPTY.record()
            return
        }

        if (isSystemSmsPackage && extractedSender.isBlank() && isSystemSmsStatusText(text)) {
            return
        }

        // 内容指纹防抖（5 秒内相同包名、标题和内容的通知只处理一次，且被抑制刷新不续期窗口）
        val window = if (timestamp == null) DEDUPLICATE_WINDOW_MS else STALE_SMS_NOTIFICATION_MAX_AGE_MS
        val deduplicateKey = IncomingSmsService.rawBodyDigest16("$resolvedSubId|$timestamp|$packageName|${extractedSender.ifBlank { title }}|$text")
        if (!(isSystemSmsPackage && timestamp != null) && !recentDeduplicationMap.claim(deduplicateKey, now, window)) {
            if (isSystemSmsPackage) SmsNotificationStats.DUPLICATE.record()
            return
        }
        if (isSystemSmsPackage) {
            val senderCandidate = extractedSender
                .ifBlank { org.fossify.messages.helpers.YellowPageHelper.extractSignature(text).orEmpty() }
                .ifBlank { title.ifBlank { getApplicationLabel(packageName) } }
            val appContext = applicationContext
            val postTime = sbn.postTime.takeIf { it > 0L } ?: now
            val eventTime = maxOf(postTime, notification.`when`)
            val isStaleStatusBarReplay = eventTime > 0L && now - eventTime > STALE_SMS_NOTIFICATION_MAX_AGE_MS
            fallbackExecutor.execute {
                if (!acceptSms(config, packageName)) return@execute
                // The single-thread executor serializes refreshes, including after a process restart.
                val completed = if (timestamp != null) {
                    appContext.getSharedPreferences("sms_notice_receipts", android.content.Context.MODE_PRIVATE)
                } else null
                val expiresAt = completed?.getLong(deduplicateKey, 0L) ?: 0L
                if (expiresAt > now) {
                    SmsNotificationStats.DUPLICATE.record()
                    return@execute
                }
                val savedKey = "saved:$deduplicateKey"
                val forwardedKey = "forwarded:$deduplicateKey"
                val savedReceipt = completed?.all?.get(savedKey)
                val savedUntil = receiptExpiry(savedReceipt)
                val save = config.saveSystemSms && savedUntil <= now
                val localResult = if (!save) null else runCatching {
                    IncomingSmsService.ensureLocalFallbackSmsPersisted(
                        context = appContext,
                        rawSender = senderCandidate,
                        body = text,
                        receivedAt = timestamp ?: (if (isStaleStatusBarReplay) postTime else now),
                        subscriptionId = resolvedSubId,
                        structured = timestamp != null
                    )
                }.onFailure { Log.w(TAG, "notification local fallback failed: ${it.javaClass.simpleName}") }
                    .getOrNull()

                if (save) when (localResult?.write) {
                    LocalWrite.INSERTED -> SmsNotificationStats.INSERTED
                    LocalWrite.EXISTING -> SmsNotificationStats.EXISTING
                    else -> SmsNotificationStats.WRITE_FAILED
                }.record()
                val shouldForward = !isStaleStatusBarReplay && config.forwardSystemSms && acceptSms(config, packageName)
                var handled = false
                if (shouldForward && (completed?.getLong(forwardedKey, 0L) ?: 0L) <= now) {
                    SmsNotificationStats.FORWARD_CHECK.record()
                    handled = runCatching {
                        val savedId = (savedReceipt as? String)?.substringAfter(':')?.toLongOrNull()
                        val stored = if (localResult == null && savedUntil > now && savedId != null)
                            appContext.messagesDB.getMessageWithKey(savedId, false) else null
                        if (savedId != null && savedUntil > now && localResult == null && stored == null) {
                            // The draft row may have been reconciled or removed. Avoid routing with a guessed identity.
                            return@runCatching false
                        }
                        IncomingSmsService.forwardFromNotificationFallback(
                            context = appContext,
                            rawSender = (localResult?.resolvedAddress ?: stored?.senderPhoneNumber).orEmpty().ifBlank { senderCandidate },
                            body = text,
                            receivedAt = timestamp ?: now,
                            subscriptionId = (localResult?.subscriptionId ?: stored?.subscriptionId)?.takeIf { it >= 0 } ?: resolvedSubId,
                            dedupeNowMs = now,
                            providerMessageId = localResult?.providerMessageId ?: stored?.id?.takeIf { it in 1L until IncomingSmsService.SYNTHETIC_MESSAGE_BASE } ?: -1L,
                            threadId = localResult?.threadId ?: stored?.threadId ?: 0L,
                        )
                    }.onFailure { Log.w(TAG, "notification sms forward fallback failed: ${it.javaClass.simpleName}") }.getOrDefault(false)
                }
                if (completed != null && (handled || localResult?.write == LocalWrite.INSERTED ||
                        localResult?.write == LocalWrite.EXISTING)) {
                    val edit = completed.edit()
                    val entries = completed.all
                    if (entries.size >= 512) {
                        entries.entries.sortedBy { receiptExpiry(it.value) }.take(entries.size - 480)
                            .forEach { edit.remove(it.key) }
                    }
                    if (handled) edit.putLong(forwardedKey, now + window)
                    if (localResult?.write in setOf(LocalWrite.INSERTED, LocalWrite.EXISTING)) {
                        edit.putString(savedKey, "${now + window}:${localResult?.localMessageId}")
                    }
                    edit.apply()
                }
            }
            return
        }

        // 5. 检查外部通道通知转发开关（向飞书、钉钉、Webhook 等分发第三方应用通知）
        if (!config.enabled) return
        if (org.fossify.messages.forwarding.ForwardingPauseController.isPaused(applicationContext, now)) return
        if (config.ignoreOngoing && isOngoing) return

        // 6. 检查包名白名单与按应用独立路由规则
        val appRoute = config.getRouteForPackage(packageName)
        val targetPackages = config.targetPackageNames
        if (packageName !in targetPackages && appRoute == null) return

        if (appRoute != null && appRoute.includeKeyword.isNotBlank()) {
            val keywords = appRoute.includeKeyword.split(',', '，', ';', '；', '\n')
                .map(String::trim)
                .filter(String::isNotBlank)
            val combined = "$title\n$text"
            if (keywords.isNotEmpty() && keywords.none { combined.contains(it, ignoreCase = true) }) {
                return
            }
        }

        val multiConfig = MultiForwardConfig(applicationContext)
        val appName = getApplicationLabel(packageName)
        val rawEffectiveTitle = extractedSender.ifBlank { title }
        val effectiveTitle = if (multiConfig.enablePrivacyMask) {
            org.fossify.messages.forwarding.PrivacyDataMasker.mask(
                content = rawEffectiveTitle,
                maskVerificationCode = false,
            )
        } else {
            rawEffectiveTitle
        }
        val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(now))
        val rawForwardBody = renderNotificationTemplate(
            template = config.customTemplate,
            appName = appName,
            title = effectiveTitle,
            content = text,
            packageName = packageName,
            time = timeStr
        ).stripInvisibleAndTrim()
        if (rawForwardBody.isBlank()) return
        val extractedCode = if (multiConfig.enablePrivacyMask && multiConfig.maskVerificationCode) {
            org.fossify.messages.autofill.VerificationCodeExtractor.extractCode(text)
        } else {
            null
        }
        val forwardBody = if (multiConfig.enablePrivacyMask) {
            org.fossify.messages.forwarding.PrivacyDataMasker.mask(
                content = rawForwardBody,
                maskVerificationCode = multiConfig.maskVerificationCode,
                verificationCode = extractedCode,
            )
        } else {
            rawForwardBody
        }
        val maskedSenderName = if (multiConfig.enablePrivacyMask) {
            org.fossify.messages.forwarding.PrivacyDataMasker.mask(
                content = appName,
                maskVerificationCode = false,
            )
        } else {
            appName
        }

        // 7. 靶向分发至已启用的各通道实例（优先按 App 专属路由分流）
        dispatchToChannels(
            config = config,
            senderName = maskedSenderName,
            body = forwardBody,
            receivedAt = now,
            notificationId = sbn.id,
            subscriptionId = resolvedSubId,
            overrideInstanceIds = appRoute?.channelInstanceIds?.takeIf { it.isNotEmpty() }
        )
    }

    @Suppress("DEPRECATION")
    private fun extractCleanText(notification: Notification, extras: android.os.Bundle): String {
        val messagingStyle = androidx.core.app.NotificationCompat.MessagingStyle
            .extractMessagingStyleFromNotification(notification)
        if (messagingStyle != null && messagingStyle.messages.isNotEmpty()) {
            val userKey = messagingStyle.user.key
            val userName = messagingStyle.user.name?.toString()?.stripInvisibleAndTrim()
            fun isSelf(msg: androidx.core.app.NotificationCompat.MessagingStyle.Message): Boolean {
                val p = msg.person ?: return false
                return (userKey != null && p.key == userKey) ||
                    (!userName.isNullOrBlank() && p.name?.toString()?.stripInvisibleAndTrim() == userName)
            }
            val lastMessage = messagingStyle.messages.last()
            if (messagingStyle.messages.size > 1 && isSelf(lastMessage) && messagingStyle.messages.any { !isSelf(it) }) {
                // Inline quick-reply appended the user's own outgoing reply to the notification;
                // never re-forward the older incoming message or self-reply text.
                return ""
            }
            val latestIncoming = messagingStyle.messages.lastOrNull { msg ->
                msg.person != null && !isSelf(msg)
            } ?: messagingStyle.messages.lastOrNull()
            val latestMsg = latestIncoming?.text?.toString().orEmpty().stripInvisibleAndTrim()
            if (latestMsg.isNotBlank()) return latestMsg
        }
        return extractNotificationText(
            bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
            text = extras.getCharSequence(Notification.EXTRA_TEXT),
            subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT),
            lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.toList().orEmpty(),
            messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.mapNotNull {
                (it as? android.os.Bundle)?.getCharSequence("text")
            }.orEmpty()
        )
    }

    private fun extractNotificationSender(notification: Notification, title: String): String {
        val messagingStyle = androidx.core.app.NotificationCompat.MessagingStyle
            .extractMessagingStyleFromNotification(notification)
        if (messagingStyle != null) {
            for (message in messagingStyle.messages.reversed()) {
                val person = message.person
                val uri = person?.uri.orEmpty()
                if (uri.startsWith("tel:", ignoreCase = true)) {
                    val tel = uri.substring(4).trim()
                    if (tel.isNotBlank()) return tel
                }
                val personName = person?.name?.toString().orEmpty().stripInvisibleAndTrim()
                if (personName.isNotBlank() && personName !in GENERIC_SMS_TITLES) {
                    return personName
                }
            }
            val convTitle = messagingStyle.conversationTitle?.toString().orEmpty().stripInvisibleAndTrim()
            if (convTitle.isNotBlank() && convTitle !in GENERIC_SMS_TITLES) {
                return convTitle
            }
        }
        val cleanTitle = title.stripInvisibleAndTrim()
        if (cleanTitle.isNotBlank() && cleanTitle !in GENERIC_SMS_TITLES) {
            return cleanTitle
        }
        return ""
    }

    private fun dispatchToChannels(
        config: NotificationForwardConfig,
        senderName: String,
        body: String,
        receivedAt: Long,
        notificationId: Int,
        subscriptionId: Int = android.telephony.SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        overrideInstanceIds: Set<String>? = null,
    ) {
        val channelRepo = ChannelRepository.getInstance(applicationContext)
        val allEnabledInstances = channelRepo.getEnabledInstances().filterNot { it.id.startsWith("catalog:") }

        val targetInstances = when {
            !overrideInstanceIds.isNullOrEmpty() -> allEnabledInstances.filter { it.id in overrideInstanceIds }
            config.hasChannelSelection -> {
                val selectedIds = config.channelInstanceIds
                allEnabledInstances.filter { it.id in selectedIds }
            }
            else -> {
                // Never implicitly broadcast third-party app notifications over paid carrier SMS!
                allEnabledInstances.filter {
                    it.channelType != org.fossify.messages.forwarding.ForwardingChannels.SMS_DIRECT
                }
            }
        }

        val multiConfig = MultiForwardConfig(applicationContext)
        val legacyChannels = if (overrideInstanceIds.isNullOrEmpty() && !config.hasChannelSelection) {
            val instanceTypes = allEnabledInstances.map { it.channelType }.toSet()
            multiConfig.enabledChannelIds().filterNot {
                it in instanceTypes || it == org.fossify.messages.forwarding.ForwardingChannels.SMS_DIRECT
            }
        } else {
            emptyList()
        }

        if (targetInstances.isEmpty() && legacyChannels.isEmpty()) {
            Log.d(TAG, "Notification forward skipped: No enabled channel found.")
            return
        }

        val uniqueBase = "notify-${System.currentTimeMillis()}-$notificationId-${notifySeq.incrementAndGet()}"

        targetInstances.forEach { instance ->
            MultiChannelForwardWorker.enqueueSingle(
                context = applicationContext,
                sender = senderName,
                body = body,
                receivedAt = receivedAt,
                subscriptionId = subscriptionId,
                uniqueId = "$uniqueBase-${instance.id}",
                targetChannel = instance.channelType,
                targetInstanceId = instance.id,
                allowedChannels = setOf(instance.id),
                isTest = false,
                bodyAlreadyRendered = true
            )
        }

        legacyChannels.forEach { channel ->
            MultiChannelForwardWorker.enqueueSingle(
                context = applicationContext,
                sender = senderName,
                body = body,
                receivedAt = receivedAt,
                subscriptionId = subscriptionId,
                uniqueId = "$uniqueBase-legacy-$channel",
                targetChannel = channel,
                allowedChannels = setOf(channel),
                isTest = false,
                bodyAlreadyRendered = true
            )
        }
    }

    private fun getApplicationLabel(packageName: String): String {
        appNameCache[packageName]?.let { return it }
        val label = runCatching {
            val pm = packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        }.getOrDefault(packageName)
        if (appNameCache.size > 200) {
            appNameCache.clear()
        }
        appNameCache[packageName] = label
        return label
    }

    companion object {
        private const val TAG = "NotifyForwardService"
        private const val DEDUPLICATE_WINDOW_MS = 5_000L
        private const val STALE_SMS_NOTIFICATION_MAX_AGE_MS = 5 * 60_000L
        private val GENERIC_SMS_TITLES = setOf(
            "信息", "短信", "通知类短信", "服务与验证码", "验证码",
            "新信息", "新短信", "通知", "Messages", "Messaging", "SMS", "MMS"
        )
        private val NON_MESSAGE_CATEGORIES = setOf(
            Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_STATUS,
            Notification.CATEGORY_SYSTEM,
            Notification.CATEGORY_ERROR,
            Notification.CATEGORY_TRANSPORT
        )
        private val SYSTEM_SMS_STATUS_PATTERNS = listOf(
            "正在发送", "正在备份", "正在恢复", "正在同步",
            "发送失败", "未能发送", "无法发送", "SIM卡已满",
            "短信存储已满", "默认短信应用"
        )

        private fun isSystemSmsStatusText(text: String): Boolean {
            if (text.contains("【") || text.contains("】") || text.contains("验证码")) return false
            return SYSTEM_SMS_STATUS_PATTERNS.any { text.contains(it) }
        }
        private val recentDeduplicationMap = NoticeWindow()
        private val appNameCache = ConcurrentHashMap<String, String>()
        private val notifySeq = java.util.concurrent.atomic.AtomicLong(0L)
        private val fallbackExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sms-notify-fallback").apply {
                isDaemon = true
                setUncaughtExceptionHandler { thread, throwable ->
                    Log.e(TAG, "Uncaught exception on thread ${thread.name}", throwable)
                }
            }
        }

        fun wasRecentlyHandledBySmsBroadcast(body: String, now: Long): Boolean {
            return IncomingSmsService.wasRecentlyHandledByBroadcast(body, now)
        }

        /**
         * 检测是否已经获得系统“通知使用权”授权
         */
        fun isNotificationAccessGranted(context: Context): Boolean {
            val fromManager = runCatching {
                NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            }.getOrDefault(false)
            if (fromManager) return true

            val enabledListeners = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val myComponent = ComponentName(context, NotificationForwardListenerService::class.java).flattenToString()
            return enabledListeners.contains(myComponent) || enabledListeners.contains(context.packageName)
        }

        fun isPermissionGranted(context: Context): Boolean = isNotificationAccessGranted(context)

        /**
         * 引导用户前往系统设置授予通知监听权限
         */
        fun requestNotificationAccess(context: Context) {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        }

        fun requestPermission(context: Context) = requestNotificationAccess(context)

        /**
         * 针对定制系统在后台偶尔掉线时的无感自愈重连
         */
        fun rebindService(context: Context) {
            runCatching {
                if (isNotificationAccessGranted(context)) {
                    val component = ComponentName(context, NotificationForwardListenerService::class.java)
                    val pm = context.packageManager
                    pm.setComponentEnabledSetting(
                        component,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                    pm.setComponentEnabledSetting(
                        component,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
        }

        /**
         * 解析并渲染通知自定义消息模板
         */
        fun renderNotificationTemplate(
            template: String,
            appName: String,
            title: String,
            content: String,
            packageName: String,
            time: String
        ): String {
            val placeholderRegex = Regex("(?i)(\\{\\{|\\[|\\{)(app_name|title|content|msg|package|time)(\\}\\}|\\]|\\})")
            return placeholderRegex.replace(template) { match ->
                when (match.groupValues[2].lowercase()) {
                    "app_name" -> appName
                    "title" -> title
                    "content", "msg" -> content
                    "package" -> packageName
                    "time" -> time
                    else -> match.value
                }
            }
        }

        /**
         * 发送一条模拟的通知转发测试消息
         */
        fun testForward(context: Context) {
            val appContext = context.applicationContext
            val config = NotificationForwardConfig(appContext)
            val now = System.currentTimeMillis()
            val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(now))
            val dummySender = "微信"
            val dummyBody = renderNotificationTemplate(
                template = config.customTemplate,
                appName = dummySender,
                title = "测试好友/群聊",
                content = "这是一条来自短信转发器的模拟通知转发测试消息，用于验证通道配置与连通性。",
                packageName = "com.tencent.mm",
                time = timeStr
            )

            val channelRepo = ChannelRepository.getInstance(appContext)
            val allEnabledInstances = channelRepo.getEnabledInstances().filterNot { it.id.startsWith("catalog:") }

            val targetInstances = if (config.hasChannelSelection) {
                val selectedIds = config.channelInstanceIds
                allEnabledInstances.filter { it.id in selectedIds }
            } else {
                allEnabledInstances.filter {
                    it.channelType != org.fossify.messages.forwarding.ForwardingChannels.SMS_DIRECT
                }
            }

            val multiConfig = MultiForwardConfig(appContext)
            val legacyChannels = if (!config.hasChannelSelection) {
                val instanceTypes = allEnabledInstances.map { it.channelType }.toSet()
                multiConfig.enabledChannelIds().filterNot {
                    it in instanceTypes || it == org.fossify.messages.forwarding.ForwardingChannels.SMS_DIRECT
                }
            } else {
                emptyList()
            }

            val uniqueBase = "test-notify-$now"
            targetInstances.forEach { instance ->
                MultiChannelForwardWorker.enqueueSingle(
                    context = appContext,
                    sender = dummySender,
                    body = dummyBody,
                    receivedAt = now,
                    subscriptionId = -1,
                    uniqueId = "$uniqueBase-${instance.id}",
                    targetChannel = instance.channelType,
                    targetInstanceId = instance.id,
                    allowedChannels = setOf(instance.id),
                    isTest = true,
                    bodyAlreadyRendered = true
                )
            }

            legacyChannels.forEach { channel ->
                MultiChannelForwardWorker.enqueueSingle(
                    context = appContext,
                    sender = dummySender,
                    body = dummyBody,
                    receivedAt = now,
                    subscriptionId = -1,
                    uniqueId = "$uniqueBase-legacy-$channel",
                    targetChannel = channel,
                    allowedChannels = setOf(channel),
                    isTest = true,
                    bodyAlreadyRendered = true
                )
            }
        }
    }
}
