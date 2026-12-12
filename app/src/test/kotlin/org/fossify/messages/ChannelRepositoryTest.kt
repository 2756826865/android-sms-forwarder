package org.fossify.messages

import android.content.Context
import android.content.SharedPreferences
import org.fossify.messages.forwarding.ForwardingChannelInstance
import org.fossify.messages.forwarding.ForwardingChannels
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.PlaintextCipher
import org.fossify.messages.forwarding.repository.ChannelRepository
import org.fossify.messages.remote.repository.RemoteSourceInstance
import org.fossify.messages.security.crypto.CredentialHealth
import org.fossify.messages.remote.repository.RemoteSourceType
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy

class ChannelRepositoryTest {
    @Test
    fun customSimLabelsAreTrimmedAndRemainBoundToPhysicalSlots() {
        val prefs = createFakeSharedPrefs()
        val config = MultiForwardConfig(customPrefs = prefs, cipher = PlaintextCipher)
        config.simOneLabel = "  生活卡  "
        config.simTwoLabel = " 工作卡 "
        val reopened = MultiForwardConfig(customPrefs = prefs, cipher = PlaintextCipher)
        assertEquals("生活卡", reopened.customSimLabel(0))
        assertEquals("工作卡", reopened.customSimLabel(1))
        assertEquals("", reopened.customSimLabel(-1))
        assertEquals("", reopened.customSimLabel(42))
    }

    @Test
    fun keepAliveIsDefaultAndExplicitCompatibilityChoiceSurvivesReopen() {
        val prefs = createFakeSharedPrefs()
        fun reopen() = MultiForwardConfig(customPrefs = prefs, cipher = PlaintextCipher)
        assertTrue(reopen().keepAliveServiceEnabled)
        reopen().keepAliveServiceEnabled = false
        assertFalse(reopen().keepAliveServiceEnabled)
        reopen().keepAliveServiceEnabled = true
        assertTrue(reopen().keepAliveServiceEnabled)
    }

    @Test
    fun groupsAreExplicitRuleTargetsAndNeverImplicitBroadcasts() {
        val config = MultiForwardConfig(customPrefs = createFakeSharedPrefs(), cipher = PlaintextCipher)
        val member = ForwardingChannelInstance(id = "push", channelType = ForwardingChannels.PUSHPLUS,
            name = "PushPlus", configJson = "{\"token\":\"test\"}")
        val group = ForwardingChannelInstance(id = "group", channelType = ForwardingChannels.CHANNEL_GROUP,
            name = "Group", configJson = "{\"members\":[\"push\"],\"executionMode\":\"until_success\"}")
        config.saveChannelInstances(listOf(member, group))
        val repo = ChannelRepository(multiConfig = config)
        assertEquals(listOf("push"), repo.getEnabledInstances().map { it.id })
        assertEquals(setOf("push", "group"), repo.getEnabledInstances(includeGroups = true).map { it.id }.toSet())
        assertFalse(config.enabledChannelIds().contains(ForwardingChannels.CHANNEL_GROUP))
        assertTrue(group.hasDispatchConfiguration())
    }

    @Test
    fun editingImportedCredentialsDoesNotResurrectTheOldAccount() {
        val config = MultiForwardConfig(customPrefs = createFakeSharedPrefs(), cipher = PlaintextCipher)
        config.saveEmail("smtp.qq.com", 465, "old@qq.com", "secret", "target@qq.com")
        config.emailEnabled = true
        val repo = ChannelRepository(multiConfig = config)
        val email = repo.getInstances().single()
        repo.saveInstance(email.copy(configJson = JSONObject(email.configJson).put("user", "new@qq.com").toString()))
        val reopened = ChannelRepository(multiConfig = config)
        assertEquals(1, reopened.getInstances().size)
        assertEquals("new@qq.com", reopened.getInstances().single().optString("user"))
    }

    @Test
    fun disablingOneEmailDoesNotDisableAnotherExplicitInstance() {
        val config = MultiForwardConfig(customPrefs = createFakeSharedPrefs(), cipher = PlaintextCipher)
        config.saveEmail("smtp.qq.com", 465, "user@qq.com", "secret", "target@qq.com")
        config.emailEnabled = true
        val repo = ChannelRepository(multiConfig = config)
        val first = repo.getInstances().single()
        repo.saveInstance(first.copy(id = "second-email", name = "second"))
        repo.toggleInstanceEnabled(first.id, false)
        assertEquals(listOf("second-email"), repo.getEnabledInstances().map { it.id })
        assertTrue(config.enabledChannelIds().contains(ForwardingChannels.EMAIL))
        repo.deleteInstance("second-email")
        assertFalse(config.enabledChannelIds().contains(ForwardingChannels.EMAIL))
    }

