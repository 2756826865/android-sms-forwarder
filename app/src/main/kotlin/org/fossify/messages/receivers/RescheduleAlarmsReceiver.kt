package org.fossify.messages.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.messages.extensions.rescheduleAllScheduledMessages
import org.fossify.messages.messaging.SmsRecoveryWorker
import org.fossify.messages.helpers.HeartbeatWorker
import org.fossify.messages.helpers.LowBatteryCheckWorker
import org.fossify.messages.services.SmsKeepAliveService
import org.fossify.messages.helpers.RecoverySteps

/**
 * Reschedules alarms after boot/package updates.
 */
class RescheduleAlarmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Explicit broadcasts bypass intent filters; only handle the system events we register.
        val action = intent.action
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> Unit
            else -> return
        }
        val appContext = context.applicationContext
        val pendingResult = goAsync() ?: return
        val finished = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        val timeoutGuard = Runnable {
            if (finished.compareAndSet(false, true)) {
                Log.w("RecoveryRegistration", "RescheduleAlarmsReceiver timed out; finishing goAsync early")
                runCatching { pendingResult.finish() }
            }
        }
        mainHandler.postDelayed(timeoutGuard, GO_ASYNC_TIMEOUT_MS)

        // Android 12+ (API 31+) forbids background FGS launches on TIME_SET / TIMEZONE_CHANGED;
        // only BOOT_COMPLETED and MY_PACKAGE_REPLACED hold background-FGS launch exemptions.
        val canStartFgs = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            SmsKeepAliveService.isRunning()

        ensureBackgroundThread {
            try {
                val steps = RecoverySteps { name, failure ->
                    if (failure == null) Log.i("RecoveryRegistration", "$name registered")
                    else Log.w("RecoveryRegistration", "$name failed: ${failure.javaClass.simpleName}")
                }
                steps.run("scheduled_messages") {
                    appContext.rescheduleAllScheduledMessages()
                    ScheduledMessageReceiver.cancelInFlightAlarms(appContext)
                }
                steps.run("keep_number_scheduler") { org.fossify.messages.messaging.KeepNumberScheduler.sync(appContext) }
                steps.run("heartbeat") { HeartbeatWorker.sync(appContext) }
                steps.run("low_battery") { LowBatteryCheckWorker.sync(appContext) }
                steps.run("periodic_sms_recovery") { SmsRecoveryWorker.schedule(appContext) }
                steps.run("root_maintenance") { org.fossify.messages.security.root.RootMaintenanceWorker.sync(appContext) }
                steps.run("immediate_sms_recovery") { SmsRecoveryWorker.enqueueFullResync(appContext) }
                if (canStartFgs) {
                    steps.run("keep_alive") { SmsKeepAliveService.ensureStarted(appContext) }
                }
                if (canStartFgs || SmsKeepAliveService.isRunning()) {
                    steps.run("remote_sources") {
                        org.fossify.messages.remote.runtime.RemoteSourceRuntimeManager.getInstance(appContext).sync()
                    }
                }
                steps.run("notification_listener") {
                    org.fossify.messages.services.NotificationForwardListenerService.rebindService(appContext)
                }
            } finally {
                mainHandler.removeCallbacks(timeoutGuard)
                if (finished.compareAndSet(false, true)) {
                    runCatching { pendingResult.finish() }
                }
            }
        }
    }

    private companion object {
        const val GO_ASYNC_TIMEOUT_MS = 8_000L
    }
}
