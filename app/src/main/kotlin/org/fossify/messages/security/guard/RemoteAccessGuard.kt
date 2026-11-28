package org.fossify.messages.security.guard

import org.fossify.messages.security.audit.SecurityAuditEventType
import org.fossify.messages.security.audit.SecurityAuditManager

/**
 * 远程控制中心与敏感配置访问审计辅助。
 *
 * 产品策略说明：本应用定位为无人值守备用机短信自动转发工具，严禁启用启动时 PIN 码或生物识别应用锁，
 * 以免设备重启或无人值守期间阻塞短信接管与自动转发链路。本类仅保留审计状态占位，不拦截界面或后台运行。
 */
object RemoteAccessGuard {

    private const val SESSION_VALIDITY_MS = 5 * 60 * 1000L // 5 分钟会话标记
    @Volatile
    private var lastAuthTimestamp = 0L

    fun isSessionValid(): Boolean {
        val now = System.currentTimeMillis()
        return (now - lastAuthTimestamp) in 0..SESSION_VALIDITY_MS
    }

    fun markAuthSuccess(authMethod: String = "LOCAL_PASSCODE") {
        lastAuthTimestamp = System.currentTimeMillis()
        SecurityAuditManager.logEvent(
            eventType = SecurityAuditEventType.REMOTE_ACCESS_GRANTED,
            targetKey = "RemoteControlAuth",
            details = "Auth via $authMethod"
        )
    }

    fun markAuthFailed(authMethod: String = "LOCAL_PASSCODE", reason: String = "Invalid Credentials") {
        SecurityAuditManager.logEvent(
            eventType = SecurityAuditEventType.REMOTE_ACCESS_DENIED,
            targetKey = "RemoteControlAuth",
            details = "Auth via $authMethod failed: $reason"
        )
    }

    fun invalidateSession() {
        lastAuthTimestamp = 0L
    }
}