    @Test
    fun disabledLegacyEmailCannotFallbackOrReenableOnRestart() {
        val prefs = createFakeSharedPrefs()
        val config = MultiForwardConfig(customPrefs = prefs, cipher = PlaintextCipher)
        config.saveEmail("smtp.qq.com", 465, "user@qq.com", "test-secret", "recipient@qq.com")
        config.emailEnabled = true
        val repo = ChannelRepository(multiConfig = config)
        val email = repo.getInstances().single { it.channelType == ForwardingChannels.EMAIL }
        repo.toggleInstanceEnabled(email.id, false)
        assertFalse(config.enabledChannelIds().contains(ForwardingChannels.EMAIL))
        assertFalse(config.isChannelEnabled(ForwardingChannels.EMAIL))
        assertFalse(config.anyEnabled())
        val reopened = ChannelRepository(multiConfig = MultiForwardConfig(customPrefs = prefs, cipher = PlaintextCipher))
        assertFalse(reopened.getInstanceById(email.id)!!.enabled)
        assertEquals(0, reopened.importLegacyChannels())
    }

    @Test
    fun deletedLegacyEmailStaysDeletedWhilePushPlusRemainsEnabled() {
        val prefs = createFakeSharedPrefs()
        val config = MultiForwardConfig(customPrefs = prefs, cipher = PlaintextCipher)
        config.saveEmail("smtp.qq.com", 465, "user@qq.com", "test-secret", "recipient@qq.com")
        config.emailEnabled = true
        config.pushPlusEnabled = true
        val repo = ChannelRepository(multiConfig = config)
        val email = repo.getInstances().single { it.channelType == ForwardingChannels.EMAIL }
        assertTrue(repo.deleteInstance(email.id))
        val restoredConfig = MultiForwardConfig(customPrefs = prefs, cipher = PlaintextCipher)
        val reopened = ChannelRepository(multiConfig = restoredConfig)
        assertTrue(reopened.getInstances().none { it.channelType == ForwardingChannels.EMAIL })
        assertFalse(restoredConfig.enabledChannelIds().contains(ForwardingChannels.EMAIL))
        assertTrue(restoredConfig.enabledChannelIds().contains(ForwardingChannels.PUSHPLUS))
        assertEquals(0, reopened.importLegacyChannels())
        // Old credentials are retained without being used for automatic dispatch.
        assertEquals("smtp.qq.com", restoredConfig.emailHost())
    }

    @Test
    fun weComLegacyIsLinkedOnStartupAndRefreshWithoutReenabling() {
        val config = MultiForwardConfig(customPrefs = createFakeSharedPrefs(), cipher = PlaintextCipher)
        config.saveWeComRemoteControl("bot", "secret", "chat")
        val repo = ChannelRepository(multiConfig = config)
        val id = "linked_wecom_stream_legacy_remote_wecom"
        assertEquals(1, repo.getInstances().count { it.channelType == ForwardingChannels.WECOM_STREAM })
        assertTrue(repo.getInstanceById(id)!!.enabled)
        repo.toggleInstanceEnabled(id, false)
        config.saveWeComRemoteControl("bot", "secret", "new-chat")
        repo.refresh()
        assertEquals("new-chat", repo.getInstanceById(id)!!.optString("chatId"))
        assertFalse(repo.getInstanceById(id)!!.enabled)
        assertEquals(0, repo.importLegacyChannels())
        assertEquals(1, repo.getInstances().size)
    }

    @Test
    fun weComSourcesWithSameChatRemainDistinctAndRemoteSettingsWin() {
        val config = MultiForwardConfig(customPrefs = createFakeSharedPrefs(), cipher = PlaintextCipher)
        config.saveWeComRemoteControl("old-bot", "secret", "old-chat")
        val sources = listOf("legacy_remote_wecom", "custom-wecom").map { id ->
            RemoteSourceInstance(
                id = id, name = id, type = RemoteSourceType.WECOM, enabled = false,
                configJson = JSONObject().put("botId", id).put("secret", "secret")
                    .put("chatId", "same-chat").toString()
            )
        }
        val repo = ChannelRepository(multiConfig = config, remoteSourcesProvider = { sources })
        repo.refresh()
        assertEquals(2, repo.getInstances().size)
        assertTrue(repo.getInstances().all { it.enabled && it.optString("chatId") == "same-chat" })
        assertEquals(0, repo.importLegacyChannels())
        assertTrue(sources.all { !it.enabled })
    }

