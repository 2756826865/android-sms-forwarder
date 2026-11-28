package org.fossify.messages.autofill

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import java.util.concurrent.atomic.AtomicReference

class SmsAutofillAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var config: AutofillConfig

    private data class AutofillTarget(
        val node: AccessibilityNodeInfo,
        val matchedExplicitOtpHint: Boolean,
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        config = AutofillConfig(this)
        instanceRef.set(this)
        Log.i(TAG, "SmsAutofillAccessibilityService connected")
    }

    override fun onDestroy() {
        super.onDestroy()
        instanceRef.compareAndSet(this, null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Accessibility event monitoring if needed
    }

    override fun onInterrupt() {
        Log.w(TAG, "SmsAutofillAccessibilityService interrupted")
    }

    private fun attemptAutofill(code: String) {
        if (!config.enabled) return
        val rootNode = rootInActiveWindow ?: return

        val currentPackage = rootNode.packageName?.toString().orEmpty()
        if (config.isPackageExcluded(currentPackage) || currentPackage == packageName) {
            Log.d(TAG, "Package $currentPackage is excluded or self, skip autofill")
            return
        }

        val target = findVerificationCodeInput(rootNode, currentPackage)
        if (target != null) {
            val arguments = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code)
            }
            val filled = target.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            Log.i(TAG, "Autofill result: $filled (explicitHint=${target.matchedExplicitOtpHint})")

            if (filled) {
                mainHandler.post {
                    Toast.makeText(this, "已自动填充验证码", Toast.LENGTH_SHORT).show()
                }

                if (config.autoSubmit && target.matchedExplicitOtpHint) {
                    mainHandler.postDelayed({
                        val freshRoot = rootInActiveWindow ?: return@postDelayed
                        if (freshRoot.packageName?.toString().orEmpty() != currentPackage) {
                            return@postDelayed
                        }
                        val submitButton = findSubmitButton(freshRoot)
                        submitButton?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }, 500)
                }
            }
        }
    }

    private fun findVerificationCodeInput(
        root: AccessibilityNodeInfo,
        currentPackage: String,
    ): AutofillTarget? {
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectEditTextNodes(root, candidates)
        if (candidates.isEmpty()) return null

        val cnCodeKeywords = listOf(
            "验证码", "动态码", "校验码", "安全码", "确认码",
            "驗證碼", "認證碼", "動態碼", "校驗碼", "確認碼",
            "認証コード", "確認コード", "인증번호", "인증코드"
        )
        val excludedCodeHintRegex = Regex(
            """(?:promo|promotion|discount|coupon|voucher|zip|postal|post|country|area|dial|invite|invitation|referral|error|qr|bar|pickup)[_\-\s]*(?:code|pin)|(?:promo|discount|coupon|voucher|zip|postal|post|country|area|invite|referral|error|pickup)(?:Code|Pin)|优惠码|優惠碼|邀请码|邀請碼|推荐码|推薦碼|邮编|郵編|邮政编码|区号|區號|取件码|提货码""",
            RegexOption.IGNORE_CASE,
        )
        val enCodeHintRegex = Regex(
            """(?:^|[^a-zA-Z])(otp|passcode|pin|code)(?:$|[^a-zA-Z])|(?:otp|passcode|pin|code)[A-Z]|[a-z](?:Otp|Passcode|Pin|Code)""",
            RegexOption.IGNORE_CASE,
        )
        fun existingInputLength(node: AccessibilityNodeInfo): Int {
            if (android.os.Build.VERSION.SDK_INT >= 26 && node.isShowingHintText) return 0
            val raw = node.text?.toString().orEmpty()
            val hint = node.hintText?.toString().orEmpty()
            if (hint.isNotEmpty() && raw == hint) return 0
            return raw.trim().length
        }
        fun matchesHintLabel(label: String): Boolean {
            if (label.isBlank()) return false
            if (excludedCodeHintRegex.containsMatchIn(label)) return false
            return cnCodeKeywords.any { label.contains(it, ignoreCase = true) } ||
                enCodeHintRegex.containsMatchIn(label)
        }
        fun hasCodeHint(node: AccessibilityNodeInfo): Boolean {
            val hint = node.hintText?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val rawViewId = node.viewIdResourceName.orEmpty()
            val viewId = rawViewId.substringAfter(":id/", rawViewId)
            val placeholderText = if (
                (android.os.Build.VERSION.SDK_INT >= 26 && node.isShowingHintText) ||
                (!node.isFocused && node.text?.toString() == hint)
            ) {
                node.text?.toString().orEmpty().ifBlank { hint }
            } else ""
            if (excludedCodeHintRegex.containsMatchIn(hint) ||
                excludedCodeHintRegex.containsMatchIn(desc) ||
                excludedCodeHintRegex.containsMatchIn(viewId)
            ) {
                return false
            }
            return matchesHintLabel(hint) ||
                matchesHintLabel(desc) ||
                matchesHintLabel(viewId) ||
                matchesHintLabel(placeholderText)
        }

        // 优先 1: 具备明确验证码提示特征的非密码单行短输入框（全局强制要求已有内容 <= 8）
        val hintedCandidates = candidates.filter { node ->
            !isPasswordNode(node) &&
                !node.isMultiLine &&
                existingInputLength(node) <= 8 &&
                hasCodeHint(node)
        }
        if (hintedCandidates.isNotEmpty()) {
            val picked = hintedCandidates.firstOrNull { it.isFocused } ?: hintedCandidates.first()
            return AutofillTarget(picked, matchedExplicitOtpHint = true)
        }

        // 优先 2: 仅当窗口层级中明确包含验证码界面提示文本时，才允许回退到非聊天应用当前聚焦的短输入框
        if (currentPackage !in CHAT_PACKAGES && windowHasExplicitOtpPrompt(root)) {
            val focused = candidates.firstOrNull { it.isFocused && !isPasswordNode(it) && !it.isMultiLine }
            if (focused != null && existingInputLength(focused) <= 8) {
                return AutofillTarget(focused, matchedExplicitOtpHint = false)
            }
        }

        return null
    }

    private fun isPasswordNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isPassword) return true
        val inputType = node.inputType
        val klass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (klass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                )
        ) {
            return true
        }
        if (klass == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        ) {
            return true
        }
        return false
    }

    private fun windowHasExplicitOtpPrompt(root: AccessibilityNodeInfo): Boolean {
        val uiOtpKeywords = listOf(
            "请输入验证码", "输入验证码", "短信验证码", "动态验证码", "安全验证", "身份验证",
            "兩步驗證", "两步验证", "二步验证", "請輸入驗證碼", "輸入驗證碼",
            "verification code", "security code", "one-time", "enter otp", "enter the code", "two-factor"
        )
        var inspected = 0
        fun dfs(node: AccessibilityNodeInfo?): Boolean {
            if (node == null || inspected >= 240) return false
            inspected++
            val isEdit = node.isEditable || node.className?.toString()?.contains("EditText", ignoreCase = true) == true
            if (!isEdit) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                for (label in listOf(text, desc)) {
                    if (label.length in 2..160 && (
                            uiOtpKeywords.any { label.contains(it, ignoreCase = true) } ||
                                VerificationCodeExtractor.isVerificationSms(label)
                            )
                    ) {
                        return true
                    }
                }
            }
            for (i in 0 until node.childCount) {
                if (dfs(node.getChild(i))) return true
            }
            return false
        }
        return dfs(root)
    }

    private fun collectEditTextNodes(node: AccessibilityNodeInfo?, list: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        val isEditClass = node.className?.toString()?.contains("EditText", ignoreCase = true) == true
        if ((node.isEditable || (isEditClass && node.isEnabled)) && !isPasswordNode(node)) {
            list.add(node)
        }
        for (i in 0 until node.childCount) {
            collectEditTextNodes(node.getChild(i), list)
        }
    }

    private fun findSubmitButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val cnSubmitKeywords = listOf("登录", "确定", "下一步", "提交", "立即验证", "安全验证", "完成")
        val excludeActionKeywords = listOf("获取", "发送", "重发", "重新", "倒计时", "get", "send", "resend")
        val paymentOrTransferRegex = Regex(
            """支付|付款|转账|轉帳|汇款|匯款|扣款|消费|購買|购买|下单|下單|提现|提現|充值|还款|還款|交易|[¥￥$€£]|(?<![a-zA-Z])(?:pay|payment|transfer|purchase|checkout|buy|withdraw|order)(?![a-zA-Z])""",
            RegexOption.IGNORE_CASE,
        )
        val enSubmitRegex = Regex("""(?<![a-zA-Z])(?:login|sign\s*in|submit|verify|next|confirm|ok)(?![a-zA-Z])""", RegexOption.IGNORE_CASE)
        val buttons = mutableListOf<AccessibilityNodeInfo>()
        collectClickableNodes(root, buttons)

        fun isPaymentLabel(label: String): Boolean =
            label.isNotBlank() && paymentOrTransferRegex.containsMatchIn(label)

        fun isSubmitLabel(label: String): Boolean {
            val trimmed = label.trim()
            if (trimmed.isBlank() || trimmed.length > 16) return false
            if (excludeActionKeywords.any { trimmed.contains(it, ignoreCase = true) }) return false
            if (isPaymentLabel(trimmed)) return false
            return cnSubmitKeywords.any { trimmed.contains(it, ignoreCase = true) } ||
                trimmed == "验证" ||
                enSubmitRegex.containsMatchIn(trimmed)
        }

        for (button in buttons) {
            val text = button.text?.toString().orEmpty()
            val desc = button.contentDescription?.toString().orEmpty()
            val viewId = button.viewIdResourceName.orEmpty().substringAfter(":id/")
            if (isPaymentLabel(text) || isPaymentLabel(desc) || isPaymentLabel(viewId)) {
                continue
            }
            if (isSubmitLabel(text) || isSubmitLabel(desc)) {
                return button
            }
        }
        return null
    }

    private fun collectClickableNodes(node: AccessibilityNodeInfo?, list: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        if (node.isClickable && node.isEnabled) {
            list.add(node)
        }
        for (i in 0 until node.childCount) {
            collectClickableNodes(node.getChild(i), list)
        }
    }

    companion object {
        private const val TAG = "SmsAutofillService"
        private val instanceRef = AtomicReference<SmsAutofillAccessibilityService?>(null)
        private val CHAT_PACKAGES = setOf(
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.tencent.wework",
            "com.ss.android.lark",
            "com.alibaba.android.rimet",
            "org.telegram.messenger"
        )

        fun isServiceRunning(context: Context? = null): Boolean {
            if (instanceRef.get() != null) return true
            if (context == null) return false
            val enabledServices = runCatching {
                android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            }.getOrNull().orEmpty()
            val myComponent = android.content.ComponentName(
                context,
                SmsAutofillAccessibilityService::class.java
            ).flattenToString()
            return enabledServices.contains(myComponent, ignoreCase = true) ||
                enabledServices.contains(
                    "${context.packageName}/${SmsAutofillAccessibilityService::class.java.canonicalName}",
                    ignoreCase = true
                )
        }

        fun onNewVerificationSms(context: Context, body: String) {
            val code = VerificationCodeExtractor.extractCode(body) ?: return
            val config = AutofillConfig(context)
            if (!config.enabled) return

            if (config.copyToClipboard) {
                runCatching {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        ?: error("Clipboard service unavailable")
                    val clip = ClipData.newPlainText("VerificationCode", code)
                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                        clip.description.extras = android.os.PersistableBundle().apply {
                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
                    }
                    clipboard.setPrimaryClip(clip)
                }.onFailure {
                    Log.w(TAG, "Clipboard write failed: ${it.javaClass.simpleName}")
                }
            }

            if (config.enableFloatingPill) {
                runCatching {
                    org.fossify.messages.helpers.FloatingCodePillManager.showPill(context, code)
                }.onFailure {
                    Log.w(TAG, "Code pill failed: ${it.javaClass.simpleName}")
                }
            }

            instanceRef.get()?.let { service ->
                service.mainHandler.post {
                    runCatching {
                        service.attemptAutofill(code)
                    }.onFailure {
                        Log.w(TAG, "Accessibility autofill failed: ${it.javaClass.simpleName}")
                    }
                }
            }
        }
    }
}
