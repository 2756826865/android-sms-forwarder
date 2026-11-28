package org.fossify.messages.services

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import org.fossify.messages.R
import org.fossify.messages.forwarding.ForwardingPauseController

/**
 * Quick Settings Tile allowing one-tap "Pause automatic forwarding for 1 hour / Resume immediately".
 */
class ForwardingQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { togglePauseAndNotify() }
        } else {
            togglePauseAndNotify()
        }
    }

    private fun togglePauseAndNotify() {
        val nowPaused = ForwardingPauseController.toggleOneHourPause(applicationContext)
        refreshTile()
        val msg = if (nowPaused) {
            val until = ForwardingPauseController.pausedUntilMs(applicationContext)
            "已暂停自动转发 1 小时（${ForwardingPauseController.formatResumeTime(until)} 自动恢复）"
        } else {
            "已恢复短信与通知自动转发"
        }
        runCatching { Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show() }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qs_pause_forwarding)
        val now = System.currentTimeMillis()
        val until = ForwardingPauseController.pausedUntilMs(applicationContext)
        val paused = until > now
        if (paused) {
            val resumeTime = ForwardingPauseController.formatResumeTime(until)
            tile.state = Tile.STATE_INACTIVE
            tile.label = "暂停转发中"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = "至 $resumeTime 恢复"
            }
        } else {
            tile.state = Tile.STATE_ACTIVE
            tile.label = "短信转发"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = "运行中 · 点此暂停1h"
            }
        }
        tile.updateTile()
    }
}