    @Test
    fun weComRefreshFindsNewSourcesButDoesNotUseStaleLegacyTarget() {
        val config = MultiForwardConfig(customPrefs = createFakeSharedPrefs(), cipher = PlaintextCipher)
        val source = RemoteSourceInstance(
            id = "legacy_remote_wecom", name = "机器人", type = RemoteSourceType.WECOM,
            configJson = JSONObject().put("botId", "bot").put("secret", "secret").put("chatId", "").toString()
        )
        var sources = listOf(source)
        config.saveWeComRemoteControl("old-bot", "secret", "old-chat")
        val repo = ChannelRepository(multiConfig = config, remoteSourcesProvider = { sources })
        assertTrue(repo.getInstances().isEmpty())
        sources = listOf(source.copyWithConfig { put("chatId", "new-chat") })
        repo.refresh()
        assertEquals("new-chat", repo.getInstances().single().optString("chatId"))
    }

    @Before
    @After
    fun cleanup() {
        ChannelRepository.resetForTesting()
        // CredentialHealth 是进程级单例，其他测试类若触发过加解密失败会污染本类的联动同步守卫。
        CredentialHealth.clearAll()
    }

    @Test
    fun failedEditToggleAndDeleteKeepOriginalPreferencesAndObservedState() {
        var canCommit = true
        val prefs = createFakeSharedPrefs(canCommit = { canCommit })
        val config = MultiForwardConfig(customPrefs = prefs, cipher = PlaintextCipher)
        val repo = ChannelRepository(multiConfig = config)
        val original = ForwardingChannelInstance(
            id = "member", name = "original", enabled = true, channelType = ForwardingChannels.PUSHPLUS,
            configJson = """{"token":"dummy"}""",
        )
        assertTrue(repo.saveInstance(original))
        canCommit = false
        assertFalse(repo.saveInstance(original.copy(name = "changed")))
        assertFalse(repo.toggleInstanceEnabled(original.id, false))
        assertFalse(repo.deleteInstance(original.id))
        assertFalse(repo.toggleInstanceEnabled("unknown", true))
        assertEquals(listOf(original), repo.instancesFlow.value)
        assertEquals(listOf(original), config.channelInstances())
        canCommit = true
        assertTrue(repo.toggleInstanceEnabled(original.id, false))
        assertFalse(repo.instancesFlow.value.single().enabled)
        assertTrue(repo.deleteInstance(original.id))
        assertTrue(config.channelInstances().isEmpty())
    }

    @Test
    fun catalogMigrationEitherReplacesOnceOrPreservesTheOriginal() {
        var canCommit = false
        val config = MultiForwardConfig(customPrefs = createFakeSharedPrefs(canCommit = { canCommit }), cipher = PlaintextCipher)
        val original = ForwardingChannelInstance(
            id = "catalog:sample", name = "sample", enabled = false, channelType = ForwardingChannels.PUSHPLUS,
            configJson = """{"token":"dummy"}""",
        )
        assertTrue(config.saveChannelInstances(listOf(original)))
        val repo = ChannelRepository(multiConfig = config)
        assertFalse(repo.migrateCatalogIds())
        assertEquals(listOf(original), config.channelInstances())
        canCommit = true
        assertTrue(repo.migrateCatalogIds())
        val migrated = config.channelInstances().single()
        assertFalse(migrated.id.startsWith("catalog:"))
        assertEquals(original.copy(id = migrated.id), migrated)
        assertTrue(repo.migrateCatalogIds())
        assertEquals(listOf(migrated), repo.instancesFlow.value)
    }

