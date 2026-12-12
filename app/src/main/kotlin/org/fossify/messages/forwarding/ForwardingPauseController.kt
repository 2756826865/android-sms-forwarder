package org.fossify.messages.forwarding

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.service.quicksettings.TileService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.fossify.messages.services.ForwardingQuickTileService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Manages temporary forwarding mute ("Pause forwarding for 1 hour" via Quick Settings Tile or Dashboard).
 *
 * Because pause state is stored as an absolute epoch timestamp (`forwarding_paused_until_ms`),
 * forwarding automatically resumes at the exact millisecond the window expires — even if the app
 * process was killed in the meantime.
 */
object ForwardingPauseController {
    private const val PREFS_NAME = "multi_forward_config"
    private const val KEY_PAUSED_UNTIL_MS = "forwarding_paused_until_ms"
    private const val KEY_WINDOWS = "sms_pause_windows_v1"
    const val DEFAULT_PAUSE_DURATION_MS = 60 * 60 * 1000L // 1 hour

    private val _pausedUntilFlow = MutableStateFlow(0L)
    val pausedUntilFlow: StateFlow<Long> = _pausedUntilFlow.asStateFlow()

    fun pausedUntilMs(context: Context): Long {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return pausedUntilMs(prefs)
    }

    internal fun pausedUntilMs(prefs: SharedPreferences): Long {
        val raw = prefs.getLong(KEY_PAUSED_UNTIL_MS, 0L)
        if (_pausedUntilFlow.value != raw) {
            _pausedUntilFlow.value = raw
        }
        return raw
    }

    fun isPaused(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean =
        isPaused(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE), nowMs)

    internal fun isPaused(prefs: SharedPreferences, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = pausedUntilMs(prefs)
        return until > nowMs
    }

    /** Preserve a pause across delayed delivery, manual resume and process death. */
    @Synchronized
    internal fun blocksReceipt(context: Context, receivedAt: Long, now: Long = System.currentTimeMillis()): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return isPaused(prefs, now) || windows(prefs).contains(receivedAt)
    }

    @Synchronized
    internal fun queuedAction(context: Context, receivedAt: Long): SmsDispatchGate.Action {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return SmsDispatchGate.decide(windows(prefs), receivedAt, isPaused(prefs))
    }

    private fun windows(prefs: SharedPreferences): PauseWindows {
        val encoded = prefs.getString(KEY_WINDOWS, null)
        return PauseWindows(encoded).also { history ->
            // Before v1 only the end of the one-hour quick switch was saved.
            val until = prefs.getLong(KEY_PAUSED_UNTIL_MS, 0L)
            if (encoded == null && until > 0) {
                history.open((until - DEFAULT_PAUSE_DURATION_MS).coerceAtLeast(0), until)
            }
        }
    }

    fun pauseFor(
        context: Context,
        durationMs: Long = DEFAULT_PAUSE_DURATION_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val until = pauseFor(prefs, durationMs, nowMs)
        notifyTileChanged(appContext)
        return until
    }

    @Synchronized
    internal fun pauseFor(
        prefs: SharedPreferences,
        durationMs: Long = DEFAULT_PAUSE_DURATION_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val until = nowMs + durationMs.coerceAtLeast(60_000L)
        val history = windows(prefs).apply { open(nowMs, until) }
        prefs.edit().putLong(KEY_PAUSED_UNTIL_MS, until).putString(KEY_WINDOWS, history.encode()).commit()
        _pausedUntilFlow.value = until
        return until
    }

    fun resumeNow(context: Context) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        resumeNow(prefs)
        notifyTileChanged(appContext)
    }

    @Synchronized
    internal fun resumeNow(prefs: SharedPreferences) {
        val history = windows(prefs).apply { close(System.currentTimeMillis()) }
        prefs.edit().putLong(KEY_PAUSED_UNTIL_MS, 0L).putString(KEY_WINDOWS, history.encode()).commit()
        _pausedUntilFlow.value = 0L
    }

    fun toggleOneHourPause(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        return if (isPaused(context, nowMs)) {
            resumeNow(context)
            false
        } else {
            pauseFor(context, DEFAULT_PAUSE_DURATION_MS, nowMs)
            true
        }
    }

    fun formatResumeTime(untilMs: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(untilMs))

    private fun notifyTileChanged(context: Context) {
        runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, ForwardingQuickTileService::class.java)
            )
        }
    }
}
