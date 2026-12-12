package org.fossify.messages.helpers

import org.fossify.messages.observability.log.RingBufferLogManager
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAndLogCompletenessTest {

    @Test
    fun testBackupPreferencesRoundTripCoversAllPortableModules() {
        val fullPayload = JSONObject().apply {
            put(
                "gateway_appearance",
                BackupPreferences.encode(
                    mapOf(
                        "mode" to 2,
                        "dynamic" to false,
                        "accent" to 0,
                        "amoled" to true,
                        "blur" to true,
                        "key_color" to 0xFF0F8A5F.toInt(),
                        "palette" to "TonalSpot",
                        "spec2025" to true,
                        "floating" to true,
                        "material" to false,
                        "dashboard_layout" to "COMPACT",
                        "aesthetic_v2_migrated" to true,
                    )
                )
            )
            put(
                "multi_channel_forwarding",
                BackupPreferences.encode(
                    mapOf(
                        "sim_one_label" to "主力卡",
                        "sim_two_label" to "香港保号卡",
                        "sim_one_number" to "13800138000",
                        "sim_two_number" to "85251234567",
                        "enable_privacy_mask" to true,
                        "mask_verification_code" to false,
                        "mark_as_read_after_forward" to true,
                        "sms_direct_only_on_no_network" to true,
                        "sms_direct_network_failover_enabled" to true,
                        "sms_direct_failover_otp_only" to true,
                        "sms_direct_failover_daily_limit" to 6,
                        "burst_protection_enabled" to true,
                        "burst_threshold_count" to 10,
                        "rich_bot_card_enabled" to true,
                        "forward_mms_summary" to true,
                        "local_http_api_enabled" to true,
                        "local_http_api_port" to 8787,
                        "instance_managed_legacy_types_v1" to setOf("pushplus", "dingtalk"),
                    )
                )
            )
            put(
                "notification_forward_config",
                BackupPreferences.encode(
                    mapOf(
                        "notification_forward_enabled" to true,
                        "notification_forward_ignore_ongoing" to true,
                        "notification_forward_skip_system_sms_when_default" to true,
                        "notification_forward_migrated_sys_sms_v1" to true,
                        "notification_forward_target_packages" to setOf("com.tencent.mm", "com.eg.android.AlipayGphone"),
                        "notification_forward_custom_template" to "【{{APP_NAME}}】{{CONTENT}}",
                        "notification_forward_app_routes_json" to "[{\"packageName\":\"com.tencent.mm\",\"includeKeyword\":\"收款\",\"channelInstanceIds\":[\"inst-1\"]}]",
                    )
                )
            )
            put(
                "call_forward_config",
                BackupPreferences.encode(
                    mapOf(
                        "call_forward_enabled" to true,
                        "call_forward_notify_on_ringing" to true,
                        "call_forward_missed_only" to false,
                        "call_forward_answered" to false,
                        "call_forward_custom_template" to "来电：[caller]",
                        "call_forward_channel_instance_ids" to setOf("inst-1"),
                    )
                )
            )
            put(
                "heartbeat_config",
                BackupPreferences.encode(
                    mapOf(
                        "heartbeat_enabled" to true,
                        "heartbeat_interval_hours" to 6,
                        "heartbeat_custom_template" to "心跳正常",
                        "heartbeat_channel_instance_ids" to setOf("inst-1"),
                    )
                )
            )
            put(
                "autofill_config",
                BackupPreferences.encode(
                    mapOf(
                        "enabled" to true,
                        "auto_submit" to false,
                        "copy_to_clipboard" to true,
                        "enable_floating_pill" to true,
                        "excluded_packages" to setOf("com.example.bank"),
                    )
                )
            )
            put(
                "remote_control_receipt",
                BackupPreferences.encode(
                    mapOf(
                        "enabled" to true,
                        "include_delivered" to true,
                        "channels" to "[\"inst-1\"]",
                    )
                )
            )
        }

        val parsed = BackupPreferences.parse(fullPayload)
        assertEquals(0xFF0F8A5F.toInt(), parsed.getValue("gateway_appearance")["key_color"])
        assertEquals("COMPACT", parsed.getValue("gateway_appearance")["dashboard_layout"])
        assertEquals(true, parsed.getValue("gateway_appearance")["aesthetic_v2_migrated"])
        assertEquals("香港保号卡", parsed.getValue("multi_channel_forwarding")["sim_two_label"])
        assertEquals(setOf("pushplus", "dingtalk"), parsed.getValue("multi_channel_forwarding")["instance_managed_legacy_types_v1"])
        assertEquals(true, parsed.getValue("notification_forward_config")["notification_forward_migrated_sys_sms_v1"])
        assertEquals(true, parsed.getValue("call_forward_config")["call_forward_notify_on_ringing"])
        assertEquals(
            setOf(
                "forwarding_fallback",
                "call_forward_config",
                "heartbeat_config",
                "notification_forward_config",
                "remote_control_receipt",
                "gateway_appearance",
                "autofill_config",
                "thread_layout",
            ),
            BackupPreferences.replaceableStores,
        )
        assertFalse("multi_channel_forwarding" in BackupPreferences.replaceableStores)
    }

    @Test
    fun testBackupUiSettingsValidationAndPreviewPlainJson() {
        val uiJson = JSONObject()
            .put("useGatewayDeveloperUi", true)
            .put("showVerificationCodePopup", true)
            .put("blockUnknownNumbers", false)
            .put("hideFromRecentTasks", false)
            .put("enableLiveIsland", true)
            .put("useRecycleBin", true)
            .put("enableLowBatteryReminder", true)
            .put("enablePowerDisconnectReminder", true)
            .put("enableSimHealthAlert", true)
            .put("autoCleanExpiredOtpDays", 15)
            .put("homeListDensity", 6)
            .put("lockScreenVisibilitySetting", 1)
            .put("bulkSendDelaySeconds", 5)
            .put("mmsFileSizeLimit", 1048576L)
            .put("lowBatteryThreshold", 20)
            .put("lowBatteryDeviceName", "备用机A")

        BackupUiSettings.validate(uiJson)

        assertTrue(runCatching {
            BackupUiSettings.validate(JSONObject().put("autoCleanExpiredOtpDays", 120))
        }.isFailure)
        assertTrue(runCatching {
            BackupUiSettings.validate(JSONObject().put("mmsFileSizeLimit", -1))
        }.isFailure)
        assertTrue(runCatching {
            BackupUiSettings.validate(JSONObject().put("mmsFileSizeLimit", 1.5))
        }.isFailure)
        assertTrue(runCatching {
            BackupUiSettings.validate(JSONObject().put("bulkSendDelaySeconds", 99))
        }.isFailure)
        assertTrue(runCatching {
            BackupUiSettings.validate(JSONObject().put("lockScreenVisibilitySetting", 5))
        }.isFailure)

        val backupDoc = JSONObject()
            .put("backupSchemaVersion", 3)
            .put("channelInstances", org.json.JSONArray().put(JSONObject().put("id", "c1")))
            .put("forwardingRules", JSONObject().put("rules", org.json.JSONArray()))
            .put("remoteSources", org.json.JSONArray())
            .put("autoReply", JSONObject().put("rules", org.json.JSONArray()))
            .put("keepNumberRules", org.json.JSONArray())
            .put("featureSettings", JSONObject())
            .put("uiSettings", uiJson)

        val previewText = ConfigBackupHelper.preview(backupDoc.toString())
        assertTrue(previewText.contains("明文 JSON"))
        assertTrue(previewText.contains("已完整包含"))
    }

    @Test
    fun testPlainLogRedactionPreservesApiErrorCodesWhileMaskingSecretsAndOtps() {
        val sample = buildString {
            append("2026-11-28 17:16:08 DingTalk failed errcode=310000 wecom errcode=40014 ")
            append("phone=+8613812345678 hk=+85251234567 mo=+853-6123-4567 tw=+886912345678 us=+14155552671 ")
            append("token=abcdef12345 Authorization: Bearer my-bearer-secret-999 ")
            append("""{"appSecret":"sec_abc","deviceKey":"bark_key_xyz","botToken":"tg_secret"} """)
            append("https://api.day.app/MyBarkDeviceKey/标题 ")
            append("https://discord.com/api/webhooks/123456789012345678/DiscordWebhookSecret ")
            append("https://open.feishu.cn/open-apis/bot/v2/hook/feishu-hook-secret ")
            append("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=wecom-hook-secret ")
            append("驗證碼: 839201 动态验证码为【629184】 123-456 is your Google verification code 951753为您的登录验证码")
        }
        val masked = RingBufferLogManager.maskSensitiveContent(sample)
        // 日期与接口排障错误码必须原样保留为明文
        assertTrue(masked.contains("2026-11-28"))
        assertTrue(masked.contains("310000"))
        assertTrue(masked.contains("40014"))
        // 密钥、Header、JSON 字段与各平台 Webhook 路径密钥必须安全脱敏
        assertTrue(masked.contains("token=[REDACTED]"))
        assertTrue(masked.contains("Authorization: Bearer [REDACTED]"))
        assertFalse(masked.contains("my-bearer-secret-999"))
        assertFalse(masked.contains("sec_abc"))
        assertFalse(masked.contains("bark_key_xyz"))
        assertFalse(masked.contains("tg_secret"))
        assertFalse(masked.contains("MyBarkDeviceKey"))
        assertFalse(masked.contains("DiscordWebhookSecret"))
        assertFalse(masked.contains("feishu-hook-secret"))
        assertFalse(masked.contains("wecom-hook-secret"))
        // 大陆、港澳台及国际手机号必须脱敏
        assertTrue(masked.contains("+86138****5678"))
        assertFalse(masked.contains("51234567"))
        assertFalse(masked.contains("6123-4567"))
        assertFalse(masked.contains("912345678"))
        assertFalse(masked.contains("4155552671"))
        // 各类自然语言验证码必须脱敏
        assertFalse(masked.contains("839201"))
        assertFalse(masked.contains("629184"))
        assertFalse(masked.contains("123-456"))
        assertFalse(masked.contains("951753"))
    }

    @Test
    fun testRingBufferConcurrentLogAndClearNeverDriftsOrExceedsCapacity() {
        RingBufferLogManager.clear()
        val threads = (1..4).map { tid ->
            Thread {
                repeat(400) { i ->
                    RingBufferLogManager.i("Test-$tid", "entry-$i")
                    if (i == 150 && tid == 1) {
                        RingBufferLogManager.clear()
                    }
                }
            }
        }
        threads.forEach(Thread::start)
        threads.forEach(Thread::join)
        assertTrue(RingBufferLogManager.size() in 1..1000)
        val afterClearWriteCount = 1050
        RingBufferLogManager.clear()
        assertEquals(0, RingBufferLogManager.size())
        repeat(afterClearWriteCount) { idx ->
            RingBufferLogManager.d("CapTest", "msg-$idx")
        }
        assertEquals(1000, RingBufferLogManager.size())
        assertEquals("msg-1049", RingBufferLogManager.getAllLogsChronological().last().message)
        RingBufferLogManager.clear()
    }
}
