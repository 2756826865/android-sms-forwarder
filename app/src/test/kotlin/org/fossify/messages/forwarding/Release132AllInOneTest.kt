package org.fossify.messages.forwarding

import android.content.SharedPreferences
import org.fossify.messages.autoreply.AutoReplyHistoryStore
import org.fossify.messages.helpers.BackupPreferences
import org.fossify.messages.helpers.ConfigBackupCrypto
import org.fossify.messages.helpers.ExpiredOtpCleaner
import org.fossify.messages.helpers.HardwareAlertManager
import org.fossify.messages.messaging.KeepNumberRule
import org.fossify.messages.messaging.KeepNumberScheduler
import org.fossify.messages.remote.LocalHttpApiServer
import org.fossify.messages.remote.RemoteQueryAction
import org.fossify.messages.remote.RemoteQueryExecutor
import org.fossify.messages.rule.model.IncomingMessageContext
import org.fossify.messages.rule.template.TemplateRenderer
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class Release132AllInOneTest {

    private fun newMemoryPrefs(): SharedPreferences {
        val store = LinkedHashMap<String, Any?>()
        lateinit var prefsProxy: SharedPreferences
        val editorProxy = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "putString" -> { store[args[0] as String] = args[1] as String?; proxy }
                "putInt" -> { store[args[0] as String] = args[1] as Int; proxy }
                "putLong" -> { store[args[0] as String] = args[1] as Long; proxy }
                "putBoolean" -> { store[args[0] as String] = args[1] as Boolean; proxy }
                "putFloat" -> { store[args[0] as String] = args[1] as Float; proxy }
                "putStringSet" -> {
                    @Suppress("UNCHECKED_CAST")
                    store[args[0] as String] = (args[1] as Set<String>?)?.toSet()
                    proxy
                }
                "remove" -> { store.remove(args[0] as String); proxy }
                "clear" -> { store.clear(); proxy }
                "commit" -> true
                "apply" -> Unit
                else -> null
            }
        } as SharedPreferences.Editor

        prefsProxy = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getAll" -> HashMap(store)
                "getString" -> (store[args[0] as String] as? String) ?: (args[1] as? String)
                "getInt" -> (store[args[0] as String] as? Int) ?: (args[1] as Int)
                "getLong" -> (store[args[0] as String] as? Long) ?: (args[1] as Long)
                "getBoolean" -> (store[args[0] as String] as? Boolean) ?: (args[1] as Boolean)
                "getFloat" -> (store[args[0] as String] as? Float) ?: (args[1] as Float)
                "getStringSet" -> {
                    @Suppress("UNCHECKED_CAST")
                    (store[args[0] as String] as? Set<String>) ?: (args[1] as? Set<String>)
                }
                "contains" -> store.containsKey(args[0] as String)
                "edit" -> editorProxy
                "registerOnSharedPreferenceChangeListener", "unregisterOnSharedPreferenceChangeListener" -> Unit
                else -> null
            }
        } as SharedPreferences
        return prefsProxy
    }

    @Test
    fun configBackupCryptoAesGcmRoundTripAndTamperRejection() {
        val plain = """{"backupSchemaVersion":3,"forwardingChannels":{"dingTalkWebhook":"https://oapi.dingtalk.com/robot/send?access_token=secret123"}}"""
        assertFalse(ConfigBackupCrypto.isEncryptedBackup(plain))

        val encrypted = ConfigBackupCrypto.encrypt(plain, "MyStrongPass#2026")
        assertTrue(ConfigBackupCrypto.isEncryptedBackup(encrypted))
        assertFalse("Ciphertext envelope must never leak plaintext webhook token", encrypted.contains("secret123"))

        val decrypted = ConfigBackupCrypto.decrypt(encrypted, "MyStrongPass#2026")
        assertEquals(plain, decrypted)

        val wrongPassFailed = runCatching { ConfigBackupCrypto.decrypt(encrypted, "WrongPass123") }.isFailure
        assertTrue("Wrong password must fail GCM authentication", wrongPassFailed)
    }

    @Test
    fun forwardingPauseControllerAutoExpiresAndResumes() {
        val prefs = newMemoryPrefs()
        val t0 = 1_700_000_000_000L
        assertFalse(ForwardingPauseController.isPaused(prefs, t0))

        val until = ForwardingPauseController.pauseFor(prefs, 3_600_000L, t0)
        assertEquals(t0 + 3_600_000L, until)
        assertTrue(ForwardingPauseController.isPaused(prefs, t0 + 1_800_000L))
        // Auto-expires at exact timestamp without background timer
        assertFalse(ForwardingPauseController.isPaused(prefs, until))

        ForwardingPauseController.pauseFor(prefs, 3_600_000L, t0)
        ForwardingPauseController.resumeNow(prefs)
        assertFalse(ForwardingPauseController.isPaused(prefs, t0 + 1_000L))
    }

    @Test
    fun hardwareAlertDecisionsIgnoreEmptySlotAndAirplaneMode() {
        assertEquals("DISABLED", HardwareAlertManager.evaluatePowerAlertDecision(enabled = false, isPlugged = false, alreadyAlerted = false))
        assertEquals("SEND_DISCONNECT_ALERT", HardwareAlertManager.evaluatePowerAlertDecision(enabled = true, isPlugged = false, alreadyAlerted = false))
        assertEquals("ALREADY_ALERTED", HardwareAlertManager.evaluatePowerAlertDecision(enabled = true, isPlugged = false, alreadyAlerted = true))
        assertEquals("CLEAR_ALERTED", HardwareAlertManager.evaluatePowerAlertDecision(enabled = true, isPlugged = true, alreadyAlerted = true))

        val knownSim1Only = setOf(0)
        val now = 100_000_000L
        // Empty SIM2 must NEVER trigger an alert
        assertEquals(
            "SKIP_EMPTY_SLOT",
            HardwareAlertManager.evaluateSimSlotAlertDecision(
                enabled = true, isAirplaneMode = false, knownPresentSlots = knownSim1Only,
                slotIndex = 1, isSlotCurrentlyHealthy = false, lastAlertAtMs = 0L, nowMs = now
            )
        )
        // Airplane mode must suppress SIM alert
        assertEquals(
            "SKIP",
            HardwareAlertManager.evaluateSimSlotAlertDecision(
                enabled = true, isAirplaneMode = true, knownPresentSlots = knownSim1Only,
                slotIndex = 0, isSlotCurrentlyHealthy = false, lastAlertAtMs = 0L, nowMs = now
            )
        )
        // Known SIM1 dropping service triggers alert, then respects 6h cooldown, then clears on recovery
        assertEquals(
            "SEND_SIM_ALERT",
            HardwareAlertManager.evaluateSimSlotAlertDecision(
                enabled = true, isAirplaneMode = false, knownPresentSlots = knownSim1Only,
                slotIndex = 0, isSlotCurrentlyHealthy = false, lastAlertAtMs = 0L, nowMs = now
            )
        )
        assertEquals(
            "COOLDOWN",
            HardwareAlertManager.evaluateSimSlotAlertDecision(
                enabled = true, isAirplaneMode = false, knownPresentSlots = knownSim1Only,
                slotIndex = 0, isSlotCurrentlyHealthy = false, lastAlertAtMs = now, nowMs = now + 60_000L
            )
        )
        assertEquals(
            "CLEAR_RECOVERY",
            HardwareAlertManager.evaluateSimSlotAlertDecision(
                enabled = true, isAirplaneMode = false, knownPresentSlots = knownSim1Only,
                slotIndex = 0, isSlotCurrentlyHealthy = true, lastAlertAtMs = now, nowMs = now + 120_000L
            )
        )
    }

    @Test
    fun networkFailoverSmsDirectEnforcesOtpFilterPerSmsIdempotencyAndDailyCap() {
        val prefs = newMemoryPrefs()
        val now = 1_700_000_000_000L
        val day = "2026-11-27"

        // Marketing non-OTP SMS rejected when otpOnly = true
        assertFalse(
            NetworkFailoverSmsDirect.tryClaimFailover(
                prefs = prefs, enabled = true, otpOnly = true, dailyLimit = 2,
                rawSmsBody = "【商场】周末全场五折促销，退订回T", baseKey = "sms-101", dayKey = day, nowMs = now
            )
        )

        // OTP SMS claimed once; second failed network channel for the SAME SMS must NOT double-send!
        val otpBody = "【招商银行】您的动态验证码为 592831，请勿告知他人。"
        val k1 = NetworkFailoverSmsDirect.baseSmsKey("sms-102-inst_dingtalk")
        val k2 = NetworkFailoverSmsDirect.baseSmsKey("sms-102-inst_feishu")
        assertEquals("sms-102", k1)
        assertEquals(k1, k2)
        // Strict SMS-only allowlist: app notifications, MMS, keep-number, and netfailover itself MUST return null
        assertEquals("sms-minimal-0123456789abcdef0123456789abcdef", NetworkFailoverSmsDirect.baseSmsKey("sms-minimal-0123456789abcdef0123456789abcdef-group-g1"))
        assertEquals("sms-notify-1700000000000-a1b2c3d4e5f60718-1", NetworkFailoverSmsDirect.baseSmsKey("sms-notify-1700000000000-a1b2c3d4e5f60718-1-inst_1"))
        assertNull(NetworkFailoverSmsDirect.baseSmsKey("notify-com.tencent.mm-17000000"))
        assertNull(NetworkFailoverSmsDirect.baseSmsKey("mms-12-17000000"))
        assertNull(NetworkFailoverSmsDirect.baseSmsKey("sms-102-netfailover"))

        assertTrue(
            NetworkFailoverSmsDirect.tryClaimFailover(
                prefs = prefs, enabled = true, otpOnly = true, dailyLimit = 2,
                rawSmsBody = otpBody, baseKey = k1!!, dayKey = day, nowMs = now
            )
        )
        assertFalse(
            "Second failed network channel for same SMS must not trigger duplicate paid SMS",
            NetworkFailoverSmsDirect.tryClaimFailover(
                prefs = prefs, enabled = true, otpOnly = true, dailyLimit = 2,
                rawSmsBody = otpBody, baseKey = k2!!, dayKey = day, nowMs = now + 50L
            )
        )

        // Second distinct OTP SMS succeeds (2/2 daily cap), third distinct OTP SMS is blocked by daily cap!
        assertTrue(
            NetworkFailoverSmsDirect.tryClaimFailover(
                prefs = prefs, enabled = true, otpOnly = true, dailyLimit = 2,
                rawSmsBody = "【阿里云】验证码 112233", baseKey = "sms-103", dayKey = day, nowMs = now + 1000L
            )
        )
        assertFalse(
            "Daily failover cap must hard-stop 3rd SMS",
            NetworkFailoverSmsDirect.tryClaimFailover(
                prefs = prefs, enabled = true, otpOnly = true, dailyLimit = 2,
                rawSmsBody = "【腾讯云】验证码 445566", baseKey = "sms-104", dayKey = day, nowMs = now + 2000L
            )
        )
    }

    @Test
    fun richCardFormatterHighlightsOtpAndBrandSignatureAcrossBots() {
        val raw = "【阿里云】您的登录验证码是 739104，5分钟内有效。"
        val rendered = "发件人：10690000\n内容：$raw"

        val ding = RichCardFormatter.buildDingTalkPayload("短信通知", rendered, raw, richEnabled = true)
        assertEquals("markdown", ding.getString("msgtype"))
        assertTrue(ding.getJSONObject("markdown").getString("text").contains("739104"))
        assertTrue(ding.getJSONObject("markdown").getString("text").contains("【阿里云】"))

        val wecom = RichCardFormatter.buildWeComBotPayload("短信通知", rendered, raw, richEnabled = true)
        assertEquals("markdown", wecom.getString("msgtype"))
        assertTrue(wecom.getJSONObject("markdown").getString("content").contains("739104"))

        val feishu = RichCardFormatter.buildFeishuBotPayload("短信通知", rendered, raw, richEnabled = true)
        assertEquals("interactive", feishu.getString("msg_type"))
        assertTrue(feishu.getJSONObject("card").toString().contains("739104"))
    }

    @Test
    fun remoteQueryExecutorParsesStatusSmsAndCallQueries() {
        assertEquals(RemoteQueryAction.DeviceStatus, RemoteQueryExecutor.parseQuery("/状态"))
        assertEquals(RemoteQueryAction.DeviceStatus, RemoteQueryExecutor.parseQuery("@MySmsBot /status"))

        val smsQ1 = RemoteQueryExecutor.parseQuery("/查短信 3 验证码") as? RemoteQueryAction.RecentSms
        assertNotNull(smsQ1)
        assertEquals(3, smsQ1!!.limit)
        assertEquals("验证码", smsQ1.keyword)

        val smsQ2 = RemoteQueryExecutor.parseQuery("查短信 银行") as? RemoteQueryAction.RecentSms
        assertNotNull(smsQ2)
        assertEquals(5, smsQ2!!.limit)
        assertEquals("银行", smsQ2.keyword)

        val callQ = RemoteQueryExecutor.parseQuery("/查来电 8") as? RemoteQueryAction.RecentCalls
        assertNotNull(callQ)
        assertEquals(8, callQ!!.limit)

        assertNull(RemoteQueryExecutor.parseQuery("/发信 10086 101"))
    }

    @Test
    fun keepNumberSchedulerClampsIntervalAndPreventsDoubleClaim() {
        val prefs = newMemoryPrefs()
        val now = 1_750_000_000_000L
        val rule = KeepNumberRule(
            id = "kn-1",
            name = "ClubSIM 保号",
            targetNumber = "10086",
            content = "CXLL",
            simSlotIndex = 1,
            intervalDays = 0, // Must be clamped to >= 1 day
            enabled = true,
            lastSentAtMs = 0L,
            nextDueAtMs = now - 1000L,
        )
        KeepNumberScheduler.saveRulesInternal(prefs, listOf(rule))

        val firstClaim = KeepNumberScheduler.claimDueRules(prefs, now)
        assertEquals(1, firstClaim.size)
        assertTrue(firstClaim.single().nextDueAtMs >= now + TimeUnit.DAYS.toMillis(1))

        // Immediate retry (e.g. Worker restart) MUST return empty!
        val retryClaim = KeepNumberScheduler.claimDueRules(prefs, now + 5_000L)
        assertTrue(retryClaim.isEmpty())
    }

    @Test
    fun mqttProtocolAndLocalHttpApiSecurityGuardsWorkCorrectly() {
        val tcpEp = MqttProtocol.parseBrokerUrl("tcp://192.168.1.50:1883")
        assertEquals("192.168.1.50", tcpEp.host)
        assertEquals(1883, tcpEp.port)
        assertFalse(tcpEp.tls)

        val tlsEp = MqttProtocol.parseBrokerUrl("mqtts://broker.emqx.io")
        assertEquals("broker.emqx.io", tlsEp.host)
        assertEquals(8883, tlsEp.port)
        assertTrue(tlsEp.tls)

        val lenBuf = ByteArrayOutputStream()
        MqttProtocol.encodeRemainingLength(lenBuf, 321)
        val decodedLen = MqttProtocol.decodeRemainingLength(DataInputStream(ByteArrayInputStream(lenBuf.toByteArray())))
        assertEquals(321, decodedLen)

        val pub = MqttProtocol.buildPublishPacket("sms/inbox", "hello".toByteArray(StandardCharsets.UTF_8), qos = 1, retain = true, packetId = 7)
        assertEquals(0x33, pub[0].toInt() and 0xFF) // PUBLISH (0x30) | QoS1 (0x02) | RETAIN (0x01)

        // LocalHttpApiServer IP allowlist: Loopback, RFC1918 LAN, Tailscale CGNAT allowed; public IP blocked!
        assertTrue(LocalHttpApiServer.isAllowedPeerAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(LocalHttpApiServer.isAllowedPeerAddress(InetAddress.getByName("192.168.31.88")))
        assertTrue(LocalHttpApiServer.isAllowedPeerAddress(InetAddress.getByName("100.101.102.103"))) // Tailscale
        assertFalse(LocalHttpApiServer.isAllowedPeerAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(LocalHttpApiServer.isAllowedPeerAddress(InetAddress.getByName("100.128.0.1"))) // Outside 100.64.0.0/10

        assertTrue(LocalHttpApiServer.verifyBearerToken("secret-token-1234", "Bearer secret-token-1234", null))
        assertFalse(LocalHttpApiServer.verifyBearerToken("secret-token-1234", "Bearer wrong-token-1234", null))
        assertFalse(LocalHttpApiServer.verifyBearerToken("short", "Bearer short", null))
    }

    @Test
    fun ruleStopOnMatchTemplatePlaceholdersOtpCleanerAndBackupPrefs() {
        val highRule = ForwardingRule(
            id = "r1",
            name = "VIP 专属拦截",
            enabled = true,
            priority = 10,
            stopOnMatch = true,
            includeKeywords = listOf("验证码"),
            channels = listOf(ForwardingChannels.BARK),
            targetInstanceIds = listOf("inst-bark"),
        )
        val lowRule = ForwardingRule(
            id = "r2",
            name = "全局归档",
            enabled = true,
            priority = 1,
            stopOnMatch = false,
            includeKeywords = listOf("验证码"),
            channels = listOf(ForwardingChannels.DINGTALK),
            targetInstanceIds = listOf("inst-ding"),
        )

        val stoppedDecision = ForwardingRuleEngine(listOf(highRule, lowRule)).evaluate(
            sender = "106900",
            body = "您的验证码为 998877",
            subscriptionId = 1,
            channelCandidates = setOf(ForwardingChannels.BARK, ForwardingChannels.DINGTALK),
        )
        assertEquals(listOf("VIP 专属拦截"), stoppedDecision.matchedRules.map { it.name })
        assertEquals(setOf("inst-bark"), stoppedDecision.targets.map { it.instanceId }.toSet())

        val continueDecision = ForwardingRuleEngine(listOf(highRule.copy(stopOnMatch = false), lowRule)).evaluate(
            sender = "106900",
            body = "您的验证码为 998877",
            subscriptionId = 1,
            channelCandidates = setOf(ForwardingChannels.BARK, ForwardingChannels.DINGTALK),
        )
        assertEquals(listOf("VIP 专属拦截", "全局归档"), continueDecision.matchedRules.map { it.name })

        // Unified TemplateRenderer supports {{CODE}}, {sim}, {{SMS}}, {{DATE_YMD}} single-pass
        val rendered = TemplateRenderer.render(
            template = "码:{{CODE}} 卡:{sim} 日期:{{DATE_YMD}} 原文:{{SMS}}",
            context = IncomingMessageContext(
                sender = "95555",
                body = "【招行】验证码 456789，勿泄",
                subscriptionId = 1,
                timestamp = 1_700_000_000_000L,
            )
        )
        assertTrue(rendered.contains("码:456789"))
        assertTrue(rendered.contains("卡:SIM 1"))

        // ExpiredOtpCleaner protects financial & express delivery messages
        val cutoff = 1_700_000_000
        assertTrue(ExpiredOtpCleaner.isSafeExpiredOtpCandidate("【抖音】验证码 382910，5分钟内有效", cutoff - 100, cutoff))
        assertFalse(ExpiredOtpCleaner.isSafeExpiredOtpCandidate("【工商银行】验证码 123456，您尾号8888卡消费200元，余额5000元", cutoff - 100, cutoff))
        assertFalse(ExpiredOtpCleaner.isSafeExpiredOtpCandidate("【菜鸟驿站】凭取件码 3-2-1008 到驿站取快递", cutoff - 100, cutoff))

        // AutoReplyHistoryStore + AppNotificationRoute + BackupPreferences new keys validation
        val auditPrefs = newMemoryPrefs()
        AutoReplyHistoryStore.recordInternal(auditPrefs, "下班回复", "13900001111", "您好，稍后回电", "已发送", "", 1000L)
        assertEquals(1, AutoReplyHistoryStore.listInternal(auditPrefs).size)

        val route = AppNotificationRoute("com.tencent.mm", "微信支付", setOf("inst-1"))
        assertEquals(route, AppNotificationRoute.fromJson(route.toJson()))

        val encodedPrefs = JSONObject().put(
            "multi_channel_forwarding",
            BackupPreferences.encode(
                mapOf(
                    "sms_direct_network_failover_enabled" to true,
                    "sms_direct_failover_daily_limit" to 5,
                    "burst_protection_enabled" to true,
                    "burst_threshold_count" to 10,
                    "rich_bot_card_enabled" to true,
                    "forward_mms_summary" to true,
                    "local_http_api_enabled" to false,
                    "local_http_api_port" to 8787,
                )
            )
        ).put(
            "call_forward_config",
            BackupPreferences.encode(mapOf("call_forward_notify_on_ringing" to true))
        ).put(
            "notification_forward_config",
            BackupPreferences.encode(mapOf("notification_forward_app_routes_json" to "[{\"packageName\":\"com.tencent.mm\"}]"))
        )
        val parsed = BackupPreferences.parse(encodedPrefs)
        assertEquals(8787, parsed.getValue("multi_channel_forwarding")["local_http_api_port"])
        assertEquals(true, parsed.getValue("call_forward_config")["call_forward_notify_on_ringing"])

        // MIUI notification SMS op code must be 10018 (NOT 10008 OP_AUTO_START), and Default SMS App MUST NOT false-alarm
        assertEquals(10018, org.fossify.messages.helpers.DeviceCompatHelper.MIUI_OP_READ_NOTIFICATION_SMS)
        assertFalse(org.fossify.messages.helpers.DeviceCompatHelper.isMiuiNotificationSmsModeDenied(android.app.AppOpsManager.MODE_ALLOWED))
        assertFalse(org.fossify.messages.helpers.DeviceCompatHelper.isMiuiNotificationSmsModeDenied(android.app.AppOpsManager.MODE_DEFAULT))
        assertFalse(org.fossify.messages.helpers.DeviceCompatHelper.isMiuiNotificationSmsModeDenied(android.app.AppOpsManager.MODE_FOREGROUND))
        assertTrue(org.fossify.messages.helpers.DeviceCompatHelper.isMiuiNotificationSmsModeDenied(android.app.AppOpsManager.MODE_IGNORED))
        assertTrue(org.fossify.messages.helpers.DeviceCompatHelper.isMiuiNotificationSmsModeDenied(android.app.AppOpsManager.MODE_ERRORED))
        assertTrue(org.fossify.messages.helpers.DeviceCompatHelper.isMiuiNotificationSmsModeDenied(5))
        assertFalse(
            "When app holds Default SMS Role, MIUI 10018 is bypassed and must NEVER show false warning banner",
            org.fossify.messages.helpers.DeviceCompatHelper.shouldWarnMiuiNotificationSms(
                isMiuiDevice = true,
                isDefaultSms = true,
                opMode = android.app.AppOpsManager.MODE_IGNORED,
            )
        )
        assertTrue(
            org.fossify.messages.helpers.DeviceCompatHelper.shouldWarnMiuiNotificationSms(
                isMiuiDevice = true,
                isDefaultSms = false,
                opMode = android.app.AppOpsManager.MODE_IGNORED,
            )
        )

        // LocalHttpApiServer UTF-8 multi-byte framing + IPv4-mapped IPv6 unwrap + ForwardingUrlPolicy dotless IP guard
        val chineseJson = """{"to":"13800138000","content":"【测试网关】中文短信验证码 889900 发送"}"""
        val bodyBytes = chineseJson.toByteArray(StandardCharsets.UTF_8)
        assertTrue("UTF-8 byte length must exceed UTF-16 char length", bodyBytes.size > chineseJson.length)
        val rawHttp = ("POST /api/sms/send HTTP/1.1\r\n" +
            "Host: 127.0.0.1:8787\r\n" +
            "Authorization: Bearer token-12345678\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n\r\n").toByteArray(StandardCharsets.ISO_8859_1) + bodyBytes
        val parsedReq = LocalHttpApiServer.readHttpRequest(ByteArrayInputStream(rawHttp))
        assertNotNull(parsedReq)
        assertEquals(0, parsedReq!!.errorStatus)
        assertEquals(chineseJson, parsedReq.bodyText)

        assertFalse(ForwardingUrlPolicy.isAllowed("http://2130706433:8080/hook", allowPrivateHttp = true))
        assertFalse(ForwardingUrlPolicy.isAllowed("http://0x08080808/hook", allowPrivateHttp = true))
        assertTrue(ForwardingUrlPolicy.isAllowed("http://openwrt:8080/hook", allowPrivateHttp = true))

        // Hotel/flight booking confirmation SMS must NOT be auto-deleted by ExpiredOtpCleaner
        assertFalse(ExpiredOtpCleaner.isSafeExpiredOtpCandidate("【携程】您的酒店预订确认码 654321，祝入住愉快", cutoff - 100, cutoff))

        // BurstFloodProtector disk durability across process restart
        val burstPrefs = newMemoryPrefs()
        BurstFloodProtector.resetForTesting(burstPrefs)
        for (i in 1..6) {
            BurstFloodProtector.recordArrivalAndBufferIfFlooding(
                prefs = burstPrefs, enabled = true, thresholdIn30s = 5,
                sender = "1069$i", body = "验证码 10000$i", receivedAt = 1000L + i, nowMs = 1000L + i
            )
        }
        // Simulate process kill (clear in-memory lists without clearing SharedPreferences)
        BurstFloodProtector.resetForTesting(null)
        val recoveredSummary = BurstFloodProtector.drainDigestSummary(prefs = burstPrefs, maskVerificationCode = true)
        assertNotNull(recoveredSummary)
        assertTrue(recoveredSummary!!.contains("[码:****]"))
    }
}