    private fun createFakeSharedPrefs(
        initialPrefs: Map<String, Any> = emptyMap(),
        canCommit: () -> Boolean = { true },
    ): SharedPreferences {
        val prefsMap = HashMap<String, Any>(initialPrefs)

        val editorProxy = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "putString" -> {
                    val k = args[0] as String
                    val v = args[1] as? String
                    if (v != null) prefsMap[k] = v else prefsMap.remove(k)
                    proxy
                }
                "putStringSet" -> {
                    prefsMap[args[0] as String] = (args[1] as Set<*>).toSet()
                    proxy
                }
                "putBoolean" -> {
                    prefsMap[args[0] as String] = args[1] as Boolean
                    proxy
                }
                "putInt" -> {
                    prefsMap[args[0] as String] = args[1] as Int
                    proxy
                }
                "remove" -> {
                    prefsMap.remove(args[0] as String)
                    proxy
                }
                "apply" -> true
                "commit" -> canCommit()
                else -> proxy
            }
        } as SharedPreferences.Editor

        return Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getStringSet" -> prefsMap[args[0] as String] ?: args[1]
                "getString" -> prefsMap[args[0] as String] ?: (args[1] as? String)
                "getBoolean" -> prefsMap[args[0] as String] ?: (args[1] as? Boolean) ?: false
                "getInt" -> prefsMap[args[0] as String] ?: (args[1] as? Int) ?: 0
                "getLong" -> prefsMap[args[0] as String] ?: (args[1] as? Long) ?: 0L
                "contains" -> prefsMap.containsKey(args[0] as String)
                "edit" -> editorProxy
                "getAll" -> prefsMap
                else -> null
            }
        } as SharedPreferences
    }

    private fun createFakeRepo(initialPrefs: Map<String, Any> = emptyMap()): Pair<ChannelRepository, MultiForwardConfig> {
        val prefs = createFakeSharedPrefs(initialPrefs)
        val config = MultiForwardConfig(customPrefs = prefs, cipher = PlaintextCipher)
        val repo = ChannelRepository(multiConfig = config)
        return Pair(repo, config)
    }

    @Test
    fun testForwardingChannelInstanceSerialization() {
        val jsonConfig = JSONObject()
            .put("webhook", "https://oapi.dingtalk.com/robot/send?access_token=xyz")
            .put("secret", "SEC123")
            .toString()

        val instance = ForwardingChannelInstance(
            id = "inst-1",
            channelType = ForwardingChannels.DINGTALK,
            name = "钉钉群机器人 1",
            enabled = true,
            configJson = jsonConfig
        )

        assertEquals("inst-1", instance.id)
        assertEquals(ForwardingChannels.DINGTALK, instance.channelType)
        assertEquals("钉钉群机器人 1", instance.name)
        assertTrue(instance.enabled)
        assertEquals("https://oapi.dingtalk.com/robot/send?access_token=xyz", instance.optString("webhook"))
        assertEquals("SEC123", instance.optString("secret"))

        val serialized = instance.toJson()
        val restored = ForwardingChannelInstance.fromJson(serialized)
        assertEquals(instance.id, restored.id)
        assertEquals(instance.channelType, restored.channelType)
        assertEquals(instance.name, restored.name)
        assertEquals(instance.enabled, restored.enabled)
        assertEquals(instance.optString("webhook"), restored.optString("webhook"))
    }

    @Test
    fun testChannelRepositoryCrudAndFlow() {
        val (repo, _) = createFakeRepo()

        // 初始为空
        assertTrue(repo.getInstances().isEmpty())
        assertTrue(repo.instancesFlow.value.isEmpty())

        // 1. 添加实例 1
        val inst1 = ForwardingChannelInstance(
            id = "inst-1",
            channelType = ForwardingChannels.WECOM_BOT,
            name = "运维企微群",
            enabled = true,
            configJson = JSONObject().put("webhook", "https://qyapi.weixin.qq.com/send/1").toString()
        )
        repo.saveInstance(inst1)

        assertEquals(1, repo.getInstances().size)
        assertEquals(1, repo.instancesFlow.value.size)
        assertEquals("运维企微群", repo.getInstanceById("inst-1")?.name)

        // 2. 添加同渠道类型的第二个独立实例 (多实例支持)
        val inst2 = ForwardingChannelInstance(
            id = "inst-2",
            channelType = ForwardingChannels.WECOM_BOT,
            name = "测试企微群",
            enabled = true,
            configJson = JSONObject().put("webhook", "https://qyapi.weixin.qq.com/send/2").toString()
        )
        repo.saveInstance(inst2)

        assertEquals(2, repo.getInstances().size)
        assertEquals(2, repo.instancesFlow.value.size)

        // 3. 停用实例 1
        repo.toggleInstanceEnabled("inst-1", false)
        assertFalse(repo.getInstanceById("inst-1")!!.enabled)
        assertEquals(1, repo.getEnabledInstances().size)
        assertEquals("inst-2", repo.getEnabledInstances().first().id)

        // 4. 删除实例 2
        val deleted = repo.deleteInstance("inst-2")
        assertTrue(deleted)
        assertEquals(1, repo.getInstances().size)
        assertNull(repo.getInstanceById("inst-2"))
        assertEquals(1, repo.instancesFlow.value.size)
    }

    @Test
    fun testDetectLegacyConfiguredChannelsOnlyReturnsRealConfigs() {
        // 只配置钉钉群机器人与短信直发，不配置其他任何渠道
        val prefs = mapOf(
            "dingtalk_enabled" to true,
            "dingtalk_webhook" to "https://oapi.dingtalk.com/send",
            "dingtalk_secret" to "SEC_SECRET",
            "sms_direct_enabled" to true,
            "sms_direct_phone" to "13800138000"
        )
        val (repo, _) = createFakeRepo(prefs)

        val detected = repo.detectLegacyConfiguredChannels()
        // 必须只检测出真正配置过的 2 个渠道，严禁生成未配置的内置通道
        assertEquals(2, detected.size)
        val types = detected.map { it.channelType }.toSet()
        assertTrue(types.contains(ForwardingChannels.DINGTALK))
        assertTrue(types.contains(ForwardingChannels.SMS_DIRECT))
        assertFalse(types.contains(ForwardingChannels.TELEGRAM))
        assertFalse(types.contains(ForwardingChannels.BARK))
        assertFalse(types.contains(ForwardingChannels.PUSHPLUS))
    }

    @Test
    fun testIdempotentLegacyMigration() {
        val prefs = mapOf(
            "dingtalk_enabled" to true,
            "dingtalk_webhook" to "https://oapi.dingtalk.com/send",
            "dingtalk_secret" to "SEC_SECRET",
            "sms_direct_enabled" to true,
            "sms_direct_phone" to "13800138000"
        )
        val (repo, _) = createFakeRepo(prefs)

        // ChannelRepository.init 已无条件调用 importLegacyChannels()，构造完成即迁移完毕，
        // 因此此处不再是 true（该断言自 3b0f3bd2 起与实现从未对齐）。
        assertFalse(repo.hasLegacyConfigToMigrate())

        // 手动首次导入：init 已导入过，幂等返回 0，实例总数仍为 2
        val firstCount = repo.importLegacyChannels()
        assertEquals(0, firstCount)
        assertEquals(2, repo.getInstances().size)
        assertFalse("已全部导入后不应再提示迁移引导", repo.hasLegacyConfigToMigrate())

        // 第二次重复导入必须幂等，不得增加任何重复实例
        val secondCount = repo.importLegacyChannels()
        assertEquals(0, secondCount)
        assertEquals(2, repo.getInstances().size)
    }

    @Test
    fun testDualEntryConsistency() {
        val sharedPrefs = createFakeSharedPrefs()
        val multiConfig = MultiForwardConfig(customPrefs = sharedPrefs, cipher = PlaintextCipher)

        // 模拟经典版与开发版同时获取同一个共享 Repository 实例
        val sharedRepo = ChannelRepository(multiConfig = multiConfig)
        val classicRepo = sharedRepo
        val devRepo = sharedRepo

        // 验证两边引用同一个 Repository 实例
        assertEquals(classicRepo, devRepo)

        // 在开发版新增通道实例
        val newInstance = ForwardingChannelInstance(
            id = "feishu-bot-1",
            channelType = ForwardingChannels.FEISHU_BOT,
            name = "飞书通知群",
            enabled = true,
            configJson = JSONObject().put("webhook", "https://open.feishu.cn/webhook/1").toString()
        )
        devRepo.saveInstance(newInstance)

        // 经典版必须立即读取到新增的实例
        val fromClassic = classicRepo.getInstanceById("feishu-bot-1")
        assertNotNull(fromClassic)
        assertEquals("飞书通知群", fromClassic?.name)

        // 在经典版停用该实例
        classicRepo.toggleInstanceEnabled("feishu-bot-1", false)

        // 开发版必须立即感知其 enabled 状态更新
        assertFalse(devRepo.getInstanceById("feishu-bot-1")!!.enabled)

        // MultiForwardConfig 的 enabledChannelIds 必须同步响应
        assertFalse(multiConfig.isChannelEnabled(ForwardingChannels.FEISHU_BOT))

        devRepo.toggleInstanceEnabled("feishu-bot-1", true)
        assertTrue(multiConfig.isChannelEnabled(ForwardingChannels.FEISHU_BOT))
        assertTrue(multiConfig.enabledChannelIds().contains(ForwardingChannels.FEISHU_BOT))
    }
}
