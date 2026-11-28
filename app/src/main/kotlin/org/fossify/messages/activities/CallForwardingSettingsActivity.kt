package org.fossify.messages.activities

import android.os.Bundle
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.messages.R
import org.fossify.messages.databinding.ActivityCallForwardingSettingsBinding
import org.fossify.messages.extensions.applyMiuiTopAppBarChrome
import org.fossify.messages.forwarding.CallForwardConfig
import org.fossify.messages.forwarding.MultiChannelForwardWorker
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.repository.ChannelRepository

class CallForwardingSettingsActivity : SimpleActivity() {

    private val binding by viewBinding(ActivityCallForwardingSettingsBinding::inflate)
    private val callConfig by lazy { CallForwardConfig(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        binding.callForwardToolbar.setNavigationIcon(org.fossify.commons.R.drawable.ic_arrow_left_vector)
        binding.callForwardToolbar.setNavigationOnClickListener { finish() }

        initViews()
    }

    private fun initViews() {
        binding.callForwardSwitchEnabled.isChecked = callConfig.enabled
        binding.callForwardSwitchEnabled.setOnCheckedChangeListener { _, isChecked ->
            callConfig.enabled = isChecked
            if (isChecked) {
                val missing = listOf(
                    android.Manifest.permission.READ_PHONE_STATE,
                    android.Manifest.permission.READ_CALL_LOG,
                ).filter {
                    androidx.core.content.ContextCompat.checkSelfPermission(this, it) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                if (missing.isNotEmpty()) {
                    androidx.core.app.ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1091)
                }
            }
        }

        binding.callForwardSwitchRinging.isChecked = callConfig.notifyOnRinging
        binding.callForwardSwitchRinging.setOnCheckedChangeListener { _, isChecked ->
            callConfig.notifyOnRinging = isChecked
        }

        binding.callForwardSwitchMissedOnly.isChecked = callConfig.missedCallOnly
        binding.callForwardSwitchMissedOnly.setOnCheckedChangeListener { _, isChecked ->
            callConfig.missedCallOnly = isChecked
        }

        binding.callForwardSwitchAnswered.isChecked = callConfig.forwardAnsweredCall
        binding.callForwardSwitchAnswered.setOnCheckedChangeListener { _, isChecked ->
            callConfig.forwardAnsweredCall = isChecked
        }

        binding.callForwardBtnTest.setOnClickListener {
            val multiConfig = MultiForwardConfig(this)
            val allEnabledInstances = ChannelRepository.getInstance(this).getEnabledInstances()
            val selectedInstances = if (callConfig.hasChannelSelection) {
                allEnabledInstances.filter { it.id in callConfig.channelInstanceIds }
            } else {
                allEnabledInstances.filter {
                    it.channelType != org.fossify.messages.forwarding.ForwardingChannels.SMS_DIRECT
                }
            }
            val instanceTypes = allEnabledInstances.mapTo(mutableSetOf()) { it.channelType }
            val channels = if (callConfig.hasChannelSelection) {
                emptySet()
            } else {
                multiConfig.enabledChannelIds().filterNotTo(mutableSetOf()) {
                    it in instanceTypes || it == org.fossify.messages.forwarding.ForwardingChannels.SMS_DIRECT
                }
            }
            if (channels.isEmpty() && selectedInstances.isEmpty()) {
                toast("请先在「转发通道」中启用至少一个推送渠道")
                return@setOnClickListener
            }

            val now = System.currentTimeMillis()
            val testBody = "🔴 【未接来电提醒】\n📞 来电号码：10086 (中国移动客服)\n⏱️ 响铃时长：25秒\n🕒 发生时间：刚刚\n📶 接收卡槽：SIM 1 (测试模拟)"

            channels.forEach { target ->
                MultiChannelForwardWorker.enqueueSingle(
                    context = this,
                    sender = "10086",
                    body = testBody,
                    receivedAt = now,
                    subscriptionId = -1,
                    uniqueId = "test-call-$now-$target",
                    targetChannel = target,
                    allowedChannels = setOf(target),
                    isTest = true,
                    bodyAlreadyRendered = true,
                )
            }
            selectedInstances.forEach { instance ->
                MultiChannelForwardWorker.enqueueSingle(
                    context = this,
                    sender = "10086",
                    body = testBody,
                    receivedAt = now,
                    subscriptionId = -1,
                    uniqueId = "test-call-$now-${instance.id}",
                    targetChannel = instance.channelType,
                    allowedChannels = setOf(instance.id),
                    isTest = true,
                    targetInstanceId = instance.id,
                    bodyAlreadyRendered = true,
                )
            }
            toast("未接来电模拟测试消息已发送")
        }
    }
}
